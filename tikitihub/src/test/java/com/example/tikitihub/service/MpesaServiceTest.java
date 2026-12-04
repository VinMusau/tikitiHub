package com.example.tikitihub.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

import com.example.tikitihub.config.MpesaProperties;

class MpesaServiceTest {

    private MpesaService serviceWithCallbackUrl(String callbackUrl) {
        MpesaProperties props = new MpesaProperties();
        props.setCallbackUrl(callbackUrl);
        props.setCallbackSecret("s3cr3t");
        return new MpesaService(props, new RestTemplate());
    }

    @Test
    void appendsSecretAsLastPathSegment() {
        assertThat(serviceWithCallbackUrl("https://api.example.com/api/payments/mpesa-callback")
                .callbackUrlWithSecret())
                .isEqualTo("https://api.example.com/api/payments/mpesa-callback/s3cr3t");
    }

    @Test
    void toleratesTrailingSlashInConfiguredUrl() {
        assertThat(serviceWithCallbackUrl("https://api.example.com/api/payments/mpesa-callback/")
                .callbackUrlWithSecret())
                .isEqualTo("https://api.example.com/api/payments/mpesa-callback/s3cr3t");
    }
}
