package com.example.tikitihub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.example.tikitihub.model.User;
import com.example.tikitihub.model.UserRole;
import com.example.tikitihub.repository.UserRepository;

/**
 * Auth endpoints must not reveal which emails are registered or verified, must throttle guessing,
 * and the verify endpoint must not claim success for a bad link.
 *
 * Each test uses its own client IP and emails, because the rate limiter is shared across the context.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AuthHardeningTest {

    private static final String PASSWORD = "Str0ng!Pass";
    private static final String VERIFIED = "verified@example.com";
    private static final String UNVERIFIED = "unverified@example.com";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepo;
    @Autowired private PasswordEncoder passwordEncoder;

    @BeforeEach
    void setUp() {
        saveUser(VERIFIED, true);
        saveUser(UNVERIFIED, false);
    }

    @AfterEach
    void cleanup() {
        userRepo.deleteAll();
    }

    // ---------------------------------------------------------------- step 10: enumeration

    @Test
    void unknownEmailAndWrongPasswordLookIdentical() throws Exception {
        MockHttpServletResponse unknown = login("10.0.0.1", "nobody@example.com", "Wr0ng!Pass");
        MockHttpServletResponse wrongPw = login("10.0.0.1", VERIFIED, "Wr0ng!Pass");

        assertThat(unknown.getStatus()).isEqualTo(401);
        assertThat(wrongPw.getStatus()).isEqualTo(401);
        assertThat(errorOf(unknown)).isEqualTo(errorOf(wrongPw));
    }

    @Test
    void unverifiedAccountIsNotRevealedWithoutTheRightPassword() throws Exception {
        MockHttpServletResponse res = login("10.0.0.2", UNVERIFIED, "Wr0ng!Pass");

        assertThat(res.getStatus()).as("wrong password must look like any other bad login").isEqualTo(401);
    }

    @Test
    void unverifiedAccountWithCorrectPasswordIsToldToVerify() throws Exception {
        MockHttpServletResponse res = login("10.0.0.3", UNVERIFIED, PASSWORD);

        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).doesNotContain("token");
        assertThat(res.getCookie("tikiti_session")).as("an unverified account gets no session").isNull();
    }

    @Test
    void verifiedAccountWithCorrectPasswordGetsToken() throws Exception {
        MockHttpServletResponse res = login("10.0.0.4", VERIFIED, PASSWORD);

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getCookie("tikiti_session")).as("signed in via the session cookie").isNotNull();
    }

    @Test
    void registeringAnExistingEmailLooksLikeANewRegistration() throws Exception {
        MockHttpServletResponse fresh = register("10.0.0.5", "brand-new@example.com", "New Person");
        MockHttpServletResponse existing = register("10.0.0.5", VERIFIED, "Someone Else");

        assertThat(fresh.getStatus()).isEqualTo(201);
        assertThat(existing.getStatus()).isEqualTo(fresh.getStatus());
        assertThat(existing.getContentAsString()).isEqualTo(fresh.getContentAsString());
        assertThat(userRepo.findByEmail(VERIFIED).orElseThrow().getFullName())
                .as("existing account untouched").isEqualTo(VERIFIED);
    }

    // ---------------------------------------------------------------- step 10: rate limiting

    @Test
    void repeatedLoginAttemptsForOneAccountAreThrottled() throws Exception {
        // Own account: the per-account window outlives this test and would throttle the shared users.
        String target = "throttled@example.com";
        saveUser(target, true);

        int lastStatus = 0;
        // Spread across IPs so only the per-account limit can trigger.
        for (int i = 0; i < 11; i++) {
            lastStatus = login("10.1.0." + i, target, "Wr0ng!Pass" + i).getStatus();
        }
        assertThat(lastStatus).isEqualTo(429);

        // Even the right password is refused while throttled.
        assertThat(login("10.1.0.99", target, PASSWORD).getStatus()).isEqualTo(429);
    }

    @Test
    void repeatedRegistrationsFromOneAddressAreThrottled() throws Exception {
        int lastStatus = 0;
        for (int i = 0; i < 11; i++) {
            lastStatus = register("10.2.0.1", "flood-" + i + "@example.com", "Flood " + i).getStatus();
        }
        assertThat(lastStatus).isEqualTo(429);
    }

    // ---------------------------------------------------------------- step 13: verify

    @Test
    void unknownVerificationTokenIsAnErrorNotASuccess() throws Exception {
        MockHttpServletResponse res = mockMvc.perform(get("/api/auth/verify").param("token", "not-a-real-token"))
                .andReturn().getResponse();

        assertThat(res.getStatus()).isEqualTo(400);
        assertThat(res.getContentAsString()).doesNotContain("activated");
    }

    @Test
    void validVerificationTokenActivatesOnce() throws Exception {
        User u = userRepo.findByEmail(UNVERIFIED).orElseThrow();
        String token = u.getVerificationToken();

        assertThat(mockMvc.perform(get("/api/auth/verify").param("token", token)).andReturn().getResponse().getStatus())
                .isEqualTo(200);
        assertThat(userRepo.findByEmail(UNVERIFIED).orElseThrow().isEnabled()).isTrue();
        assertThat(mockMvc.perform(get("/api/auth/verify").param("token", token)).andReturn().getResponse().getStatus())
                .as("a used link is no longer valid").isEqualTo(400);
    }

    // ---------------------------------------------------------------- helpers

    private void saveUser(String email, boolean enabled) {
        User u = new User();
        u.setEmail(email);
        u.setFullName(email);
        u.setPassword(passwordEncoder.encode(PASSWORD));
        u.setRole(UserRole.ROLE_CUSTOMER);
        u.setEnabled(enabled);
        u.setVerificationToken(enabled ? null : "verify-" + System.nanoTime());
        userRepo.save(u);
    }

    private static MockHttpServletRequestBuilder from(MockHttpServletRequestBuilder b, String ip) {
        return b.with(req -> {
            req.setRemoteAddr(ip);
            return req;
        });
    }

    private MockHttpServletResponse login(String ip, String email, String password) throws Exception {
        return mockMvc.perform(from(post("/api/auth/login"), ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"%s\", \"password\": \"%s\"}".formatted(email, password)))
                .andReturn().getResponse();
    }

    private MockHttpServletResponse register(String ip, String email, String name) throws Exception {
        return mockMvc.perform(from(post("/api/auth/register"), ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"%s\", \"password\": \"%s\", \"fullName\": \"%s\"}"
                                .formatted(email, PASSWORD, name)))
                .andReturn().getResponse();
    }

    private static String errorOf(MockHttpServletResponse res) throws Exception {
        String body = res.getContentAsString();
        int i = body.indexOf("\"error\":\"");
        if (i < 0) return body;
        int start = i + 9;
        return body.substring(start, body.indexOf('"', start));
    }
}
