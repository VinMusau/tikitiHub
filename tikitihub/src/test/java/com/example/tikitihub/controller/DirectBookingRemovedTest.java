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
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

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
 * A booking must only ever be created by a confirmed M-Pesa payment (the callback).
 * There must be no endpoint that lets an authenticated user mint tickets without paying.
 */
@SpringBootTest
@AutoConfigureMockMvc
class DirectBookingRemovedTest {

    private static final String BUYER_EMAIL = "freeloader@example.com";

    @Autowired private MockMvc mockMvc;
    @Autowired private BookingRepository bookingRepo;
    @Autowired private TicketRepository ticketRepo;
    @Autowired private TicketTierRepository tierRepo;
    @Autowired private UserRepository userRepo;

    private TicketTier savedTier;

    @BeforeEach
    void setUp() {
        User organizer = new User();
        organizer.setEmail("organizer-" + System.nanoTime() + "@example.com");
        organizer.setFullName("Organizer");
        organizer.setPassword("$2a$10$dummyHashedPasswordForTestsOnly");
        organizer.setRole(UserRole.ROLE_AGENT);
        organizer.setEnabled(true);
        organizer = userRepo.save(organizer);

        User buyer = new User();
        buyer.setEmail(BUYER_EMAIL);
        buyer.setFullName("Buyer");
        buyer.setPassword("$2a$10$dummyHashedPasswordForTestsOnly");
        buyer.setRole(UserRole.ROLE_CUSTOMER);
        buyer.setEnabled(true);
        userRepo.save(buyer);

        Ticket ticket = new Ticket();
        ticket.setEventName("Free Ticket Attempt");
        ticket.setVenue("Test Venue");
        ticket.setEventDate(LocalDateTime.now().plusDays(3));
        ticket.setPrice(BigDecimal.valueOf(1000));
        ticket.setTotalQuantity(10);
        ticket.setRemainingQuantity(10);
        ticket.setStatus(TicketStatus.UPCOMING);
        ticket.setOrganizer(organizer);
        ticket = ticketRepo.save(ticket);

        TicketTier tier = new TicketTier();
        tier.setTicket(ticket);
        tier.setName("VIP");
        tier.setPrice(1000.0);
        tier.setTotalQuantity(10);
        tier.setRemainingQuantity(10);
        savedTier = tierRepo.save(tier);
    }

    @AfterEach
    void cleanup() {
        bookingRepo.deleteAll();
        tierRepo.deleteAll();
        ticketRepo.deleteAll();
        userRepo.deleteAll();
    }

    @Test
    @WithMockUser(username = BUYER_EMAIL, authorities = "ROLE_CUSTOMER")
    void authenticatedUserCannotCreateBookingWithoutPaying() throws Exception {
        int status = mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tierId\": " + savedTier.getId() + ", \"quantity\": 2}"))
                .andReturn().getResponse().getStatus();

        assertThat(status).as("direct booking endpoint must not succeed").isGreaterThanOrEqualTo(400);
        assertThat(bookingRepo.count()).as("no booking created without payment").isZero();
        assertThat(tierRepo.findById(savedTier.getId()).orElseThrow().getRemainingQuantity())
                .as("stock untouched")
                .isEqualTo(10);
    }
}
