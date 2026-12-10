package com.example.tikitihub.config;

import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AccountExpiredException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.CredentialsExpiredException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.example.tikitihub.security.AuthCookies;
import com.example.tikitihub.security.JwtAuthenticationFilter;
import com.example.tikitihub.service.CustomUserDetailsService;

import jakarta.servlet.http.HttpServletRequest;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthFilter;
    private final CustomUserDetailsService userDetailsService;
    private final AuthCookies authCookies;

    @Value("${app.cors.allowed-origins}")
    private List<String> allowedOrigins;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthFilter, CustomUserDetailsService userDetailsService,
                          AuthCookies authCookies) {
        this.jwtAuthFilter = jwtAuthFilter;
        this.userDetailsService = userDetailsService;
        this.authCookies = authCookies;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            // The session is a cookie the browser attaches by itself, so a write that carries it must also
            // carry a CSRF token the page got from GET /api/auth/csrf. Requests without the session cookie
            // (login, register, the M-Pesa callback) have no ambient credentials to abuse and are exempt.
            //
            // One token lasts the whole session. Spring's default rotates it whenever a request authenticates,
            // and with a stateless JWT that is every signed-in request: each read cleared the XSRF-TOKEN cookie
            // and the next write failed. AuthController replaces the token at login and logout instead, which
            // is the rotation that matters (it stops a token planted before sign-in from working after it).
            .csrf(csrf -> csrf
                    .csrfTokenRepository(csrfTokenRepository())
                    .requireCsrfProtectionMatcher(SecurityConfig::needsCsrfProtection)
                    .sessionAuthenticationStrategy(new NullAuthenticatedSessionStrategy()))
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .sessionManagement(session ->
                    session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth

                    // ---------- Fully public ----------
                    .requestMatchers("/error").permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/auth/me").authenticated()
                    .requestMatchers("/api/auth/**").permitAll()
                    .requestMatchers("/api/events/**").permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/payments/mpesa-callback/*").permitAll()

                    // ---------- Public read-only ticket catalog ----------
                    // Exact path only — no wildcards
                    .requestMatchers(HttpMethod.GET, "/api/tickets").permitAll()
                    // Numeric ID only — blocks /my-listings and /my-events
                    .requestMatchers(HttpMethod.GET, "/api/tickets/{id:[0-9]+}").permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/tickets/{id:[0-9]+}/tiers").permitAll()

                    // ---------- Organizer-only ticket endpoints ----------
                    .requestMatchers(HttpMethod.GET, "/api/tickets/my-listings")
                            .hasAnyAuthority("ROLE_AGENT", "ROLE_ADMIN")
                    .requestMatchers(HttpMethod.GET, "/api/tickets/my-events")
                            .hasAnyAuthority("ROLE_AGENT", "ROLE_ADMIN")
                    .requestMatchers(HttpMethod.POST, "/api/tickets/**")
                            .hasAnyAuthority("ROLE_AGENT", "ROLE_ADMIN")
                    .requestMatchers(HttpMethod.PUT, "/api/tickets/**")
                            .hasAnyAuthority("ROLE_AGENT", "ROLE_ADMIN")
                    .requestMatchers(HttpMethod.DELETE, "/api/tickets/**")
                            .hasAnyAuthority("ROLE_AGENT", "ROLE_ADMIN")

                    // ---------- Bookings — authenticated user only ----------
                    .requestMatchers(HttpMethod.GET, "/api/bookings/**").authenticated()
                    .requestMatchers(HttpMethod.POST, "/api/bookings/redeem")
                            .hasAnyAuthority("ROLE_AGENT", "ROLE_ADMIN")
                    .requestMatchers(HttpMethod.POST, "/api/bookings/**").authenticated()

                    // ---------- Payments ----------
                    // The quote only shows public tier prices and the platform fee, so the event page can show the
                    // real total before sign-in. Paying and payment status need a signed-in user.
                    .requestMatchers(HttpMethod.GET, "/api/payments/quote").permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/payments/stk-push").authenticated()
                    .requestMatchers(HttpMethod.GET, "/api/payments/*/status").authenticated()
                    .requestMatchers("/api/users/**").denyAll()

                    // ---------- Anything else requires authentication ----------
                    .anyRequest().authenticated()
            )
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((req, res, authEx) -> {
                    res.setStatus(401);
                    res.setContentType("application/json;charset=UTF-8");
                    res.setCharacterEncoding("UTF-8");
                    res.getWriter().write("{\"error\":\"Unauthorized - missing or invalid token\"}");
                })
                .accessDeniedHandler((req, res, accessEx) -> {
                    res.setStatus(403);
                    res.setContentType("application/json;charset=UTF-8");
                    res.setCharacterEncoding("UTF-8");
                    // A distinct type lets the frontend fetch a fresh CSRF token and retry once.
                    res.getWriter().write(accessEx instanceof CsrfException
                            ? "{\"error\":\"Missing or invalid CSRF token\",\"type\":\"CsrfError\"}"
                            : "{\"error\":\"Forbidden - insufficient permissions\"}");
                })
            )
            .authenticationProvider(authenticationProvider())
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    /**
     * Refuses CORS settings that would let any site call the API from a user's browser: an empty list,
     * a bare "*", or a wildcard host ("https://*"). Port wildcards ("http://localhost:*") and subdomain
     * wildcards ("https://*.example.com") are allowed.
     */
    static void validateAllowedOrigins(List<String> origins) {
        if (origins == null || origins.stream().allMatch(o -> o == null || o.isBlank())) {
            throw new IllegalStateException("app.cors.allowed-origins must list at least one origin");
        }
        for (String raw : origins) {
            String origin = raw == null ? "" : raw.trim();
            int schemeEnd = origin.indexOf("://");
            String hostAndPort = schemeEnd >= 0 ? origin.substring(schemeEnd + 3) : origin;
            String host = hostAndPort.contains(":") ? hostAndPort.substring(0, hostAndPort.indexOf(':')) : hostAndPort;
            if (origin.equals("*") || host.equals("*") || host.isEmpty()) {
                throw new IllegalStateException("Refusing wildcard CORS origin '" + origin
                        + "': list exact origins in CORS_ALLOWED_ORIGINS");
            }
        }
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        validateAllowedOrigins(allowedOrigins);
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOriginPatterns(allowedOrigins.stream().map(String::trim).toList());
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("*"));
        // Not CORS-safelisted, so the frontend can only read it (to say how long to wait after a 429) if exposed.
        configuration.setExposedHeaders(List.of("Retry-After"));
        // The session is a cookie, so the frontend's origin must be allowed to send credentials. Safe only
        // because validateAllowedOrigins refuses wildcard hosts: exactly the listed origins get this.
        configuration.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    static boolean needsCsrfProtection(HttpServletRequest request) {
        return !SAFE_METHODS.contains(request.getMethod()) && AuthCookies.sessionToken(request) != null;
    }

    /** XSRF-TOKEN cookie, HttpOnly: the page gets the token from /api/auth/csrf, never from document.cookie. */
    @Bean
    public CookieCsrfTokenRepository csrfTokenRepository() {
        CookieCsrfTokenRepository repo = new CookieCsrfTokenRepository();
        repo.setCookiePath(AuthCookies.PATH);
        repo.setCookieCustomizer(c -> c.httpOnly(true).secure(authCookies.secure()).sameSite("Strict"));
        return repo;
    }

    @Bean
    public AuthenticationProvider authenticationProvider() {
        DaoAuthenticationProvider authProvider = new DaoAuthenticationProvider(userDetailsService);
        authProvider.setPasswordEncoder(passwordEncoder());
        // Spring checks "disabled" before the password by default, which tells anyone holding just an
        // email that the account exists but is unverified. Check status only after the password matches.
        authProvider.setPreAuthenticationChecks(user -> { });
        authProvider.setPostAuthenticationChecks(user -> {
            if (!user.isEnabled()) {
                throw new DisabledException("Account not verified");
            }
            if (!user.isAccountNonLocked()) {
                throw new LockedException("Account locked");
            }
            if (!user.isAccountNonExpired()) {
                throw new AccountExpiredException("Account expired");
            }
            if (!user.isCredentialsNonExpired()) {
                throw new CredentialsExpiredException("Credentials expired");
            }
        });
        return authProvider;
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}