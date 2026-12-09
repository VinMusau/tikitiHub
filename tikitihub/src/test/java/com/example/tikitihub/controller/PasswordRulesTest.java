package com.example.tikitihub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

import com.example.tikitihub.model.User;
import com.example.tikitihub.repository.UserRepository;

import tools.jackson.databind.json.JsonMapper;

/**
 * Signup accepts any password that meets the rules the page lists (#25), and when it refuses one it says which rule
 * was missed. A "special character" is anything that isn't a letter or digit, so password-manager output works.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PasswordRulesTest {

    /** Registration is limited per client address and the limiter is shared across the context: one address per call. */
    private static final AtomicInteger NEXT_IP = new AtomicInteger(1);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepo;

    @AfterEach
    void cleanup() {
        userRepo.deleteAll();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Kenya-2027-Pass",      // hyphen
            "Kenya_2027_Pass",      // underscore
            "Kenya#2027Pass",       // hash
            "Kenya 2027 Pass",      // spaces
            "Kenya.2027.Pass",      // dots
            "Kenya2027Pass£",       // a symbol outside ASCII
            "Str0ng!Pass"           // the old special characters still work
    })
    void aPasswordMeetingEveryListedRuleIsAccepted(String password) throws Exception {
        String email = "pw-" + Math.abs(password.hashCode()) + "@example.com";

        MockHttpServletResponse res = register(email, password);

        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(201);
        assertThat(userRepo.findByEmail(email)).isPresent();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Sh0rt!      | at least 8 characters",
            "kenya-2027  | an uppercase letter",
            "KENYA-2027  | a lowercase letter",
            "Kenya-Pass  | a digit",
            "Kenya2027Pass | a symbol or space"
    })
    void aRefusalNamesTheRuleThatWasMissed(String password, String rule) throws Exception {
        MockHttpServletResponse res = register("missed-rule@example.com", password);

        assertThat(res.getStatus()).isEqualTo(400);
        assertThat(errorOf(res)).contains(rule);
        assertThat(userRepo.findByEmail("missed-rule@example.com")).isEmpty();
    }

    @Test
    void aPasswordTooLongToHashIsRefusedCleanly() throws Exception {
        // BCrypt only uses the first 72 bytes and Spring Security refuses longer input outright.
        String password = "Kenya-2027-" + "x".repeat(70);

        MockHttpServletResponse res = register("too-long@example.com", password);

        assertThat(res.getStatus()).isEqualTo(400);
        assertThat(errorOf(res)).contains("72");
    }

    @Test
    void signingInWithAnOverlongPasswordIsAPlainRefusal() throws Exception {
        String email = "overlong-login@example.com";
        assertThat(register(email, "Kenya-2027-Pass").getStatus()).isEqualTo(201);
        User u = userRepo.findByEmail(email).orElseThrow();
        u.setEnabled(true);
        userRepo.save(u);

        MockHttpServletResponse login = mockMvc.perform(post("/api/auth/login").with(nextIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("email", email, "password", "x".repeat(100)))))
                .andReturn().getResponse();

        assertThat(login.getStatus()).as("a wrong password, not a server error").isEqualTo(401);
    }

    @Test
    void anAccountRegisteredWithAHyphenatedPasswordCanSignIn() throws Exception {
        String email = "hyphen-login@example.com";
        assertThat(register(email, "Kenya-2027-Pass").getStatus()).isEqualTo(201);
        User u = userRepo.findByEmail(email).orElseThrow();
        u.setEnabled(true); // stands in for clicking the verification link
        userRepo.save(u);

        MockHttpServletResponse login = mockMvc.perform(post("/api/auth/login").with(nextIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("email", email, "password", "Kenya-2027-Pass"))))
                .andReturn().getResponse();

        assertThat(login.getStatus()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- helpers

    private MockHttpServletResponse register(String email, String password) throws Exception {
        String body = JSON.writeValueAsString(Map.of("email", email, "password", password, "fullName", "Password Tester"));
        return mockMvc.perform(post("/api/auth/register").with(nextIp())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse();
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor nextIp() {
        String ip = "10.25." + (NEXT_IP.get() / 250) + "." + (NEXT_IP.getAndIncrement() % 250 + 1);
        return req -> {
            req.setRemoteAddr(ip);
            return req;
        };
    }

    private static String errorOf(MockHttpServletResponse res) throws Exception {
        return JSON.readTree(res.getContentAsString()).path("error").asString();
    }
}
