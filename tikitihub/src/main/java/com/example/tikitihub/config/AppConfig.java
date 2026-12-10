package com.example.tikitihub.config;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

@Configuration
public class AppConfig {

    /**
     * Used for Daraja. Without timeouts a hung Safaricom endpoint would hold checkout requests (and their threads)
     * open indefinitely; with them, the customer gets a clear "M-Pesa unavailable" answer instead.
     */
    @Bean
    public RestTemplate restTemplate(@Value("${mpesa.connect-timeout:PT5S}") Duration connectTimeout,
                                     @Value("${mpesa.read-timeout:PT30S}") Duration readTimeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        return new RestTemplate(factory);
    }
}
