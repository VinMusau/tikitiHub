package com.example.tikitihub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.time.Duration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import com.example.tikitihub.config.AppConfig;
import com.example.tikitihub.config.MpesaProperties;
import com.example.tikitihub.exception.MpesaUnavailableException;

/**
 * When Daraja fails, MpesaService says so with a typed exception (#26), and records whether the push could still
 * have reached the customer's phone: only a timeout after the push was sent leaves that open.
 */
class MpesaServiceFailureTest {

    private static final String BASE = "https://daraja.test";
    private static final String TOKEN = BASE + "/oauth/v1/generate?grant_type=client_credentials";
    private static final String PUSH = BASE + "/mpesa/stkpush/v1/processrequest";

    private RestTemplate restTemplate;
    private MockRestServiceServer daraja;
    private MpesaService mpesa;

    @BeforeEach
    void setUp() {
        restTemplate = new RestTemplate();
        daraja = MockRestServiceServer.bindTo(restTemplate).build();
        mpesa = new MpesaService(props(BASE), restTemplate);
    }

    @Test
    void aRefusedAccessTokenMeansNoPushWasSent() {
        daraja.expect(requestTo(TOKEN)).andRespond(withBadRequest());

        MpesaUnavailableException e = push();

        assertThat(e.pushMayHaveBeenSent()).isFalse();
        daraja.verify();
    }

    @Test
    void anErrorResponseToThePushMeansItWasNotSent() {
        daraja.expect(requestTo(TOKEN)).andRespond(token());
        daraja.expect(requestTo(PUSH)).andRespond(withServerError());

        assertThat(push().pushMayHaveBeenSent()).isFalse();
    }

    @Test
    void aPushDarajaDeclinesWasNotSent() {
        daraja.expect(requestTo(TOKEN)).andRespond(token());
        daraja.expect(requestTo(PUSH)).andRespond(withSuccess(
                "{\"ResponseCode\":\"1\",\"ResponseDescription\":\"Rejected\"}", MediaType.APPLICATION_JSON));

        assertThat(push().pushMayHaveBeenSent()).isFalse();
    }

    @Test
    void aTimeoutWaitingForThePushReplyMayStillReachThePhone() {
        daraja.expect(requestTo(TOKEN)).andRespond(token());
        daraja.expect(requestTo(PUSH)).andRespond(withException(new SocketTimeoutException("Read timed out")));

        assertThat(push().pushMayHaveBeenSent()).isTrue();
    }

    @Test
    void aFailedStatusQueryIsTheSameTypedFailure() {
        daraja.expect(requestTo(TOKEN)).andRespond(withServerError());

        MpesaUnavailableException e = catchThrowableOfType(MpesaUnavailableException.class,
                () -> mpesa.queryStkStatus("ws_CO_1"));

        assertThat(e).isNotNull();
    }

    @Test
    void aDarajaThatNeverAnswersTimesOutInsteadOfHangingCheckout() throws Exception {
        try (ServerSocket silent = new ServerSocket(0)) { // accepts connections, never replies
            RestTemplate withTimeouts = new AppConfig().restTemplate(Duration.ofSeconds(1), Duration.ofMillis(500));
            MpesaService slow = new MpesaService(props("http://localhost:" + silent.getLocalPort()), withTimeouts);

            MpesaUnavailableException e = assertTimeoutPreemptively(Duration.ofSeconds(5),
                    () -> catchThrowableOfType(MpesaUnavailableException.class,
                            () -> slow.initiateStkPush("254700000000", "100", "ref")));

            assertThat(e).isNotNull();
            assertThat(e.pushMayHaveBeenSent()).as("it was the token request that timed out").isFalse();
        }
    }

    // ---------------------------------------------------------------- helpers

    private MpesaUnavailableException push() {
        MpesaUnavailableException e = catchThrowableOfType(MpesaUnavailableException.class,
                () -> mpesa.initiateStkPush("254700000000", "100", "ref"));
        assertThat(e).as("a typed failure, not a bare RuntimeException").isNotNull();
        return e;
    }

    private static org.springframework.test.web.client.ResponseCreator token() {
        return withSuccess("{\"access_token\":\"test-token\"}", MediaType.APPLICATION_JSON);
    }

    private static MpesaProperties props(String baseUrl) {
        MpesaProperties p = new MpesaProperties();
        p.setBaseUrl(baseUrl);
        p.setConsumerKey("key");
        p.setConsumerSecret("secret");
        p.setShortCode("174379");
        p.setPassKey("pass");
        p.setCallbackUrl("https://example.test/api/payments/mpesa-callback");
        p.setCallbackSecret("callback-secret");
        return p;
    }
}
