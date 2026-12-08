package com.example.tikitihub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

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

import com.example.tikitihub.model.Ticket;
import com.example.tikitihub.model.TicketStatus;
import com.example.tikitihub.model.TicketTier;
import com.example.tikitihub.model.Transaction;
import com.example.tikitihub.model.User;
import com.example.tikitihub.model.UserRole;
import com.example.tikitihub.repository.BookingRepository;
import com.example.tikitihub.repository.TicketRepository;
import com.example.tikitihub.repository.TicketTierRepository;
import com.example.tikitihub.repository.TransactionRepository;
import com.example.tikitihub.repository.UserRepository;
import com.example.tikitihub.service.MpesaService;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * #12: an STK push is only sent for tickets that can actually be issued, so nobody pays for a ticket that the
 * callback would then have to refuse. #14: the buyer (and only the buyer) can ask how a payment ended.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PaymentChecksAndStatusTest {

    static final String ORGANIZER = "checks-organizer@example.com";
    static final String BUYER = "checks-buyer@example.com";
    static final String OTHER = "checks-other@example.com";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepo;
    @Autowired private TicketRepository ticketRepo;
    @Autowired private TicketTierRepository tierRepo;
    @Autowired private BookingRepository bookingRepo;
    @Autowired private TransactionRepository txRepo;
    @MockitoBean private MpesaService mpesaService;

    private final ObjectMapper json = new ObjectMapper();
    private User organizer;
    private User buyer;

    @BeforeEach
    void setUp() {
        organizer = saveUser(ORGANIZER, UserRole.ROLE_AGENT);
        buyer = saveUser(BUYER, UserRole.ROLE_CUSTOMER);
        saveUser(OTHER, UserRole.ROLE_CUSTOMER);
        when(mpesaService.initiateStkPush(anyString(), anyString(), anyString()))
                .thenReturn(Map.of("ResponseCode", "0", "CheckoutRequestID", "ws_CO_CHECKS_1"));
    }

    @AfterEach
    void cleanup() {
        bookingRepo.deleteAll();
        txRepo.deleteAll();
        tierRepo.deleteAll();
        ticketRepo.deleteAll();
        userRepo.deleteAll();
    }

    // ---------------------------------------------------------------- #12: only sell what can be issued

    @Test
    void stkPushIsRefusedWhenTheTierHasTooFewTicketsLeft() throws Exception {
        TicketTier vip = saveTier(saveEvent(LocalDateTime.now().plusDays(10), null), "VIP", 2);

        MockHttpServletResponse res = stkPush(vip, 3);

        assertThat(res.getStatus()).isEqualTo(400);
        assertThat(res.getContentAsString()).contains("Only 2");
        verify(mpesaService, never()).initiateStkPush(anyString(), anyString(), anyString());
        assertThat(txRepo.count()).isZero();
    }

    @Test
    void stkPushIsRefusedForASoldOutTier() throws Exception {
        TicketTier vip = saveTier(saveEvent(LocalDateTime.now().plusDays(10), null), "VIP", 0);

        assertThat(stkPush(vip, 1).getStatus()).isEqualTo(400);
        verify(mpesaService, never()).initiateStkPush(anyString(), anyString(), anyString());
    }

    @Test
    void stkPushIsRefusedForAPastEvent() throws Exception {
        TicketTier ga = saveTier(saveEvent(LocalDateTime.now().minusHours(1), null), "GA", 50);

        MockHttpServletResponse res = stkPush(ga, 1);

        assertThat(res.getStatus()).isEqualTo(400);
        assertThat(res.getContentAsString()).contains("no longer on sale");
        verify(mpesaService, never()).initiateStkPush(anyString(), anyString(), anyString());
    }

    @Test
    void stkPushIsRefusedForACancelledEvent() throws Exception {
        TicketTier ga = saveTier(saveEvent(LocalDateTime.now().plusDays(10), TicketStatus.CANCELLED), "GA", 50);

        assertThat(stkPush(ga, 1).getStatus()).isEqualTo(400);
        verify(mpesaService, never()).initiateStkPush(anyString(), anyString(), anyString());
    }

    @Test
    void stkPushForExactlyTheRemainingTicketsIsSent() throws Exception {
        TicketTier vip = saveTier(saveEvent(LocalDateTime.now().plusDays(10), null), "VIP", 2);

        assertThat(stkPush(vip, 2).getStatus()).isEqualTo(200);
        verify(mpesaService).initiateStkPush(anyString(), anyString(), anyString());
    }

    @Test
    void refusedPushesDoNotUseUpTheRateLimit() throws Exception {
        TicketTier soldOut = saveTier(saveEvent(LocalDateTime.now().plusDays(10), null), "VIP", 0);
        TicketTier open = saveTier(saveEvent(LocalDateTime.now().plusDays(10), null), "GA", 10);

        // More refusals than the per-phone limit (5 / 15 min by default) allows pushes.
        for (int i = 0; i < 6; i++) {
            assertThat(stkPush(soldOut, 1, "0744000001").getStatus()).isEqualTo(400);
        }
        assertThat(stkPush(open, 1, "0744000001").getStatus()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- #14: payment status for the buyer

    @Test
    void buyerSeesTheStatusOfTheirPayment() throws Exception {
        Transaction tx = saveTransaction("ws_CO_STATUS_1", buyer, "PENDING", null);

        JsonNode pending = statusAs(BUYER, "ws_CO_STATUS_1");
        assertThat(pending.get("status").asText()).isEqualTo("PENDING");
        assertThat(pending.get("checkoutRequestId").asText()).isEqualTo("ws_CO_STATUS_1");

        tx.setStatus("COMPLETED");
        tx.setMpesaReceiptNumber("RCPT123");
        txRepo.save(tx);

        JsonNode completed = statusAs(BUYER, "ws_CO_STATUS_1");
        assertThat(completed.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(completed.get("mpesaReceiptNumber").asText()).isEqualTo("RCPT123");
    }

    @Test
    void anotherUsersPaymentLooksLikeItDoesNotExist() throws Exception {
        saveTransaction("ws_CO_STATUS_2", buyer, "COMPLETED", "RCPT456");

        MockHttpServletResponse res = mockMvc.perform(get("/api/payments/ws_CO_STATUS_2/status")
                        .with(user(OTHER).roles("CUSTOMER")))
                .andReturn().getResponse();

        assertThat(res.getStatus()).isEqualTo(404);
        assertThat(res.getContentAsString()).doesNotContain("RCPT456");
    }

    @Test
    void unknownPaymentIs404() throws Exception {
        assertThat(mockMvc.perform(get("/api/payments/ws_CO_NOPE/status").with(user(BUYER).roles("CUSTOMER")))
                .andReturn().getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void paymentStatusRequiresSignIn() throws Exception {
        saveTransaction("ws_CO_STATUS_3", buyer, "PENDING", null);

        int status = mockMvc.perform(get("/api/payments/ws_CO_STATUS_3/status")).andReturn().getResponse().getStatus();

        assertThat(status).isIn(401, 403);
    }

    // ---------------------------------------------------------------- helpers

    private MockHttpServletResponse stkPush(TicketTier tier, int quantity) throws Exception {
        return stkPush(tier, quantity, "0712345678");
    }

    private MockHttpServletResponse stkPush(TicketTier tier, int quantity, String phone) throws Exception {
        return mockMvc.perform(post("/api/payments/stk-push")
                        .with(user(BUYER).roles("CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\": \"%s\", \"tierId\": %d, \"quantity\": %d}".formatted(phone, tier.getId(), quantity)))
                .andReturn().getResponse();
    }

    private JsonNode statusAs(String email, String checkoutRequestId) throws Exception {
        MockHttpServletResponse res = mockMvc.perform(get("/api/payments/" + checkoutRequestId + "/status")
                        .with(user(email).roles("CUSTOMER")))
                .andReturn().getResponse();
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(200);
        return json.readTree(res.getContentAsString());
    }

    private Ticket saveEvent(LocalDateTime date, TicketStatus status) {
        Ticket t = new Ticket();
        t.setEventName("Checks Gig");
        t.setVenue("Hall");
        t.setEventDate(date);
        t.setPrice(BigDecimal.valueOf(100));
        t.setOrganizer(organizer);
        if (status != null) {
            t.setStatus(status);
        }
        return ticketRepo.save(t);
    }

    private TicketTier saveTier(Ticket event, String name, int remaining) {
        TicketTier tier = new TicketTier();
        tier.setTicket(event);
        tier.setName(name);
        tier.setPrice(BigDecimal.valueOf(100));
        tier.setTotalQuantity(Math.max(remaining, 1));
        tier.setRemainingQuantity(remaining);
        return tierRepo.save(tier);
    }

    private Transaction saveTransaction(String checkoutRequestId, User customer, String status, String receipt) {
        Ticket event = saveEvent(LocalDateTime.now().plusDays(10), null);
        Transaction tx = new Transaction();
        tx.setCheckoutRequestID(checkoutRequestId);
        tx.setCustomer(customer);
        tx.setTicketListing(event);
        tx.setTierListing(saveTier(event, "GA", 10));
        tx.setQuantity(1);
        tx.setTotalAmount(BigDecimal.valueOf(105));
        tx.setPhoneNumber("254712345678");
        tx.setStatus(status);
        tx.setMpesaReceiptNumber(receipt);
        tx.setCreatedAt(LocalDateTime.now());
        return txRepo.save(tx);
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
