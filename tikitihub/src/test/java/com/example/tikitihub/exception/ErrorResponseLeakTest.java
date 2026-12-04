package com.example.tikitihub.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Unexpected failures must not echo internal details (SQL, class names, stack info) to clients,
 * and framework 4xx errors must keep their status instead of collapsing into a 500.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ErrorResponseLeakTest {

    private static final String INTERNAL_DETAIL =
            "could not execute statement [Duplicate entry for key 'users.UK_email'] [insert into users (password) values (?)]";

    @Autowired private MockMvc mockMvc;
    @Autowired private GlobalExceptionHandler handler;

    @Test
    void unexpectedExceptionReturnsGenericMessageWithReference() {
        ResponseEntity<Map<String, Object>> res = handler.handleUnexpected(new IllegalStateException(INTERNAL_DETAIL));

        assertThat(res.getStatusCode().value()).isEqualTo(500);
        String body = String.valueOf(res.getBody());
        assertThat(body).doesNotContain("Duplicate entry");
        assertThat(body).doesNotContain("insert into");
        assertThat(body).doesNotContain("IllegalStateException");
        assertThat(res.getBody()).containsKey("reference");
    }

    @Test
    void malformedJsonIsA400NotA500AndDoesNotEchoParserDetails() throws Exception {
        MockHttpServletResponse res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"a@b.c\", \"password\": "))
                .andReturn().getResponse();

        assertThat(res.getStatus()).isEqualTo(400);
        assertThat(res.getContentAsString()).doesNotContain("JSON parse error");
        assertThat(res.getContentAsString()).doesNotContain("tools.jackson");
        assertThat(res.getContentAsString()).doesNotContain("com.fasterxml");
    }

    @Test
    @WithMockUser(username = "someone@example.com", authorities = "ROLE_CUSTOMER")
    void unknownRouteIsA404NotA500() throws Exception {
        assertThat(mockMvc.perform(get("/api/does-not-exist")).andReturn().getResponse().getStatus())
                .isEqualTo(404);
    }

    @Test
    @WithMockUser(username = "someone@example.com", authorities = "ROLE_CUSTOMER")
    void wrongMethodIsA405NotA500() throws Exception {
        assertThat(mockMvc.perform(get("/api/payments/stk-push")).andReturn().getResponse().getStatus())
                .isEqualTo(405);
    }
}
