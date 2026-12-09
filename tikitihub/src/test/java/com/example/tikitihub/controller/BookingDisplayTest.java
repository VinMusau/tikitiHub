package com.example.tikitihub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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

/** What people read on a pass and at the gate: real names and readable times, not internal values. */
@SpringBootTest
@AutoConfigureMockMvc
class BookingDisplayTest {

    static final String ORGANIZER = "display-organizer@example.com";
    static final String BUYER = "display-buyer@example.com";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepo;
    @Autowired private TicketRepository ticketRepo;
    @Autowired private TicketTierRepository tierRepo;
    @Autowired private BookingRepository bookingRepo;

    private Ticket event;
    private Booking booking;

    @BeforeEach
    void setUp() {
        User organizer = saveUser(ORGANIZER, "Olive Organizer", UserRole.ROLE_AGENT);
        User buyer = saveUser(BUYER, "Wanjiru Kamau", UserRole.ROLE_CUSTOMER);

        Ticket t = new Ticket();
        t.setEventName("Display Gig");
        t.setVenue("Venue");
        t.setEventDate(LocalDateTime.now().plusDays(10));
        t.setPrice(BigDecimal.valueOf(500));
        t.setStatus(TicketStatus.UPCOMING);
        t.setOrganizer(organizer);
        event = ticketRepo.save(t);

        TicketTier tier = new TicketTier();
        tier.setTicket(event);
        tier.setName("Regular");
        tier.setPrice(BigDecimal.valueOf(500));
        tier.setTotalQuantity(10);
        tier.setRemainingQuantity(10);
        tierRepo.save(tier);

        Booking b = new Booking();
        b.setBuyer(buyer);
        b.setEventTicket(event);
        b.setTicketTier(tier);
        b.setQuantity(1);
        booking = bookingRepo.save(b);
    }

    @AfterEach
    void cleanup() {
        bookingRepo.deleteAll();
        tierRepo.deleteAll();
        ticketRepo.deleteAll();
        userRepo.deleteAll();
    }

    @Test
    @WithMockUser(username = BUYER, authorities = "ROLE_CUSTOMER")
    void myBookingsCarryTheBuyersNameForThePass() throws Exception {
        String body = mockMvc.perform(get("/api/bookings/my-bookings")).andReturn().getResponse().getContentAsString();

        assertThat(body).contains("\"buyerName\":\"Wanjiru Kamau\"");
    }

    @Test
    @WithMockUser(username = ORGANIZER, authorities = "ROLE_AGENT")
    void aRepeatScanSaysWhenInWordsPeopleRead() throws Exception {
        assertThat(redeem().getStatus()).isEqualTo(200);

        var second = redeem();

        assertThat(second.getStatus()).isEqualTo(409);
        String error = second.getContentAsString();
        assertThat(error).containsPattern("ALREADY USED! 1 of 1 admitted. Last scan at \\d{1,2}:\\d{2} [AP]M on \\d{1,2} [A-Z][a-z]{2} \\d{4}");
        assertThat(error).as("no raw ISO timestamp").doesNotContainPattern("\\d{4}-\\d{2}-\\d{2}T");
    }

    private org.springframework.mock.web.MockHttpServletResponse redeem() throws Exception {
        return mockMvc.perform(post("/api/bookings/redeem").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"qrRedemptionToken\": \"%s\", \"eventId\": %d}"
                                .formatted(booking.getQrRedemptionToken(), event.getId())))
                .andReturn().getResponse();
    }

    private User saveUser(String email, String name, UserRole role) {
        User u = new User();
        u.setEmail(email);
        u.setFullName(name);
        u.setPassword("$2a$10$notARealHashJustForTests00000000000000000000000000000");
        u.setRole(role);
        u.setEnabled(true);
        return userRepo.save(u);
    }
}
