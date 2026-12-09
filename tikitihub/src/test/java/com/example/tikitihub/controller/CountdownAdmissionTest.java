package com.example.tikitihub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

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
 * One QR code per booking, admitting up to the booking's quantity: each scan lets one person in, so a group can
 * arrive separately. The count only ever goes up through one conditional UPDATE, like tier stock.
 */
@SpringBootTest
@AutoConfigureMockMvc
class CountdownAdmissionTest {

    static final String ORGANIZER = "countdown-organizer@example.com";
    static final String BUYER = "countdown-buyer@example.com";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepo;
    @Autowired private TicketRepository ticketRepo;
    @Autowired private TicketTierRepository tierRepo;
    @Autowired private BookingRepository bookingRepo;

    private User buyer;
    private Ticket event;
    private TicketTier tier;

    @BeforeEach
    void setUp() {
        User organizer = saveUser(ORGANIZER, UserRole.ROLE_AGENT);
        buyer = saveUser(BUYER, UserRole.ROLE_CUSTOMER);

        Ticket t = new Ticket();
        t.setEventName("Group Gig");
        t.setVenue("Venue");
        t.setEventDate(LocalDateTime.now().plusDays(10));
        t.setPrice(BigDecimal.valueOf(500));
        t.setStatus(TicketStatus.UPCOMING);
        t.setOrganizer(organizer);
        event = ticketRepo.save(t);

        TicketTier tt = new TicketTier();
        tt.setTicket(event);
        tt.setName("Regular");
        tt.setPrice(BigDecimal.valueOf(500));
        tt.setTotalQuantity(20);
        tt.setRemainingQuantity(20);
        tier = tierRepo.save(tt);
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
    void aThreeTicketBookingAdmitsThreePeopleOneScanEach() throws Exception {
        Booking b = saveBooking(3);

        MockHttpServletResponse first = redeem(b);
        assertThat(first.getStatus()).isEqualTo(200);
        assertThat(first.getContentAsString()).contains("\"admittedCount\":1", "\"quantity\":3", "1 of 3");
        assertThat(reload(b).getStatus()).as("others in the group can still enter").isEqualTo("PURCHASED");

        assertThat(redeem(b).getStatus()).isEqualTo(200);
        MockHttpServletResponse third = redeem(b);
        assertThat(third.getStatus()).isEqualTo(200);
        assertThat(third.getContentAsString()).contains("3 of 3");

        Booking done = reload(b);
        assertThat(done.getAdmittedCount()).isEqualTo(3);
        assertThat(done.getStatus()).isEqualTo("REDEEMED");
        assertThat(done.getScannedAt()).isNotNull();
    }

    @Test
    @WithMockUser(username = ORGANIZER, authorities = "ROLE_AGENT")
    void aScanAfterEveryoneIsInIsRefused() throws Exception {
        Booking b = saveBooking(2);
        redeem(b);
        redeem(b);

        MockHttpServletResponse extra = redeem(b);

        assertThat(extra.getStatus()).isEqualTo(409);
        assertThat(extra.getContentAsString()).contains("ALREADY USED", "2 of 2");
        assertThat(reload(b).getAdmittedCount()).isEqualTo(2);
    }

    @Test
    @WithMockUser(username = ORGANIZER, authorities = "ROLE_AGENT")
    void aSingleTicketStillAdmitsExactlyOnce() throws Exception {
        Booking b = saveBooking(1);

        assertThat(redeem(b).getStatus()).isEqualTo(200);
        assertThat(redeem(b).getStatus()).isEqualTo(409);
        assertThat(reload(b).getStatus()).isEqualTo("REDEEMED");
    }

    @Test
    void concurrentScansNeverAdmitMoreThanTheQuantity() throws Exception {
        Booking b = saveBooking(3);
        // A UserDetails principal, as the controller's @AuthenticationPrincipal expects (what @WithMockUser gives).
        var organizer = org.springframework.security.core.userdetails.User
                .withUsername(ORGANIZER).password("unused").authorities("ROLE_AGENT").build();
        int gates = 8;
        ExecutorService pool = Executors.newFixedThreadPool(gates);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < gates; i++) {
            Callable<Integer> scan = () -> {
                start.await();
                return mockMvc.perform(post("/api/bookings/redeem").with(user(organizer))
                                .contentType(MediaType.APPLICATION_JSON).content(body(b)))
                        .andReturn().getResponse().getStatus();
            };
            results.add(pool.submit(scan));
        }
        start.countDown();
        int admitted = 0;
        for (Future<Integer> f : results) {
            if (f.get() == 200) admitted++;
        }
        pool.shutdown();

        assertThat(admitted).isEqualTo(3);
        assertThat(reload(b).getAdmittedCount()).isEqualTo(3);
    }

    @Test
    @WithMockUser(username = BUYER, authorities = "ROLE_CUSTOMER")
    void myBookingsShowHowManyHaveBeenAdmitted() throws Exception {
        Booking b = saveBooking(2);
        b.setAdmittedCount(1);
        bookingRepo.save(b);

        String json = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/bookings/my-bookings"))
                .andReturn().getResponse().getContentAsString();

        assertThat(json).contains("\"admittedCount\":1");
    }

    // ---------------------------------------------------------------- helpers

    private MockHttpServletResponse redeem(Booking b) throws Exception {
        return mockMvc.perform(post("/api/bookings/redeem").contentType(MediaType.APPLICATION_JSON).content(body(b)))
                .andReturn().getResponse();
    }

    private String body(Booking b) {
        return "{\"qrRedemptionToken\": \"%s\", \"eventId\": %d}".formatted(b.getQrRedemptionToken(), event.getId());
    }

    private Booking reload(Booking b) {
        return bookingRepo.findById(b.getId()).orElseThrow();
    }

    private Booking saveBooking(int quantity) {
        Booking b = new Booking();
        b.setBuyer(buyer);
        b.setEventTicket(event);
        b.setTicketTier(tier);
        b.setQuantity(quantity);
        return bookingRepo.save(b);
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
}
