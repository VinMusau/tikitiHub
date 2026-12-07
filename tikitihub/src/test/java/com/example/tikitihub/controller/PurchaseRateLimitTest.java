package com.example.tikitihub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.example.tikitihub.model.Booking;
import com.example.tikitihub.model.Ticket;
import com.example.tikitihub.model.TicketTier;
import com.example.tikitihub.model.User;
import com.example.tikitihub.model.UserRole;
import com.example.tikitihub.repository.BookingRepository;
import com.example.tikitihub.repository.TicketRepository;
import com.example.tikitihub.repository.TicketTierRepository;
import com.example.tikitihub.repository.TransactionRepository;
import com.example.tikitihub.repository.UserRepository;
import com.example.tikitihub.service.MpesaService;

/**
 * STK pushes are limited per buyer account and per destination phone, so nobody can run up Daraja calls or
 * flood someone's phone with PIN prompts. Gate scans are limited on unknown QR codes only, so a busy gate
 * scanning real tickets is never slowed down. Small limits here; production defaults live in
 * application.properties. The limiter is shared across tests, so every test uses its own accounts and phones.
 */
@SpringBootTest(properties = {
        "app.rate-limit.stk-push.per-account=2",
        "app.rate-limit.stk-push.per-phone=3",
        "app.rate-limit.redeem.failed-per-account=2"
})
@AutoConfigureMockMvc
class PurchaseRateLimitTest {

    static final String ORGANIZER = "limits-organizer@example.com";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepo;
    @Autowired private TicketRepository ticketRepo;
    @Autowired private TicketTierRepository tierRepo;
    @Autowired private BookingRepository bookingRepo;
    @Autowired private TransactionRepository txRepo;
    @MockitoBean private MpesaService mpesaService;

    private final AtomicInteger checkoutIds = new AtomicInteger();
    private User organizer;
    private Ticket event;
    private TicketTier tier;

    @BeforeEach
    void setUp() {
        organizer = saveUser(ORGANIZER, UserRole.ROLE_AGENT);
        event = new Ticket();
        event.setEventName("Limited Gig");
        event.setVenue("Hall");
        event.setEventDate(LocalDateTime.now().plusDays(10));
        event.setPrice(BigDecimal.valueOf(100));
        event.setOrganizer(organizer);
        event = ticketRepo.save(event);

        tier = new TicketTier();
        tier.setTicket(event);
        tier.setName("GA");
        tier.setPrice(BigDecimal.valueOf(100));
        tier.setTotalQuantity(100);
        tier.setRemainingQuantity(100);
        tier = tierRepo.save(tier);

        when(mpesaService.initiateStkPush(anyString(), anyString(), anyString())).thenAnswer(inv ->
                Map.of("ResponseCode", "0", "CheckoutRequestID", "ws_CO_LIMIT_" + checkoutIds.incrementAndGet()));
    }

    @AfterEach
    void cleanup() {
        bookingRepo.deleteAll();
        txRepo.deleteAll();
        tierRepo.deleteAll();
        ticketRepo.deleteAll();
        userRepo.deleteAll();
    }

    // ---------------------------------------------------------------- STK push

    @Test
    void stkPushIsLimitedPerBuyerAccount() throws Exception {
        String buyer = saveUser("limits-buyer-a@example.com", UserRole.ROLE_CUSTOMER).getEmail();

        assertThat(stkPush(buyer, "0711000001").getStatus()).isEqualTo(200);
        assertThat(stkPush(buyer, "0711000002").getStatus()).isEqualTo(200);
        MockHttpServletResponse third = stkPush(buyer, "0711000003");

        assertThat(third.getStatus()).isEqualTo(429);
        assertThat(third.getHeader("Retry-After")).isNotNull();
        assertThat(Long.parseLong(third.getHeader("Retry-After"))).isPositive();
        assertThat(third.getContentAsString()).contains("TooManyRequests");
        // The rejected request never reached Safaricom and recorded nothing.
        verify(mpesaService, times(2)).initiateStkPush(anyString(), anyString(), anyString());
        assertThat(txRepo.count()).isEqualTo(2);
    }

    @Test
    void stkPushIsLimitedPerPhoneAcrossAccounts() throws Exception {
        String b = saveUser("limits-buyer-b@example.com", UserRole.ROLE_CUSTOMER).getEmail();
        String c = saveUser("limits-buyer-c@example.com", UserRole.ROLE_CUSTOMER).getEmail();

        // Spelled differently each time: the limit is on the normalized number.
        assertThat(stkPush(b, "0722000001").getStatus()).isEqualTo(200);
        assertThat(stkPush(b, "+254722000001").getStatus()).isEqualTo(200);
        assertThat(stkPush(c, "254722000001").getStatus()).isEqualTo(200);
        assertThat(stkPush(c, "0722000001").getStatus()).isEqualTo(429);

        verify(mpesaService, times(3)).initiateStkPush(anyString(), anyString(), anyString());
    }

    @Test
    void invalidStkPushRequestsDoNotUseUpTheLimit() throws Exception {
        String buyer = saveUser("limits-buyer-d@example.com", UserRole.ROLE_CUSTOMER).getEmail();

        for (int i = 0; i < 3; i++) {
            assertThat(postAs(buyer, "/api/payments/stk-push",
                    "{\"phone\": \"0733000001\", \"tierId\": %d, \"quantity\": 0}".formatted(tier.getId()))
                    .getStatus()).isEqualTo(400);
        }
        assertThat(stkPush(buyer, "0733000001").getStatus()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- gate scans

    @Test
    void validScansAreNeverLimited() throws Exception {
        User buyer = saveUser("limits-holder-a@example.com", UserRole.ROLE_CUSTOMER);

        for (int i = 0; i < 5; i++) {
            Booking booking = saveBooking(buyer);
            assertThat(redeem(booking.getQrRedemptionToken()).getStatus()).isEqualTo(200);
        }
    }

    @Test
    void repeatedUnknownCodesBlockFurtherScansForAWhile() throws Exception {
        String scanner = saveUser("limits-scanner@example.com", UserRole.ROLE_AGENT).getEmail();
        Ticket scannersEvent = new Ticket();
        scannersEvent.setEventName("Scanner Gig");
        scannersEvent.setVenue("Hall");
        scannersEvent.setEventDate(LocalDateTime.now().plusDays(10));
        scannersEvent.setPrice(BigDecimal.valueOf(100));
        scannersEvent.setOrganizer(userRepo.findByEmail(scanner).orElseThrow());
        scannersEvent = ticketRepo.save(scannersEvent);
        Booking real = saveBooking(saveUser("limits-holder-b@example.com", UserRole.ROLE_CUSTOMER), scannersEvent);

        assertThat(redeemAs(scanner, "tk_guess-1", scannersEvent.getId()).getStatus()).isEqualTo(404);
        assertThat(redeemAs(scanner, "tk_guess-2", scannersEvent.getId()).getStatus()).isEqualTo(404);
        MockHttpServletResponse blocked = redeemAs(scanner, "tk_guess-3", scannersEvent.getId());
        assertThat(blocked.getStatus()).isEqualTo(429);
        assertThat(blocked.getHeader("Retry-After")).isNotNull();

        // While blocked even a real code gets 429, so guessing can't tell a hit from a miss.
        assertThat(redeemAs(scanner, real.getQrRedemptionToken(), scannersEvent.getId()).getStatus()).isEqualTo(429);
        assertThat(bookingRepo.findById(real.getId()).orElseThrow().getStatus()).isEqualTo("PURCHASED");
    }

    @Test
    void wrongEventScansCountAsFailures() throws Exception {
        String scanner = saveUser("limits-scanner-2@example.com", UserRole.ROLE_AGENT).getEmail();
        Ticket scannersEvent = new Ticket();
        scannersEvent.setEventName("Other Gig");
        scannersEvent.setVenue("Hall");
        scannersEvent.setEventDate(LocalDateTime.now().plusDays(10));
        scannersEvent.setPrice(BigDecimal.valueOf(100));
        scannersEvent.setOrganizer(userRepo.findByEmail(scanner).orElseThrow());
        scannersEvent = ticketRepo.save(scannersEvent);
        // Real tickets for someone else's event.
        User holder = saveUser("limits-holder-c@example.com", UserRole.ROLE_CUSTOMER);
        Booking first = saveBooking(holder);
        Booking second = saveBooking(holder);
        Booking third = saveBooking(holder);

        assertThat(redeemAs(scanner, first.getQrRedemptionToken(), scannersEvent.getId()).getStatus()).isEqualTo(400);
        assertThat(redeemAs(scanner, second.getQrRedemptionToken(), scannersEvent.getId()).getStatus()).isEqualTo(400);
        assertThat(redeemAs(scanner, third.getQrRedemptionToken(), scannersEvent.getId()).getStatus()).isEqualTo(429);
    }

    // ---------------------------------------------------------------- helpers

    private MockHttpServletResponse stkPush(String buyer, String phone) throws Exception {
        return postAs(buyer, "/api/payments/stk-push",
                "{\"phone\": \"%s\", \"tierId\": %d, \"quantity\": 1}".formatted(phone, tier.getId()));
    }

    private MockHttpServletResponse redeem(String token) throws Exception {
        return redeemAs(ORGANIZER, token, event.getId());
    }

    private MockHttpServletResponse redeemAs(String scanner, String token, Long eventId) throws Exception {
        return mockMvc.perform(post("/api/bookings/redeem")
                        .with(user(scanner).roles("AGENT"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"qrRedemptionToken\": \"%s\", \"eventId\": %d}".formatted(token, eventId)))
                .andReturn().getResponse();
    }

    private MockHttpServletResponse postAs(String email, String path, String body) throws Exception {
        return mockMvc.perform(
                        post(path)
                                .with(user(email).roles("CUSTOMER"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andReturn().getResponse();
    }

    private Booking saveBooking(User buyer) {
        return saveBooking(buyer, event);
    }

    private Booking saveBooking(User buyer, Ticket forEvent) {
        Booking b = new Booking();
        b.setBuyer(buyer);
        b.setEventTicket(forEvent);
        b.setQuantity(1);
        return bookingRepo.save(b);
    }

    private User saveUser(String email, UserRole role) {
        User u = new User();
        u.setEmail(email);
        u.setFullName(email);
        u.setPassword("$2a$10$dummyHashedPasswordForTestsOnly");
        u.setRole(role);
        u.setEnabled(true);
        return userRepo.save(u);
    }
}
