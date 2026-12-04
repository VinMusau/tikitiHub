package com.example.tikitihub.controller.auth;

import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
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
import com.example.tikitihub.security.RateLimiter;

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
    private final int loginPerAccount;
    private final Duration loginPerAccountWindow;

    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    /** Same reply whether or not the email was already registered, so registration can't probe accounts. */
    private static final Map<String, String> REGISTRATION_ACCEPTED = Map.of(
            "message", "Registration received. Check your email for a verification link.");

    private static final Pattern PASSWORD_PATTERN = Pattern.compile("^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d)(?=.*[@$!%*?&])[A-Za-z\\d@$!%*?&]{8,}$");

    public AuthController(UserRepository userRepository, 
                          PasswordEncoder passwordEncoder, 
                          JwtService jwtService, 
                          AuthenticationManager authenticationManager,
                          EmailService emailService,
                          RateLimiter rateLimiter,
                          @Value("${app.rate-limit.login.per-account:10}") int loginPerAccount,
                          @Value("${app.rate-limit.login.per-account-window:PT15M}") Duration loginPerAccountWindow) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.authenticationManager = authenticationManager;
        this.emailService = emailService;
        this.rateLimiter = rateLimiter;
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
        if (password == null || !PASSWORD_PATTERN.matcher(password).matches()) {
            return ResponseEntity.badRequest().body(Map.of(
                "error", "Password must be at least 8 characters long, contain at least one uppercase letter, one lowercase letter, one digit, and one special character."
            ));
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
    public ResponseEntity<?> login(@RequestBody LoginRequest request) {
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

        String token = jwtService.generateToken(userDetails);

        Map<String, Object> responseBody = new HashMap<>();
        responseBody.put("token", token);

        Map<String, Object> userProfile = new HashMap<>();
        userProfile.put("email", user.getEmail());
        userProfile.put("role", user.getRole().name());
        responseBody.put("user", userProfile);

        return ResponseEntity.ok(responseBody);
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
