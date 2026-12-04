package com.example.tikitihub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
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

/**
 * The M-Pesa callback is public (Safaricom can't send a JWT), so it must not trust its caller.
 * Exercised over HTTP so the security filter chain is part of what's tested.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PaymentCallbackTest {

    private static final String CHECKOUT_ID = "ws_CO_FORGED_001";

    @Autowired private MockMvc mockMvc;
    @Autowired private TransactionRepository txRepo;
    @Autowired private BookingRepository bookingRepo;
    @Autowired private TicketRepository ticketRepo;
    @Autowired private TicketTierRepository tierRepo;
    @Autowired private UserRepository userRepo;
    @MockitoBean private MpesaService mpesaService;

    @Value("${mpesa.callback-secret}")
    private String callbackSecret;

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
        buyer.setEmail("buyer-" + System.nanoTime() + "@example.com");
        buyer.setFullName("Buyer");
        buyer.setPassword("$2a$10$dummyHashedPasswordForTestsOnly");
        buyer.setRole(UserRole.ROLE_CUSTOMER);
        buyer.setEnabled(true);
        buyer = userRepo.save(buyer);

        Ticket ticket = new Ticket();
        ticket.setEventName("Callback Security Event");
        ticket.setVenue("Test");
        ticket.setEventDate(LocalDateTime.now().plusDays(1));
        ticket.setPrice(BigDecimal.valueOf(100));
        ticket.setTotalQuantity(10);
        ticket.setRemainingQuantity(10);
        ticket.setStatus(TicketStatus.UPCOMING);
        ticket.setOrganizer(organizer);
        ticket = ticketRepo.save(ticket);

        TicketTier tier = new TicketTier();
        tier.setTicket(ticket);
        tier.setName("General");
        tier.setPrice(100.0);
        tier.setTotalQuantity(10);
        tier.setRemainingQuantity(10);
        savedTier = tierRepo.save(tier);

        Transaction tx = new Transaction();
        tx.setCheckoutRequestID(CHECKOUT_ID);
        tx.setCustomer(buyer);
        tx.setTicketListing(ticket);
        tx.setTierListing(savedTier);
        tx.setQuantity(2);
        tx.setTotalAmount(BigDecimal.valueOf(210));
        tx.setPhoneNumber("254712345678");
        tx.setStatus("PENDING");
        tx.setCreatedAt(LocalDateTime.now());
        txRepo.save(tx);
    }

    @AfterEach
    void cleanup() {
        bookingRepo.deleteAll();
        txRepo.deleteAll();
        tierRepo.deleteAll();
        ticketRepo.deleteAll();
        userRepo.deleteAll();
    }

    private static String successPayload() {
        return successPayload(210);
    }

    private static String successPayload(int amount) {
        return """
            {"Body":{"stkCallback":{"CheckoutRequestID":"%s","ResultCode":0,
              "CallbackMetadata":{"Item":[
                {"Name":"Amount","Value":%d},
                {"Name":"MpesaReceiptNumber","Value":"RCPT123"}]}}}}
            """.formatted(CHECKOUT_ID, amount);
    }

    private int postCallback(String token, String payload) throws Exception {
        return mockMvc.perform(post("/api/payments/mpesa-callback/" + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andReturn().getResponse().getStatus();
    }

    private void darajaSays(boolean paid) {
        when(mpesaService.queryStkStatus(anyString()))
                .thenReturn(new MpesaService.StkQueryResult(paid, paid ? "0" : "1032", "test"));
    }

    private String txStatus() {
        return txRepo.findByCheckoutRequestID(CHECKOUT_ID).orElseThrow().getStatus();
    }

    private void assertNothingFulfilled() {
        assertThat(bookingRepo.count()).as("no booking").isZero();
        assertThat(tierRepo.findById(savedTier.getId()).orElseThrow().getRemainingQuantity())
                .as("stock untouched").isEqualTo(10);
        assertThat(txRepo.findByCheckoutRequestID(CHECKOUT_ID).orElseThrow().getStatus())
                .as("transaction still pending").isEqualTo("PENDING");
    }

    @Test
    void anonymousForgedCallbackOnLegacyUrlIsRejected() throws Exception {
        mockMvc.perform(post("/api/payments/mpesa-callback")
                .contentType(MediaType.APPLICATION_JSON)
                .content(successPayload()));

        assertNothingFulfilled();
    }

    @Test
    void callbackWithWrongTokenIsRejectedWithoutQueryingDaraja() throws Exception {
        darajaSays(true);

        int status = postCallback("not-the-secret", successPayload());

        assertThat(status).isEqualTo(404);
        assertNothingFulfilled();
        verify(mpesaService, never()).queryStkStatus(anyString());
    }

    @Test
    void validConfirmedCallbackIsFulfilledOverHttp() throws Exception {
        darajaSays(true);

        int status = postCallback(callbackSecret, successPayload());

        assertThat(status).isEqualTo(200);
        assertThat(txStatus()).isEqualTo("COMPLETED");
        assertThat(bookingRepo.count()).isEqualTo(1);
        assertThat(tierRepo.findById(savedTier.getId()).orElseThrow().getRemainingQuantity()).isEqualTo(8);
    }

    @Test
    void successCallbackThatDarajaDoesNotConfirmIsNotFulfilled() throws Exception {
        darajaSays(false);

        int status = postCallback(callbackSecret, successPayload());

        assertThat(status).isEqualTo(200);
        assertThat(txStatus()).isEqualTo("FAILED");
        assertThat(bookingRepo.count()).isZero();
        assertThat(tierRepo.findById(savedTier.getId()).orElseThrow().getRemainingQuantity()).isEqualTo(10);
    }

    @Test
    void amountMismatchIsNotFulfilledAndIsFinal() throws Exception {
        darajaSays(true);

        int first = postCallback(callbackSecret, successPayload(1));
        assertThat(first).isEqualTo(200);
        assertThat(txStatus()).isEqualTo("AMOUNT_MISMATCH");

        // A retry with the "right" amount must not reopen a transaction flagged for review.
        postCallback(callbackSecret, successPayload(210));

        assertThat(txStatus()).isEqualTo("AMOUNT_MISMATCH");
        assertThat(bookingRepo.count()).isZero();
        assertThat(tierRepo.findById(savedTier.getId()).orElseThrow().getRemainingQuantity()).isEqualTo(10);
    }

    @Test
    void darajaUnavailableReturns500AndLeavesTransactionPendingForRetry() throws Exception {
        when(mpesaService.queryStkStatus(anyString())).thenThrow(new RuntimeException("Daraja down"));

        int status = postCallback(callbackSecret, successPayload());

        assertThat(status).isEqualTo(500);
        assertNothingFulfilled();
    }
}
