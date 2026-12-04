package com.example.tikitihub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.tikitihub.model.Booking;
import com.example.tikitihub.model.Ticket;
import com.example.tikitihub.model.TicketStatus;
import com.example.tikitihub.model.TicketTier;
import com.example.tikitihub.model.User;
import com.example.tikitihub.model.UserRole;
import com.example.tikitihub.repository.BookingRepository;
import com.example.tikitihub.repository.TicketRepository;
import com.example.tikitihub.repository.TicketTierRepository;
import com.example.tikitihub.repository.TransactionRepository;
import com.example.tikitihub.repository.UserRepository;

/**
 * Organizer endpoints check role in SecurityConfig, but role isn't enough: an organizer may only
 * manage their own events (admins may manage any). Exercised over HTTP so the filter chain is included.
 */
@SpringBootTest
@AutoConfigureMockMvc
class OrganizerOwnershipTest {

    static final String OWNER = "owner@example.com";
    static final String OTHER_AGENT = "other-agent@example.com";
    static final String ADMIN = "admin@example.com";
    static final String BUYER = "buyer@example.com";
    static final String HASH = "$2a$10$ownerSecretHashThatMustNeverBeServed000000000000000000";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepo;
    @Autowired private TicketRepository ticketRepo;
    @Autowired private TicketTierRepository tierRepo;
    @Autowired private BookingRepository bookingRepo;
    @Autowired private TransactionRepository txRepo;
    @Autowired private PlatformTransactionManager txManager;

    private Ticket ownersEvent;
    private TicketTier ownersTier;
    private Ticket othersEvent;
    private TicketTier othersTier;
    private Booking ownersBooking;

    @BeforeEach
    void setUp() {
        User owner = saveUser(OWNER, UserRole.ROLE_AGENT);
        User other = saveUser(OTHER_AGENT, UserRole.ROLE_AGENT);
        saveUser(ADMIN, UserRole.ROLE_ADMIN);
        User buyer = saveUser(BUYER, UserRole.ROLE_CUSTOMER);

        ownersEvent = saveEvent("Owner's Gig", owner);
        ownersTier = saveTier(ownersEvent, "VIP", 1000.0, 10);
        othersEvent = saveEvent("Other's Gig", other);
        othersTier = saveTier(othersEvent, "Regular", 500.0, 20);

        Booking b = new Booking();
        b.setBuyer(buyer);
        b.setEventTicket(ownersEvent);
        b.setTicketTier(ownersTier);
        b.setQuantity(1);
        ownersBooking = bookingRepo.save(b);
    }

    @AfterEach
    void cleanup() {
        bookingRepo.deleteAll();
        txRepo.deleteAll();
        tierRepo.deleteAll();
        ticketRepo.deleteAll();
        userRepo.deleteAll();
    }

    // ---------------------------------------------------------------- update / delete (step 4)

    @Test
    @WithMockUser(username = OTHER_AGENT, authorities = "ROLE_AGENT")
    void agentCannotUpdateAnotherOrganizersEvent() throws Exception {
        MockHttpServletResponse res = putEvent(ownersEvent.getId(), updateBody("Hijacked", 1.0, null));

        assertThat(res.getStatus()).isEqualTo(403);
        Ticket reloaded = ticketRepo.findById(ownersEvent.getId()).orElseThrow();
        assertThat(reloaded.getEventName()).isEqualTo("Owner's Gig");
        assertThat(tierRepo.findById(ownersTier.getId()).orElseThrow().getPrice()).isEqualTo(1000.0);
    }

    @Test
    @WithMockUser(username = OTHER_AGENT, authorities = "ROLE_AGENT")
    void agentCannotDeleteAnotherOrganizersEvent() throws Exception {
        int status = mockMvc.perform(delete("/api/tickets/" + ownersEvent.getId()))
                .andReturn().getResponse().getStatus();

        assertThat(status).isEqualTo(403);
        assertThat(ticketRepo.existsById(ownersEvent.getId())).isTrue();
    }

    @Test
    @WithMockUser(username = OWNER, authorities = "ROLE_AGENT")
    void ownerCanUpdateOwnEventAndCapacityChangePreservesSoldCount() throws Exception {
        // 3 of 10 VIP sold
        sell(ownersTier, 3);

        MockHttpServletResponse res = putEvent(ownersEvent.getId(),
                updateBody("Renamed Gig", 1200.0, "{\"id\": %d, \"name\": \"VIP\", \"price\": 1200, \"totalQuantity\": 15}"
                        .formatted(ownersTier.getId())));

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(ticketRepo.findById(ownersEvent.getId()).orElseThrow().getEventName()).isEqualTo("Renamed Gig");
        TicketTier tier = tierRepo.findById(ownersTier.getId()).orElseThrow();
        assertThat(tier.getPrice()).isEqualTo(1200.0);
        assertThat(tier.getTotalQuantity()).isEqualTo(15);
        assertThat(tier.getRemainingQuantity()).as("15 capacity - 3 sold").isEqualTo(12);
    }

    @Test
    @WithMockUser(username = OWNER, authorities = "ROLE_AGENT")
    void capacityCannotDropBelowTicketsAlreadySold() throws Exception {
        sell(ownersTier, 8); // 8 of 10 sold

        MockHttpServletResponse res = putEvent(ownersEvent.getId(),
                updateBody("Owner's Gig", 1000.0, "{\"id\": %d, \"name\": \"VIP\", \"price\": 1000, \"totalQuantity\": 5}"
                        .formatted(ownersTier.getId())));

        assertThat(res.getStatus()).isEqualTo(400);
        TicketTier tier = tierRepo.findById(ownersTier.getId()).orElseThrow();
        assertThat(tier.getTotalQuantity()).isEqualTo(10);
        assertThat(tier.getRemainingQuantity()).isEqualTo(2);
    }

    @Test
    @WithMockUser(username = ADMIN, authorities = "ROLE_ADMIN")
    void adminCanUpdateAnyEvent() throws Exception {
        MockHttpServletResponse res = putEvent(ownersEvent.getId(), updateBody("Moderated", 1000.0, null));

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(ticketRepo.findById(ownersEvent.getId()).orElseThrow().getEventName()).isEqualTo("Moderated");
    }

    @Test
    @WithMockUser(username = OWNER, authorities = "ROLE_AGENT")
    void ownerCannotPullAnotherEventsTierIntoTheirEvent() throws Exception {
        MockHttpServletResponse res = putEvent(ownersEvent.getId(),
                updateBody("Owner's Gig", 1000.0, "{\"id\": %d, \"name\": \"Stolen\", \"price\": 1, \"totalQuantity\": 20}"
                        .formatted(othersTier.getId())));

        assertThat(res.getStatus()).isEqualTo(400);
        TicketTier untouched = tierRepo.findById(othersTier.getId()).orElseThrow();
        assertThat(untouched.getName()).isEqualTo("Regular");
        assertThat(untouched.getPrice()).isEqualTo(500.0);
        assertThat(tierRepo.findByTicketId(othersEvent.getId())).hasSize(1);
    }

    @Test
    @WithMockUser(username = OWNER, authorities = "ROLE_AGENT")
    void createIgnoresClientSuppliedIdsAndStock() throws Exception {
        String body = """
            {"id": %d, "eventName": "Fresh Gig", "venue": "Hall", "eventDate": "%s",
             "price": 100, "totalQuantity": 50, "remainingQuantity": 999999,
             "organizer": {"email": "%s"},
             "tiers": [{"id": %d, "name": "GA", "price": 100, "totalQuantity": 50, "remainingQuantity": 999999}]}
            """.formatted(othersEvent.getId(), future(), OTHER_AGENT, othersTier.getId());

        int status = mockMvc.perform(post("/api/tickets").contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getStatus();

        assertThat(status).isEqualTo(201);
        // The other organizer's event and tier are untouched
        assertThat(ticketRepo.findById(othersEvent.getId()).orElseThrow().getEventName()).isEqualTo("Other's Gig");
        assertThat(tierRepo.findById(othersTier.getId()).orElseThrow().getName()).isEqualTo("Regular");

        Ticket created = ticketRepo.findAll().stream()
                .filter(t -> t.getEventName().equals("Fresh Gig")).findFirst().orElseThrow();
        assertThat(created.getOrganizer().getId())
                .as("organizer is the caller, not the one named in the body")
                .isEqualTo(userRepo.findByEmail(OWNER).orElseThrow().getId());
        assertThat(created.getRemainingQuantity()).isEqualTo(50);
        List<TicketTier> tiers = tierRepo.findByTicketId(created.getId());
        assertThat(tiers).hasSize(1);
        assertThat(tiers.get(0).getRemainingQuantity()).isEqualTo(50);
    }

    // ---------------------------------------------------------------- public tiers endpoint (step 5)

    @Test
    void publicTiersEndpointDoesNotExposeOrganizerCredentials() throws Exception {
        String body = mockMvc.perform(get("/api/tickets/" + ownersEvent.getId() + "/tiers"))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).contains("VIP");
        assertThat(body).doesNotContain(HASH);
        assertThat(body).doesNotContain("password");
        assertThat(body).doesNotContain("verificationToken");
    }

    // ---------------------------------------------------------------- gate redemption (step 6)

    @Test
    @WithMockUser(username = OTHER_AGENT, authorities = "ROLE_AGENT")
    void agentCannotRedeemTicketsForAnotherOrganizersEvent() throws Exception {
        int status = redeem(ownersBooking.getQrRedemptionToken(), ownersEvent.getId());

        assertThat(status).isEqualTo(403);
        assertThat(bookingRepo.findById(ownersBooking.getId()).orElseThrow().getStatus()).isEqualTo("PURCHASED");
    }

    @Test
    @WithMockUser(username = OWNER, authorities = "ROLE_AGENT")
    void ownerRedeemsOnceThenSecondScanIsRejected() throws Exception {
        assertThat(redeem(ownersBooking.getQrRedemptionToken(), ownersEvent.getId())).isEqualTo(200);
        assertThat(bookingRepo.findById(ownersBooking.getId()).orElseThrow().getStatus()).isEqualTo("REDEEMED");

        assertThat(redeem(ownersBooking.getQrRedemptionToken(), ownersEvent.getId())).isEqualTo(409);
    }

    // ---------------------------------------------------------------- helpers

    private User saveUser(String email, UserRole role) {
        User u = new User();
        u.setEmail(email);
        u.setFullName(email);
        u.setPassword(HASH);
        u.setRole(role);
        u.setEnabled(true);
        u.setVerificationToken("verify-" + email);
        return userRepo.save(u);
    }

    private Ticket saveEvent(String name, User organizer) {
        Ticket t = new Ticket();
        t.setEventName(name);
        t.setVenue("Venue");
        t.setEventDate(LocalDateTime.now().plusDays(10));
        t.setPrice(BigDecimal.valueOf(100));
        t.setTotalQuantity(100);
        t.setRemainingQuantity(100);
        t.setStatus(TicketStatus.UPCOMING);
        t.setOrganizer(organizer);
        return ticketRepo.save(t);
    }

    private TicketTier saveTier(Ticket event, String name, double price, int qty) {
        TicketTier tier = new TicketTier();
        tier.setTicket(event);
        tier.setName(name);
        tier.setPrice(price);
        tier.setTotalQuantity(qty);
        tier.setRemainingQuantity(qty);
        return tierRepo.save(tier);
    }

    private void sell(TicketTier tier, int qty) {
        new TransactionTemplate(txManager).executeWithoutResult(s -> tierRepo.decrementIfAvailable(tier.getId(), qty));
    }

    private static String future() {
        return LocalDateTime.now().plusDays(30).withNano(0).toString();
    }

    private String updateBody(String name, double price, String tierJson) {
        return """
            {"eventName": "%s", "description": "d", "venue": "Venue", "eventDate": "%s",
             "price": %s, "totalQuantity": 100, "remainingQuantity": 999999, "imageUrl": null,
             "tiers": [%s]}
            """.formatted(name, future(), price, tierJson == null ? "" : tierJson);
    }

    private MockHttpServletResponse putEvent(Long id, String body) throws Exception {
        return mockMvc.perform(put("/api/tickets/" + id).contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse();
    }

    private int redeem(String token, Long eventId) throws Exception {
        return mockMvc.perform(post("/api/bookings/redeem")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"qrRedemptionToken\": \"%s\", \"eventId\": %d}".formatted(token, eventId)))
                .andReturn().getResponse().getStatus();
    }
}
