package com.example.tikitihub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.tikitihub.model.Booking;
import com.example.tikitihub.model.Ticket;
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
 * Money is exact (BigDecimal), the server alone decides the fee, an event's stock is whatever its tiers
 * hold, and event input is validated before anything is saved.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PricingAndStockTest {

    static final String ORGANIZER = "pricing-organizer@example.com";
    static final String BUYER = "pricing-buyer@example.com";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepo;
    @Autowired private TicketRepository ticketRepo;
    @Autowired private TicketTierRepository tierRepo;
    @Autowired private BookingRepository bookingRepo;
    @Autowired private TransactionRepository txRepo;
    @Autowired private PlatformTransactionManager txManager;
    @MockitoBean private MpesaService mpesaService;

    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void setUp() {
        saveUser(ORGANIZER, UserRole.ROLE_AGENT);
        saveUser(BUYER, UserRole.ROLE_CUSTOMER);
    }

    @AfterEach
    void cleanup() {
        bookingRepo.deleteAll();
        txRepo.deleteAll();
        tierRepo.deleteAll();
        ticketRepo.deleteAll();
        userRepo.deleteAll();
    }

    // ---------------------------------------------------------------- step 16: exact money, server-owned fee

    @Test
    void signedOutVisitorsCanSeeTheQuoteButNotPay() throws Exception {
        // The event page shows the real total, fee included, before anyone signs in (#29). Paying still needs a login.
        TicketTier tier = tierOf(createEventAs(ORGANIZER, tierJson("GA", "1000", 10)), "GA");

        var quote = mockMvc.perform(get("/api/payments/quote")
                        .param("tierId", tier.getId().toString()).param("quantity", "1"))
                .andReturn().getResponse();
        int push = mockMvc.perform(post("/api/payments/stk-push").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\": \"0712345678\", \"tierId\": %d, \"quantity\": 1}".formatted(tier.getId())))
                .andReturn().getResponse().getStatus();

        assertThat(quote.getStatus()).isEqualTo(200);
        assertThat(quote.getContentAsString()).contains("\"total\":1050");
        assertThat(push).isIn(401, 403);
    }

    @Test
    void quoteIsExactAndUsesTheServerFee() throws Exception {
        TicketTier tier = tierOf(createEventAs(ORGANIZER, tierJson("GA", "99.99", 10)), "GA");

        JsonNode quote = quote(tier.getId(), 3);

        assertThat(quote.get("unitPrice").decimalValue()).isEqualByComparingTo("99.99");
        assertThat(quote.get("subtotal").decimalValue()).isEqualByComparingTo("299.97");
        assertThat(quote.get("feePercent").decimalValue()).isEqualByComparingTo("5");
        // 299.97 * 1.05 = 314.9685 → M-Pesa takes whole shillings → 315; the fee is the difference.
        assertThat(quote.get("total").decimalValue()).isEqualByComparingTo("315");
        assertThat(quote.get("fee").decimalValue()).isEqualByComparingTo("15.03");
    }

    @Test
    @WithMockUser(username = BUYER, authorities = "ROLE_CUSTOMER")
    void stkPushChargesExactlyTheQuotedTotal() throws Exception {
        TicketTier tier = tierOf(createEventAs(ORGANIZER, tierJson("GA", "99.99", 10)), "GA");
        when(mpesaService.initiateStkPush(anyString(), anyString(), anyString()))
                .thenReturn(Map.of("ResponseCode", "0", "CheckoutRequestID", "ws_CO_PRICING_1"));

        int status = mockMvc.perform(post("/api/payments/stk-push").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\": \"0712345678\", \"tierId\": %d, \"quantity\": 3}".formatted(tier.getId())))
                .andReturn().getResponse().getStatus();

        assertThat(status).isEqualTo(200);
        verify(mpesaService).initiateStkPush(eq("254712345678"), eq("315"), anyString());
        Transaction tx = txRepo.findByCheckoutRequestID("ws_CO_PRICING_1").orElseThrow();
        assertThat(tx.getTotalAmount()).isEqualByComparingTo("315");
    }

    @Test
    void tierPricesAreStoredExactly() throws Exception {
        Ticket event = createEventAs(ORGANIZER, tierJson("VIP", "1234.56", 5));

        assertThat(new BigDecimal(tierOf(event, "VIP").getPrice().toString())).isEqualByComparingTo("1234.56");
    }

    @Test
    void organizerRevenueIsExact() throws Exception {
        Ticket event = createEventAs(ORGANIZER, tierJson("GA", "99.99", 10));
        TicketTier tier = tierOf(event, "GA");
        Booking b = new Booking();
        b.setBuyer(userRepo.findByEmail(BUYER).orElseThrow());
        b.setEventTicket(event);
        b.setTicketTier(tier);
        b.setQuantity(3);
        bookingRepo.save(b);

        JsonNode sales = json.readTree(as(ORGANIZER, get("/api/bookings/organizer-sales")).getContentAsString());

        // As doubles, 99.99 * 3 = 299.96999999999997.
        assertThat(sales.get(0).get("totalRevenue").decimalValue()).isEqualByComparingTo("299.97");
        assertThat(sales.get(0).get("tiers").get(0).get("revenue").decimalValue()).isEqualByComparingTo("299.97");
    }

    @Test
    void eventPriceIsTheCheapestTierNotWhatTheClientSent() throws Exception {
        Ticket event = createEventAs(ORGANIZER, tierJson("VIP", "2500", 5) + "," + tierJson("GA", "750", 50));

        assertThat(event.getPrice()).isEqualByComparingTo("750");
    }

    // ---------------------------------------------------------------- step 17: tiers own the stock

    @Test
    void eventStockIsTheSumOfItsTiersNotAClientNumber() throws Exception {
        MockHttpServletResponse res = as(ORGANIZER, post("/api/tickets").contentType(MediaType.APPLICATION_JSON)
                .content(eventJson(futureDate(), null, tierJson("VIP", "2500", 30) + "," + tierJson("GA", "750", 20))));

        assertThat(res.getStatus()).isEqualTo(201);
        JsonNode body = json.readTree(res.getContentAsString());
        assertThat(body.get("totalQuantity").asInt()).isEqualTo(50);
        assertThat(body.get("remainingQuantity").asInt()).isEqualTo(50);
    }

    @Test
    void changingATierCapacityChangesTheEventCapacity() throws Exception {
        Ticket event = createEventAs(ORGANIZER, tierJson("GA", "750", 20));
        TicketTier ga = tierOf(event, "GA");

        MockHttpServletResponse res = as(ORGANIZER, put("/api/tickets/" + event.getId()).contentType(MediaType.APPLICATION_JSON)
                .content(eventJson(futureDate(), null,
                        "{\"id\": %d, \"name\": \"GA\", \"price\": 750, \"totalQuantity\": 35}".formatted(ga.getId()))));

        assertThat(res.getStatus()).isEqualTo(200);
        JsonNode body = json.readTree(res.getContentAsString());
        assertThat(body.get("totalQuantity").asInt()).isEqualTo(35);
        assertThat(body.get("remainingQuantity").asInt()).isEqualTo(35);
    }

    @Test
    void eventIsSoldOutWhenEveryTierIsSoldOut() throws Exception {
        Ticket event = createEventAs(ORGANIZER, tierJson("VIP", "2500", 2) + "," + tierJson("GA", "750", 3));
        sell(tierOf(event, "VIP"), 2);
        sell(tierOf(event, "GA"), 3);

        JsonNode body = json.readTree(mockMvc.perform(get("/api/tickets/" + event.getId()))
                .andReturn().getResponse().getContentAsString());

        assertThat(body.get("remainingQuantity").asInt()).isZero();
        assertThat(body.get("status").asString()).isEqualTo("SOLD_OUT");
    }

    @Test
    void eventWithoutTiersIsRejected() throws Exception {
        MockHttpServletResponse res = as(ORGANIZER, post("/api/tickets").contentType(MediaType.APPLICATION_JSON)
                .content(eventJson(futureDate(), null, "")));

        assertThat(res.getStatus()).isEqualTo(400);
        assertThat(ticketRepo.count()).isZero();
    }

    // ---------------------------------------------------------------- step 18: validation

    @Test
    void pastEventDateIsRejected() throws Exception {
        assertRejected(eventJson(LocalDateTime.now().minusDays(1).withNano(0).toString(), null, tierJson("GA", "100", 5)));
    }

    @Test
    void nonHttpImageUrlIsRejected() throws Exception {
        assertRejected(eventJson(futureDate(), "javascript:alert(1)", tierJson("GA", "100", 5)));
    }

    @Test
    void priceWithMoreThanTwoDecimalsIsRejected() throws Exception {
        assertRejected(eventJson(futureDate(), null, tierJson("GA", "100.005", 5)));
    }

    @Test
    void duplicateTierIdsInAnUpdateAreRejected() throws Exception {
        Ticket event = createEventAs(ORGANIZER, tierJson("GA", "750", 20));
        TicketTier ga = tierOf(event, "GA");
        String sameTierTwice = "{\"id\": %d, \"name\": \"GA\", \"price\": 750, \"totalQuantity\": 30},".formatted(ga.getId())
                + "{\"id\": %d, \"name\": \"GA\", \"price\": 750, \"totalQuantity\": 30}".formatted(ga.getId());

        MockHttpServletResponse res = as(ORGANIZER, put("/api/tickets/" + event.getId()).contentType(MediaType.APPLICATION_JSON)
                .content(eventJson(futureDate(), null, sameTierTwice)));

        assertThat(res.getStatus()).isEqualTo(400);
        assertThat(tierRepo.findById(ga.getId()).orElseThrow().getTotalQuantity())
                .as("the capacity change must not be applied twice, or at all").isEqualTo(20);
    }

    @Test
    void invalidStkPushNeverReachesDaraja() throws Exception {
        TicketTier tier = tierOf(createEventAs(ORGANIZER, tierJson("GA", "100", 5)), "GA");

        MockHttpServletResponse res = as(BUYER, post("/api/payments/stk-push").contentType(MediaType.APPLICATION_JSON)
                .content("{\"phone\": \"0712345678\", \"tierId\": %d, \"quantity\": 0}".formatted(tier.getId())));

        assertThat(res.getStatus()).isEqualTo(400);
        verify(mpesaService, never()).initiateStkPush(anyString(), anyString(), anyString());
    }

    // ---------------------------------------------------------------- helpers

    private void assertRejected(String body) throws Exception {
        MockHttpServletResponse res = as(ORGANIZER, post("/api/tickets").contentType(MediaType.APPLICATION_JSON).content(body));
        assertThat(res.getStatus()).isEqualTo(400);
        assertThat(ticketRepo.count()).isZero();
    }

    private Ticket createEventAs(String email, String tiersJson) throws Exception {
        MockHttpServletResponse res = as(email, post("/api/tickets").contentType(MediaType.APPLICATION_JSON)
                .content(eventJson(futureDate(), null, tiersJson)));
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(201);
        long id = json.readTree(res.getContentAsString()).get("id").asLong();
        return ticketRepo.findById(id).orElseThrow();
    }

    private TicketTier tierOf(Ticket event, String name) {
        List<TicketTier> tiers = tierRepo.findByTicketId(event.getId());
        return tiers.stream().filter(t -> t.getName().equals(name)).findFirst().orElseThrow();
    }

    private JsonNode quote(Long tierId, int qty) throws Exception {
        MockHttpServletResponse res = as(BUYER, get("/api/payments/quote")
                .param("tierId", tierId.toString()).param("quantity", String.valueOf(qty)));
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(200);
        return json.readTree(res.getContentAsString());
    }

    private MockHttpServletResponse as(String email,
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req) throws Exception {
        String role = email.equals(ORGANIZER) ? "ROLE_AGENT" : "ROLE_CUSTOMER";
        return mockMvc.perform(req.with(org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.user(email).authorities(
                                new org.springframework.security.core.authority.SimpleGrantedAuthority(role))))
                .andReturn().getResponse();
    }

    private void sell(TicketTier tier, int qty) {
        new TransactionTemplate(txManager).executeWithoutResult(s -> tierRepo.decrementIfAvailable(tier.getId(), qty));
    }

    private void saveUser(String email, UserRole role) {
        User u = new User();
        u.setEmail(email);
        u.setFullName(email);
        u.setPassword("$2a$10$dummyHashedPasswordForTestsOnly");
        u.setRole(role);
        u.setEnabled(true);
        userRepo.save(u);
    }

    private static String futureDate() {
        return LocalDateTime.now().plusDays(30).withNano(0).toString();
    }

    private static String tierJson(String name, String price, int qty) {
        return "{\"name\": \"%s\", \"price\": %s, \"totalQuantity\": %d}".formatted(name, price, qty);
    }

    /** Event-level price and quantity are deliberately nonsense: the server must derive both from the tiers. */
    private static String eventJson(String date, String imageUrl, String tiersJson) {
        return """
            {"eventName": "Priced Gig", "description": "d", "venue": "Hall", "eventDate": "%s",
             "price": 1, "totalQuantity": 999, "imageUrl": %s,
             "tiers": [%s]}
            """.formatted(date, imageUrl == null ? "null" : "\"" + imageUrl + "\"", tiersJson);
    }
}
