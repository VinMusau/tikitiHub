package com.example.tikitihub.controller.auth;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.tikitihub.model.User;
import com.example.tikitihub.model.UserRole;
import com.example.tikitihub.repository.UserRepository;
import com.example.tikitihub.service.EmailService;
import com.example.tikitihub.service.JwtService;
import com.example.tikitihub.exception.TooManyRequestsException;
import com.example.tikitihub.exception.UnauthorizedException;
import com.example.tikitihub.security.AuthCookies;
import com.example.tikitihub.security.RateLimiter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuthenticationManager authenticationManager;
    private final EmailService emailService;
    private final RateLimiter rateLimiter;
    private final AuthCookies authCookies;
    private final CsrfTokenRepository csrfTokenRepository;
    private final int loginPerAccount;
    private final Duration loginPerAccountWindow;

    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    /** Same reply whether or not the email was already registered, so registration can't probe accounts. */
    private static final Map<String, String> REGISTRATION_ACCEPTED = Map.of(
            "message", "Registration received. Check your email for a verification link.");

    /** BCrypt only uses the first 72 bytes of a password, and Spring Security refuses longer ones outright. */
    static final int MAX_PASSWORD_BYTES = 72;

    /**
     * The rules the signup page lists, checked one at a time so a refusal can say which one was missed. A "symbol"
     * is anything that isn't an ASCII letter or digit (a space, "-", "_", "#", "£", ...), so generated passwords work.
     * Returns null when the password is acceptable.
     */
    static String passwordProblem(String password) {
        if (password == null || password.length() < 8) return "Password must be at least 8 characters long.";
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            return "Password must be at most " + MAX_PASSWORD_BYTES + " characters long.";
        }
        if (password.chars().noneMatch(c -> c >= 'A' && c <= 'Z')) return "Password must contain an uppercase letter (A-Z).";
        if (password.chars().noneMatch(c -> c >= 'a' && c <= 'z')) return "Password must contain a lowercase letter (a-z).";
        if (password.chars().noneMatch(c -> c >= '0' && c <= '9')) return "Password must contain a digit (0-9).";
        if (password.chars().allMatch(c -> (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'))) {
            return "Password must contain a symbol or space, such as - _ # @ or !.";
        }
        return null;
    }

    public AuthController(UserRepository userRepository, 
                          PasswordEncoder passwordEncoder, 
                          JwtService jwtService, 
                          AuthenticationManager authenticationManager,
                          EmailService emailService,
                          RateLimiter rateLimiter,
                          AuthCookies authCookies,
                          CsrfTokenRepository csrfTokenRepository,
                          @Value("${app.rate-limit.login.per-account:10}") int loginPerAccount,
                          @Value("${app.rate-limit.login.per-account-window:PT15M}") Duration loginPerAccountWindow) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.authenticationManager = authenticationManager;
        this.emailService = emailService;
        this.rateLimiter = rateLimiter;
        this.authCookies = authCookies;
        this.csrfTokenRepository = csrfTokenRepository;
        this.loginPerAccount = loginPerAccount;
        this.loginPerAccountWindow = loginPerAccountWindow;
    }

    @PostMapping("/register")
    public ResponseEntity<?> register(@RequestBody Map<String, String> request) {
        String email = request.get("email") == null ? "" : request.get("email").trim();
        String password = request.get("password");
        String fullName = request.get("fullName") == null ? "" : request.get("fullName").trim();

        // Validate everything before looking the email up, so bad input gets the same answer either way.
        if (email.isEmpty() || email.length() > 254 || !EMAIL_PATTERN.matcher(email).matches()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Please enter a valid email address."));
        }
        if (fullName.isEmpty() || fullName.length() > 100) {
            return ResponseEntity.badRequest().body(Map.of("error", "Please enter your full name (up to 100 characters)."));
        }
        String passwordProblem = passwordProblem(password);
        if (passwordProblem != null) {
            return ResponseEntity.badRequest().body(Map.of("error", passwordProblem));
        }

        // Hash up front on every path so a known email doesn't answer measurably faster than a new one.
        String passwordHash = passwordEncoder.encode(password);

        if (userRepository.findByEmail(email).isPresent()) {
            log.info("Registration attempted for an already-registered email; not revealed to the caller");
            return new ResponseEntity<>(REGISTRATION_ACCEPTED, HttpStatus.CREATED);
        }

        User user = new User();
        user.setEmail(email);
        user.setFullName(fullName);
        user.setPassword(passwordHash);
        user.setEnabled(false);

        String generatedToken = UUID.randomUUID().toString();
        user.setVerificationToken(generatedToken);

        // Self-registration always creates a customer. Any "role" in the request is ignored;
        // AGENT/ADMIN are granted out-of-band, never chosen by the caller.
        user.setRole(UserRole.ROLE_CUSTOMER);

        User saved = userRepository.save(user);

        try {
            emailService.sendVerificationEmail(email, generatedToken, fullName);
        } catch (Exception e) {
            // Never log the token: anyone with log access could use it to verify the account.
            log.warn("Failed to send verification email for user {}: {}", saved.getId(), e.getMessage());
        }

        return new ResponseEntity<>(REGISTRATION_ACCEPTED, HttpStatus.CREATED);
    }

    /**
     * Wrong password and unknown email produce the same 401 (via GlobalExceptionHandler). Only a caller who
     * knows the right password learns that the account still needs verifying.
     */
    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest request,
                                   HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        String email = request.getEmail() == null ? "" : request.getEmail().trim();

        long retryAfter = rateLimiter.tryAcquire(
                "login-account:" + email.toLowerCase(Locale.ROOT), loginPerAccount, loginPerAccountWindow);
        if (retryAfter > 0) {
            throw new TooManyRequestsException("Too many sign-in attempts for this account. Please wait and try again.", retryAfter);
        }

        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(email, request.getPassword())
            );
        } catch (DisabledException e) {
            // Only reachable after the password matched (see SecurityConfig post-authentication checks).
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "Account unverified! Please complete email confirmation."));
        }
        UserDetails userDetails = (UserDetails) authentication.getPrincipal();
        User user = userRepository.findByEmail(userDetails.getUsername())
            .orElseThrow(() -> new UnauthorizedException("Invalid email or password"));

        // The token goes only into the HttpOnly cookie; the body carries the profile, never the token.
        String token = jwtService.generateToken(userDetails);
        // A new session gets a new CSRF token, so one fixed before sign-in can't be used after it.
        // Both cookies go on the servlet response: a Set-Cookie on the ResponseEntity would replace this one.
        csrfTokenRepository.saveToken(null, httpRequest, httpResponse);
        httpResponse.addHeader(HttpHeaders.SET_COOKIE, authCookies.session(token).toString());
        return ResponseEntity.ok(Map.of("user", profileOf(user)));
    }

    /** Who the session cookie belongs to. The frontend calls this on load to know if it is signed in. */
    @GetMapping("/me")
    public ResponseEntity<?> me(@AuthenticationPrincipal UserDetails userDetails) {
        User user = userRepository.findByEmail(userDetails.getUsername())
            .orElseThrow(() -> new UnauthorizedException("Not signed in"));
        return ResponseEntity.ok(Map.of("user", profileOf(user)));
    }

    /**
     * Clears the session cookie. JWTs are stateless, so a copy of the token taken before logout stays
     * valid until it expires; the cookie being HttpOnly is what keeps such copies from existing.
     */
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        csrfTokenRepository.saveToken(null, request, response);
        response.addHeader(HttpHeaders.SET_COOKIE, authCookies.cleared().toString());
        return ResponseEntity.noContent().build();
    }

    /**
     * Hands the frontend a CSRF token to send as X-XSRF-TOKEN. Reading it here also sets the matching
     * HttpOnly XSRF-TOKEN cookie that the server compares it with.
     */
    @GetMapping("/csrf")
    public ResponseEntity<?> csrf(CsrfToken csrfToken) {
        return ResponseEntity.ok(Map.of("headerName", csrfToken.getHeaderName(), "token", csrfToken.getToken()));
    }

    /** What the frontend may know about the signed-in user. Never the entity: it holds the password hash. */
    private static Map<String, String> profileOf(User user) {
        String fullName = user.getFullName() == null ? "" : user.getFullName();
        return Map.of("email", user.getEmail(), "fullName", fullName, "role", user.getRole().name());
    }

    /**
     * Tokens are single-use (cleared on activation), so an unknown token can't be told apart from a used one.
     * Either way it is an error: the caller is told to sign in or request a new link, never that it worked.
     */
    @GetMapping("/verify")
    @Transactional
    public ResponseEntity<?> verifyEmail(@RequestParam("token") String token) {
        Optional<User> userOptional = token == null || token.isBlank()
                ? Optional.empty()
                : userRepository.findByVerificationToken(token.trim());

        if (userOptional.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "This verification link is invalid or has already been used. If your account is already active, just sign in."));
        }

        User user = userOptional.get();
        user.setEnabled(true);
        user.setVerificationToken(null);

        userRepository.saveAndFlush(user);

        return ResponseEntity.ok(Map.of("message", "Account successfully activated!"));
    }
}
