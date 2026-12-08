package com.example.tikitihub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.time.LocalDateTime;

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

import com.example.tikitihub.model.Booking;
import com.example.tikitihub.model.Ticket;
import com.example.tikitihub.model.TicketStatus;
import com.example.tikitihub.model.TicketTier;
import com.example.tikitihub.model.User;
import com.example.tikitihub.model.UserRole;
import com.example.tikitihub.repository.BookingRepository;
import com.example.tikitihub.repository.TicketRepository;
import com.example.tikitihub.repository.TicketTierRepository;
import com.example.tikitihub.repository.UserRepository;

/**
 * A gate can be set to one tier (e.g. the VIP entrance). A ticket for another tier of the same event must be
 * turned away there without being used up, and the gate is told which tier the ticket is for.
 */
@SpringBootTest(properties = "app.rate-limit.redeem.failed-per-account=2")
@AutoConfigureMockMvc
class GateTierCheckTest {

    static final String ORGANIZER = "gate-tier-organizer@example.com";
    static final String BUYER = "gate-tier-buyer@example.com";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepo;
    @Autowired private TicketRepository ticketRepo;
    @Autowired private TicketTierRepository tierRepo;
    @Autowired private BookingRepository bookingRepo;

    private Ticket event;
    private TicketTier vip;
    private TicketTier regular;
    private Booking regularBooking;

    @BeforeEach
    void setUp() {
        User organizer = saveUser(ORGANIZER, UserRole.ROLE_AGENT);
        User buyer = saveUser(BUYER, UserRole.ROLE_CUSTOMER);

        Ticket t = new Ticket();
        t.setEventName("Tiered Gig");
        t.setVenue("Venue");
        t.setEventDate(LocalDateTime.now().plusDays(10));
        t.setPrice(BigDecimal.valueOf(500));
        t.setStatus(TicketStatus.UPCOMING);
        t.setOrganizer(organizer);
        event = ticketRepo.save(t);
        vip = saveTier("VIP", 2000);
        regular = saveTier("Regular", 500);

        Booking b = new Booking();
        b.setBuyer(buyer);
        b.setEventTicket(event);
        b.setTicketTier(regular);
        b.setQuantity(1);
        regularBooking = bookingRepo.save(b);
    }

    @AfterEach
    void cleanup() {
        bookingRepo.deleteAll();
        tierRepo.deleteAll();
        ticketRepo.deleteAll();
        userRepo.deleteAll();
    }

    @Test
    @WithMockUser(username = ORGANIZER, authorities = "ROLE_AGENT")
    void aTicketForAnotherTierIsTurnedAwayAndNotUsedUp() throws Exception {
        MockHttpServletResponse res = redeem(regularBooking.getQrRedemptionToken(), vip.getId());

        assertThat(res.getStatus()).isEqualTo(409);
        assertThat(res.getContentAsString()).contains("WRONG TIER", "Regular");
        assertThat(status(regularBooking)).as("still usable at the right gate").isEqualTo("PURCHASED");
    }

    @Test
    @WithMockUser(username = ORGANIZER, authorities = "ROLE_AGENT")
    void aTicketForTheGatesTierIsAdmittedAndTheTierReported() throws Exception {
        MockHttpServletResponse res = redeem(regularBooking.getQrRedemptionToken(), regular.getId());

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getContentAsString()).contains("\"tierName\":\"Regular\"");
        assertThat(status(regularBooking)).isEqualTo("REDEEMED");
    }

    @Test
    @WithMockUser(username = ORGANIZER, authorities = "ROLE_AGENT")
    void aGateWithoutATierAdmitsAnyTierAndReportsIt() throws Exception {
        MockHttpServletResponse res = redeem(regularBooking.getQrRedemptionToken(), null);

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getContentAsString()).contains("\"tierName\":\"Regular\"");
        assertThat(status(regularBooking)).isEqualTo("REDEEMED");
    }

    @Test
    // Its own scanner, because failed scans are counted per scanner across the whole test context.
    @WithMockUser(username = "gate-tier-admin@example.com", authorities = "ROLE_ADMIN")
    void wrongTierScansCountAsFailedScans() throws Exception {
        redeem(regularBooking.getQrRedemptionToken(), vip.getId());
        redeem(regularBooking.getQrRedemptionToken(), vip.getId());

        // The limit here is 2 failed scans, so even a correct scan is now refused until the window resets.
        assertThat(redeem(regularBooking.getQrRedemptionToken(), regular.getId()).getStatus()).isEqualTo(429);
        assertThat(status(regularBooking)).isEqualTo("PURCHASED");
    }

    // ---------------------------------------------------------------- helpers

    private MockHttpServletResponse redeem(String token, Long tierId) throws Exception {
        String tier = tierId == null ? "" : ", \"ticketTierId\": " + tierId;
        return mockMvc.perform(post("/api/bookings/redeem").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"qrRedemptionToken\": \"%s\", \"eventId\": %d%s}".formatted(token, event.getId(), tier)))
                .andReturn().getResponse();
    }

    private String status(Booking b) {
        return bookingRepo.findById(b.getId()).orElseThrow().getStatus();
    }

    private User saveUser(String email, UserRole role) {
        User u = new User();
        u.setEmail(email);
        u.setFullName(email);
        u.setPassword("$2a$10$notARealHashJustForTests00000000000000000000000000000");
        u.setRole(role);
        u.setEnabled(true);
        return userRepo.save(u);
    }

    private TicketTier saveTier(String name, int price) {
        TicketTier tier = new TicketTier();
        tier.setTicket(event);
        tier.setName(name);
        tier.setPrice(BigDecimal.valueOf(price));
        tier.setTotalQuantity(10);
        tier.setRemainingQuantity(10);
        return tierRepo.save(tier);
    }
}
