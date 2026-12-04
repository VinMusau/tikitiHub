package com.example.tikitihub.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.example.tikitihub.controller.auth.AuthController;
import com.example.tikitihub.model.User;
import com.example.tikitihub.model.UserRole;
import com.example.tikitihub.repository.UserRepository;

/**
 * Self-registration must never let the caller choose their own role.
 * Privileged roles (AGENT, ADMIN) are granted out-of-band, not via /api/auth/register.
 */
@SpringBootTest
class RegistrationRoleTest {

    private static final String PASSWORD = "Str0ng!Pass";

    @Autowired private AuthController authController;
    @Autowired private UserRepository userRepository;

    @AfterEach
    void cleanup() {
        userRepository.deleteAll();
    }

    private User registerWithRole(String email, String role) {
        Map<String, String> body = new java.util.HashMap<>();
        body.put("email", email);
        body.put("password", PASSWORD);
        body.put("fullName", "Role Test");
        if (role != null) {
            body.put("role", role);
        }
        authController.register(body);
        return userRepository.findByEmail(email).orElseThrow();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "ROLE_ADMIN", "admin", "AGENT", "ROLE_AGENT"})
    void requestedPrivilegedRoleIsIgnored(String requestedRole) {
        User user = registerWithRole("escalate-" + requestedRole + "@example.com", requestedRole);

        assertThat(user.getRole()).isEqualTo(UserRole.ROLE_CUSTOMER);
    }

    @Test
    void registrationWithoutRoleCreatesCustomer() {
        User user = registerWithRole("plain@example.com", null);

        assertThat(user.getRole()).isEqualTo(UserRole.ROLE_CUSTOMER);
        assertThat(user.isEnabled()).isFalse();
    }
}
