package com.example.tikitihub.security;

import java.io.IOException;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Per-client-address limits on the unauthenticated auth endpoints. Per-account login limits are
 * applied in AuthController, where the email is known.
 *
 * Limits are deliberately generous per address: many Kenyan mobile users share one public IP
 * through carrier NAT. The client address is {@code request.getRemoteAddr()}; behind a reverse proxy,
 * set {@code server.forward-headers-strategy=native} so it reflects the real client.
 */
@Component
public class AuthRateLimitFilter extends OncePerRequestFilter {

    private final RateLimiter rateLimiter;
    private final int loginPerIp;
    private final int registerPerIp;
    private final Duration loginWindow;
    private final Duration registerWindow;

    public AuthRateLimitFilter(RateLimiter rateLimiter,
                               @Value("${app.rate-limit.login.per-ip:30}") int loginPerIp,
                               @Value("${app.rate-limit.login.per-ip-window:PT1M}") Duration loginWindow,
                               @Value("${app.rate-limit.register.per-ip:10}") int registerPerIp,
                               @Value("${app.rate-limit.register.per-ip-window:PT15M}") Duration registerWindow) {
        this.rateLimiter = rateLimiter;
        this.loginPerIp = loginPerIp;
        this.loginWindow = loginWindow;
        this.registerPerIp = registerPerIp;
        this.registerWindow = registerWindow;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI();
        return !path.equals("/api/auth/login") && !path.equals("/api/auth/register");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean isLogin = request.getRequestURI().equals("/api/auth/login");
        String key = (isLogin ? "login-ip:" : "register-ip:") + request.getRemoteAddr();
        long retryAfter = isLogin
                ? rateLimiter.tryAcquire(key, loginPerIp, loginWindow)
                : rateLimiter.tryAcquire(key, registerPerIp, registerWindow);

        if (retryAfter > 0) {
            response.setStatus(429);
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"status\":429,\"error\":\"Too many attempts. Please wait and try again.\","
                    + "\"type\":\"TooManyRequests\"}");
            return;
        }
        chain.doFilter(request, response);
    }
}
