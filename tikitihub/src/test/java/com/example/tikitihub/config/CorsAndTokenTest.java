package com.example.tikitihub.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.web.servlet.MockMvc;

import com.example.tikitihub.model.User;
import com.example.tikitihub.model.UserRole;
import com.example.tikitihub.repository.UserRepository;
import com.example.tikitihub.service.CustomUserDetailsService;
import com.example.tikitihub.service.JwtService;

@SpringBootTest
@AutoConfigureMockMvc
class CorsAndTokenTest {

    private static final String ALLOWED = "http://localhost:5173"; // src/test/resources/application.properties

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepo;
    @Autowired private JwtService jwtService;
    @Autowired private CustomUserDetailsService userDetailsService;

    @AfterEach
    void cleanup() {
        userRepo.deleteAll();
    }

    // ---------------------------------------------------------------- CORS

    @Test
    void preflightFromAllowedOriginIsAllowedWithCredentials() throws Exception {
        MockHttpServletResponse res = preflight(ALLOWED);

        assertThat(res.getHeader("Access-Control-Allow-Origin")).isEqualTo(ALLOWED);
        assertThat(res.getHeader("Access-Control-Allow-Credentials"))
                .as("the session is a cookie, so the frontend's origin must be allowed to send it").isEqualTo("true");
    }

    @Test
    void retryAfterIsReadableByTheFrontend() throws Exception {
        MockHttpServletResponse res = mockMvc.perform(get("/api/tickets").header("Origin", ALLOWED))
                .andReturn().getResponse();

        assertThat(res.getHeader("Access-Control-Expose-Headers"))
                .as("the UI reads Retry-After to say how long to wait after a 429").contains("Retry-After");
    }

    @Test
    void preflightFromOtherOriginsIsRefused() throws Exception {
        assertThat(preflight("https://evil.example").getHeader("Access-Control-Allow-Origin")).isNull();
        assertThat(preflight("http://localhost:9999").getHeader("Access-Control-Allow-Origin")).isNull();
    }

    @Test
    void wildcardOriginsAreRejectedAtStartup() {
        assertThatThrownBy(() -> SecurityConfig.validateAllowedOrigins(List.of("*")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> SecurityConfig.validateAllowedOrigins(List.of("https://*")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> SecurityConfig.validateAllowedOrigins(List.of()))
                .isInstanceOf(IllegalStateException.class);
        // Port wildcards on localhost stay allowed for the dev profile.
        SecurityConfig.validateAllowedOrigins(List.of("http://localhost:*", "https://tikitihub.example"));
    }

    // ---------------------------------------------------------------- tokens

    @Test
    void tokenStopsWorkingOnceTheAccountIsDisabled() throws Exception {
        User u = new User();
        u.setEmail("soon-disabled@example.com");
        u.setFullName("Soon Disabled");
        u.setPassword("$2a$10$dummyHashedPasswordForTestsOnly");
        u.setRole(UserRole.ROLE_CUSTOMER);
        u.setEnabled(true);
        u = userRepo.save(u);

        UserDetails details = userDetailsService.loadUserByUsername(u.getEmail());
        String token = jwtService.generateToken(details);
        assertThat(myBookings(token)).isEqualTo(200);

        u.setEnabled(false);
        userRepo.save(u);

        assertThat(myBookings(token)).as("a disabled account's outstanding tokens are refused").isEqualTo(401);
    }

    private MockHttpServletResponse preflight(String origin) throws Exception {
        return mockMvc.perform(options("/api/tickets")
                        .header("Origin", origin)
                        .header("Access-Control-Request-Method", "GET"))
                .andReturn().getResponse();
    }

    private int myBookings(String token) throws Exception {
        return mockMvc.perform(get("/api/bookings/my-bookings").cookie(new jakarta.servlet.http.Cookie("tikiti_session", token)))
                .andReturn().getResponse().getStatus();
    }
}
