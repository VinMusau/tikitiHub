package com.example.tikitihub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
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

import com.example.tikitihub.exception.MpesaUnavailableException;
import com.example.tikitihub.model.Ticket;
import com.example.tikitihub.model.TicketTier;
import com.example.tikitihub.model.User;
import com.example.tikitihub.model.UserRole;
import com.example.tikitihub.repository.TicketRepository;
import com.example.tikitihub.repository.TicketTierRepository;
import com.example.tikitihub.repository.TransactionRepository;
import com.example.tikitihub.repository.UserRepository;
import com.example.tikitihub.service.MpesaService;

import tools.jackson.databind.json.JsonMapper;

/**
 * When M-Pesa can't be reached, checkout says so plainly instead of "Something went wrong" (#26): the customer
 * learns they haven't been charged, and whether a stray PIN prompt might still turn up. A push that never left the
 * server doesn't use up the customer's push attempts; one that may have reached their phone still does.
 * The limiter is shared across the test context, so each test uses its own buyer and phone.
 */
@SpringBootTest(properties = "app.rate-limit.stk-push.per-account=2")
@AutoConfigureMockMvc
class PaymentProviderOutageTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepo;
    @Autowired private TicketRepository ticketRepo;
    @Autowired private TicketTierRepository tierRepo;
    @Autowired private TransactionRepository txRepo;
    @MockitoBean private MpesaService mpesaService;

    private TicketTier tier;

    @BeforeEach
    void setUp() {
        User organizer = saveUser("outage-organizer@example.com", UserRole.ROLE_AGENT);
        Ticket event = new Ticket();
        event.setEventName("Outage Gig");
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
    }

    @AfterEach
    void cleanup() {
        txRepo.deleteAll();
        tierRepo.deleteAll();
        ticketRepo.deleteAll();
        userRepo.deleteAll();
    }

    @Test
    void anUnreachableMpesaIsA503ThatSaysTheCustomerWasNotCharged() throws Exception {
        String buyer = saveUser("outage-buyer-a@example.com", UserRole.ROLE_CUSTOMER).getEmail();
        darajaFails(false);

        MockHttpServletResponse res = stkPush(buyer, "0744000001");

        assertThat(res.getStatus()).isEqualTo(503);
        String error = error(res);
        assertThat(error).contains("M-Pesa", "not been charged").doesNotContain("Something went wrong");
        assertThat(res.getContentAsString()).as("no internals").doesNotContain("Daraja", "Exception\"", "token");
        assertThat(txRepo.count()).as("no pending payment recorded").isZero();
    }

    @Test
    void aPushThatMayHaveReachedThePhoneWarnsNotToEnterThePin() throws Exception {
        String buyer = saveUser("outage-buyer-b@example.com", UserRole.ROLE_CUSTOMER).getEmail();
        darajaFails(true);

        MockHttpServletResponse res = stkPush(buyer, "0744000002");

        assertThat(res.getStatus()).isEqualTo(503);
        assertThat(error(res)).contains("not been charged", "don't enter your PIN");
    }

    @Test
    void pushesThatNeverLeftTheServerDoNotUseUpTheLimit() throws Exception {
        String buyer = saveUser("outage-buyer-c@example.com", UserRole.ROLE_CUSTOMER).getEmail();
        darajaFails(false);
        for (int i = 0; i < 3; i++) {
            assertThat(stkPush(buyer, "0744000003").getStatus()).isEqualTo(503);
        }

        darajaRecovers();

        // The limit is 2 per account: three failed attempts would have blocked this if they had counted.
        assertThat(stkPush(buyer, "0744000003").getStatus()).isEqualTo(200);
    }

    @Test
    void pushesThatMayHaveReachedThePhoneStillCount() throws Exception {
        String buyer = saveUser("outage-buyer-d@example.com", UserRole.ROLE_CUSTOMER).getEmail();
        darajaFails(true);
        stkPush(buyer, "0744000004");
        stkPush(buyer, "0744000004");

        darajaRecovers();

        assertThat(stkPush(buyer, "0744000004").getStatus()).isEqualTo(429);
    }

    // ---------------------------------------------------------------- helpers

    private void darajaFails(boolean pushMayHaveBeenSent) {
        doThrow(new MpesaUnavailableException("simulated Daraja failure", pushMayHaveBeenSent, null))
                .when(mpesaService).initiateStkPush(anyString(), anyString(), anyString());
    }

    private void darajaRecovers() {
        doReturn(Map.of("ResponseCode", "0", "CheckoutRequestID", "ws_CO_OUTAGE_OK"))
                .when(mpesaService).initiateStkPush(anyString(), anyString(), anyString());
    }

    private MockHttpServletResponse stkPush(String buyer, String phone) throws Exception {
        return mockMvc.perform(post("/api/payments/stk-push")
                        .with(user(buyer).roles("CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\": \"%s\", \"tierId\": %d, \"quantity\": 1}".formatted(phone, tier.getId())))
                .andReturn().getResponse();
    }

    private static String error(MockHttpServletResponse res) throws Exception {
        return JSON.readTree(res.getContentAsString()).path("error").asString();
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
