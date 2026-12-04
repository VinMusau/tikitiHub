package com.example.tikitihub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

class EmailServiceTest {

    @Test
    void verificationEmailEscapesTheRegistrantsName() throws Exception {
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenReturn(new MimeMessage((Session) null));
        EmailService service = new EmailService(sender, new QrCodeService());
        ReflectionTestUtils.setField(service, "frontendUrl", "http://localhost:5173");

        // Called directly (no Spring proxy), so @Async doesn't apply and the send is synchronous.
        service.sendVerificationEmail("victim@example.com", "tok-123",
                "<a href=\"https://evil.example\">Claim prize</a>");

        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(sent.capture());
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        sent.getValue().writeTo(raw);
        String mime = raw.toString(StandardCharsets.UTF_8);

        assertThat(mime).doesNotContain("<a href=\"https://evil.example\">");
        assertThat(mime).doesNotContain("evil.example\">Claim");
        assertThat(mime).contains("&lt;a href");
    }
}
