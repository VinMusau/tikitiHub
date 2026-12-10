package com.example.tikitihub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.Arrays;
import java.util.List;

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

import jakarta.servlet.http.Cookie;

/**
 * The session token lives in an HttpOnly cookie that page scripts can't read, so an XSS bug can't steal it.
 * Because browsers attach that cookie automatically, writes made with it also need a CSRF token.
 */
@SpringBootTest
@AutoConfigureMockMvc
class CookieAuthTest {

    private static final String EMAIL = "cookie-user@example.com";
    private static final String PASSWORD = "Str0ng!Pass";
    private static final String SESSION = "tikiti_session";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepo;
    @Autowired private PasswordEncoder passwordEncoder;

    @BeforeEach
    void setUp() {
        User u = new User();
        u.setEmail(EMAIL);
        u.setFullName("Cookie User");
        u.setPassword(passwordEncoder.encode(PASSWORD));
        u.setRole(UserRole.ROLE_CUSTOMER);
        u.setEnabled(true);
        userRepo.save(u);
    }

    @AfterEach
    void cleanup() {
        userRepo.deleteAll();
    }

    @Test
    void loginSetsAnHttpOnlyStrictCookieAndReturnsNoToken() throws Exception {
        MockHttpServletResponse res = login();

        assertThat(res.getStatus()).isEqualTo(200);
        String setCookie = setCookieFor(res, SESSION);
        assertThat(setCookie).contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/api");
        assertThat(setCookie).containsPattern("Max-Age=\\d+");
        assertThat(res.getContentAsString()).as("page scripts must never see the token").doesNotContain("token");
        assertThat(res.getContentAsString()).contains(EMAIL, "ROLE_CUSTOMER");
    }

    @Test
    void theCookieAuthenticatesRequests() throws Exception {
        Cookie session = sessionCookie(login());

        MockHttpServletResponse me = mockMvc.perform(get("/api/auth/me").cookie(session)).andReturn().getResponse();

        assertThat(me.getStatus()).isEqualTo(200);
        assertThat(me.getContentAsString()).contains(EMAIL, "ROLE_CUSTOMER");
    }

    @Test
    void loginAndMeIncludeTheUsersNameButNothingSecret() throws Exception {
        // Its own account: logins are limited per account, and the other tests here already use EMAIL a lot.
        User named = new User();
        named.setEmail("named-user@example.com");
        named.setFullName("Cookie User");
        named.setPassword(passwordEncoder.encode(PASSWORD));
        named.setRole(UserRole.ROLE_CUSTOMER);
        named.setEnabled(true);
        userRepo.save(named);
        MockHttpServletResponse login = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"named-user@example.com\", \"password\": \"%s\"}".formatted(PASSWORD)))
                .andReturn().getResponse();
        String me = mockMvc.perform(get("/api/auth/me").cookie(sessionCookie(login))).andReturn().getResponse()
                .getContentAsString();

        // The profile header shows the name instead of the email twice (#28).
        assertThat(login.getContentAsString()).contains("\"fullName\":\"Cookie User\"");
        assertThat(me).contains("\"fullName\":\"Cookie User\"");
        assertThat(me).doesNotContain("password", "verificationToken", "$2a$");
    }

    @Test
    void meWithoutTheCookieIsUnauthorized() throws Exception {
        assertThat(mockMvc.perform(get("/api/auth/me")).andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void aBearerHeaderNoLongerAuthenticates() throws Exception {
        String jwt = sessionCookie(login()).getValue();

        int status = mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + jwt))
                .andReturn().getResponse().getStatus();

        assertThat(status).as("the token is only accepted from the HttpOnly cookie").isEqualTo(401);
    }

    @Test
    void cookieAuthenticatedWriteWithoutCsrfTokenIsRefused() throws Exception {
        Cookie session = sessionCookie(login());

        MockHttpServletResponse res = mockMvc.perform(post("/api/auth/logout").cookie(session)).andReturn().getResponse();

        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getHeaders("Set-Cookie")).noneMatch(c -> c.startsWith(SESSION + "="));
    }

    @Test
    void logoutWithCsrfTokenClearsTheCookie() throws Exception {
        Cookie session = sessionCookie(login());

        MockHttpServletResponse res = mockMvc.perform(withCsrf(post("/api/auth/logout").cookie(session)))
                .andReturn().getResponse();

        assertThat(res.getStatus()).isEqualTo(204);
        assertThat(setCookieFor(res, SESSION)).contains("Max-Age=0");
    }

    @Test
    void csrfTokenFromAnotherBrowserIsRefused() throws Exception {
        Cookie session = sessionCookie(login());
        MockHttpServletResponse csrf = mockMvc.perform(get("/api/auth/csrf")).andReturn().getResponse();
        String header = csrfToken(csrf);
        // The attacker's own CSRF cookie: a header token must match the victim's cookie, not just any.
        Cookie otherCookie = new Cookie("XSRF-TOKEN", "attacker-chosen-value");

        int status = mockMvc.perform(post("/api/auth/logout").cookie(session, otherCookie).header("X-XSRF-TOKEN", header))
                .andReturn().getResponse().getStatus();

        assertThat(status).isEqualTo(403);
    }

    // ---------------------------------------------------------------- one CSRF token per session (#15)

    @Test
    void signedInRequestsDoNotClearTheCsrfCookie() throws Exception {
        Cookie session = sessionCookie(login());
        MockHttpServletResponse csrf = mockMvc.perform(get("/api/auth/csrf").cookie(session)).andReturn().getResponse();
        Cookie csrfCookie = csrf.getCookie("XSRF-TOKEN");

        MockHttpServletResponse me = mockMvc.perform(get("/api/auth/me").cookie(session, csrfCookie)).andReturn().getResponse();

        assertThat(me.getStatus()).isEqualTo(200);
        assertThat(me.getHeaders("Set-Cookie")).as("a read must not wipe the token the page is holding")
                .noneMatch(c -> c.startsWith("XSRF-TOKEN="));
    }

    @Test
    void oneCsrfTokenCoversSeveralWritesAndReadsInBetween() throws Exception {
        Cookie session = sessionCookie(login());
        MockHttpServletResponse csrf = mockMvc.perform(get("/api/auth/csrf").cookie(session)).andReturn().getResponse();
        Cookie csrfCookie = csrf.getCookie("XSRF-TOKEN");
        String token = csrfToken(csrf);

        int first = csrfCheckedWrite(session, csrfCookie, token);
        mockMvc.perform(get("/api/auth/me").cookie(session, csrfCookie));
        int second = csrfCheckedWrite(session, csrfCookie, token);

        // 400: past the CSRF check and refused by validation (the body is empty). 403 would mean the token was dropped.
        assertThat(first).isEqualTo(400);
        assertThat(second).isEqualTo(400);
    }

    @Test
    void aCsrfTokenFromBeforeLoginIsReplacedAtLogin() throws Exception {
        MockHttpServletResponse csrf = mockMvc.perform(get("/api/auth/csrf")).andReturn().getResponse();
        Cookie preLoginCookie = csrf.getCookie("XSRF-TOKEN");
        String preLoginToken = csrfToken(csrf);

        MockHttpServletResponse login = mockMvc.perform(post("/api/auth/login").cookie(preLoginCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"%s\", \"password\": \"%s\"}".formatted(EMAIL, PASSWORD)))
                .andReturn().getResponse();

        assertThat(setCookieFor(login, "XSRF-TOKEN")).as("login clears the old token").contains("Max-Age=0");
        // The browser drops the cleared cookie, so the old header token has nothing to match any more.
        Cookie afterLogin = login.getCookie("XSRF-TOKEN");
        int status = mockMvc.perform(post("/api/payments/stk-push").cookie(sessionCookie(login), afterLogin)
                        .header("X-XSRF-TOKEN", preLoginToken).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andReturn().getResponse().getStatus();
        assertThat(status).as("a token from before sign-in must not work after it").isEqualTo(403);
    }

    @Test
    void logoutClearsTheCsrfCookie() throws Exception {
        Cookie session = sessionCookie(login());

        MockHttpServletResponse res = mockMvc.perform(withCsrf(post("/api/auth/logout").cookie(session)))
                .andReturn().getResponse();

        assertThat(res.getStatus()).isEqualTo(204);
        assertThat(setCookieFor(res, "XSRF-TOKEN")).contains("Max-Age=0");
    }

    private int csrfCheckedWrite(Cookie session, Cookie csrfCookie, String token) throws Exception {
        return mockMvc.perform(post("/api/payments/stk-push").cookie(session, csrfCookie).header("X-XSRF-TOKEN", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andReturn().getResponse().getStatus();
    }

    // ---------------------------------------------------------------- helpers

    private MockHttpServletResponse login() throws Exception {
        return mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"%s\", \"password\": \"%s\"}".formatted(EMAIL, PASSWORD)))
                .andReturn().getResponse();
    }

    /** Fetches a CSRF token the way the frontend does and attaches it, cookie and header. */
    private MockHttpServletRequestBuilder withCsrf(MockHttpServletRequestBuilder req) throws Exception {
        MockHttpServletResponse csrf = mockMvc.perform(get("/api/auth/csrf")).andReturn().getResponse();
        Cookie csrfCookie = csrf.getCookie("XSRF-TOKEN");
        assertThat(csrfCookie).as("GET /api/auth/csrf sets the CSRF cookie").isNotNull();
        assertThat(csrfCookie.isHttpOnly()).isTrue();
        Cookie[] existing = req.buildRequest(new org.springframework.mock.web.MockServletContext()).getCookies();
        List<Cookie> all = new java.util.ArrayList<>(existing == null ? List.of() : Arrays.asList(existing));
        all.add(csrfCookie);
        return req.cookie(all.toArray(new Cookie[0])).header("X-XSRF-TOKEN", csrfToken(csrf));
    }

    private static String csrfToken(MockHttpServletResponse csrf) throws Exception {
        String body = csrf.getContentAsString();
        int i = body.indexOf("\"token\":\"");
        assertThat(i).as("csrf endpoint returns the token: " + body).isNotNegative();
        return body.substring(i + 9, body.indexOf('"', i + 9));
    }

    private static Cookie sessionCookie(MockHttpServletResponse res) {
        Cookie c = res.getCookie(SESSION);
        assertThat(c).as("login sets " + SESSION).isNotNull();
        return c;
    }

    private static String setCookieFor(MockHttpServletResponse res, String name) {
        return res.getHeaders("Set-Cookie").stream()
                .filter(c -> c.startsWith(name + "="))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no Set-Cookie for " + name + ": " + res.getHeaders("Set-Cookie")));
    }
}
