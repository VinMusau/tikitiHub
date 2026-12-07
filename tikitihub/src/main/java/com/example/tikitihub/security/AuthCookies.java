package com.example.tikitihub.security;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The session cookie that carries the JWT. HttpOnly so page scripts (and an XSS bug) can't read it,
 * SameSite=Strict so other sites can't make the browser send it, and scoped to /api.
 */
@Component
public class AuthCookies {

    public static final String SESSION = "tikiti_session";
    public static final String PATH = "/api";

    private final boolean secure;
    private final Duration maxAge;

    public AuthCookies(@Value("${app.auth.cookie.secure:true}") boolean secure,
                       @Value("${jwt.expiration-ms}") long expirationMs) {
        this.secure = secure;
        this.maxAge = Duration.ofMillis(expirationMs);
    }

    public boolean secure() {
        return secure;
    }

    public ResponseCookie session(String jwt) {
        return base(jwt).maxAge(maxAge).build();
    }

    public ResponseCookie cleared() {
        return base("").maxAge(Duration.ZERO).build();
    }

    /** The JWT from the session cookie, or null. */
    public static String sessionToken(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie c : cookies) {
            if (SESSION.equals(c.getName()) && c.getValue() != null && !c.getValue().isBlank()) {
                return c.getValue();
            }
        }
        return null;
    }

    private ResponseCookie.ResponseCookieBuilder base(String value) {
        return ResponseCookie.from(SESSION, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Strict")
                .path(PATH);
    }
}
