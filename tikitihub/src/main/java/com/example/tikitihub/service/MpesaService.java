package com.example.tikitihub.service;

import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import com.example.tikitihub.config.MpesaProperties;
import com.example.tikitihub.exception.MpesaUnavailableException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Service
public class MpesaService {

    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final MpesaProperties props;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public MpesaService(MpesaProperties props, RestTemplate restTemplate) {
        this.props = props;
        this.restTemplate = restTemplate;
    }

    /**
     * Result of asking Daraja for the authoritative status of an STK push.
     * {@code success} is true only when Safaricom reports the payment as completed (ResultCode 0).
     */
    public record StkQueryResult(boolean success, String resultCode, String resultDesc) {}

    /**
     * Fetches an OAuth token from Daraja. Nothing has been sent to the customer at this point, so any failure is
     * reported with {@code pushMayHaveBeenSent = false}.
     */
    public String getAccessToken() {
        String url = props.getBaseUrl() + "/oauth/v1/generate?grant_type=client_credentials";
        String auth = props.getConsumerKey() + ":" + props.getConsumerSecret();
        String encodedAuth = Base64.getEncoder().encodeToString(auth.getBytes(StandardCharsets.UTF_8));

        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Basic " + encodedAuth);
        HttpEntity<String> entity = new HttpEntity<>(headers);

        String token;
        try {
            ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
            token = objectMapper.readTree(response.getBody()).path("access_token").asText();
        } catch (Exception e) {
            throw new MpesaUnavailableException("Failed to fetch Daraja access token", false, e);
        }
        if (token.isBlank()) {
            throw new MpesaUnavailableException("Daraja returned no access token", false, null);
        }
        return token;
    }

    /**
     * Sends the STK push (the PIN prompt on the customer's phone).
     *
     * @throws MpesaUnavailableException if Daraja can't be reached or doesn't accept the push. Its
     *         {@code pushMayHaveBeenSent} is true only when the push request went out and no reply came back.
     */
    public Map<String, String> initiateStkPush(String phone, String amount, String accountReference) {
        String timestamp = LocalDateTime.now().format(TIMESTAMP_FORMAT);

        Map<String, Object> body = new HashMap<>();
        body.put("BusinessShortCode", props.getShortCode());
        body.put("Password", stkPassword(timestamp));
        body.put("Timestamp", timestamp);
        body.put("TransactionType", "CustomerPayBillOnline");
        body.put("Amount", amount);
        body.put("PartyA", phone);
        body.put("PartyB", props.getShortCode());
        body.put("PhoneNumber", phone);
        body.put("CallBackURL", callbackUrlWithSecret());
        body.put("AccountReference", accountReference);
        body.put("TransactionDesc", "TikitiHub Purchase");

        String token = getAccessToken();
        JsonNode root;
        try {
            root = postToDaraja("/mpesa/stkpush/v1/processrequest", body, token);
        } catch (ResourceAccessException e) {
            // A timeout means the request may have reached Safaricom and the prompt may still arrive. Connection
            // refused, unknown host and the like mean it never left.
            boolean timedOut = e.getCause() instanceof SocketTimeoutException;
            throw new MpesaUnavailableException("STK push request failed", timedOut, e);
        } catch (RestClientResponseException e) {
            throw new MpesaUnavailableException("Daraja refused the STK push with HTTP " + e.getStatusCode().value(), false, e);
        } catch (Exception e) {
            // A 2xx we couldn't read: Safaricom may have accepted it.
            throw new MpesaUnavailableException("Unreadable reply to the STK push", true, e);
        }

        String responseCode = root.path("ResponseCode").asText();
        if (!"0".equals(responseCode)) {
            throw new MpesaUnavailableException("Daraja declined the STK push with ResponseCode " + responseCode, false, null);
        }
        return Map.of(
            "CheckoutRequestID", root.path("CheckoutRequestID").asText(),
            "ResponseCode", responseCode,
            "CustomerMessage", root.path("CustomerMessage").asText()
        );
    }

    /**
     * Asks Daraja directly whether an STK push was paid. Used to confirm a callback before
     * fulfilling it, so a forged "success" callback can't mint tickets.
     *
     * @throws MpesaUnavailableException if Daraja can't be reached or can't answer yet (e.g. still processing);
     *         callers should treat this as transient and retry later.
     */
    public StkQueryResult queryStkStatus(String checkoutRequestId) {
        String timestamp = LocalDateTime.now().format(TIMESTAMP_FORMAT);

        Map<String, Object> body = new HashMap<>();
        body.put("BusinessShortCode", props.getShortCode());
        body.put("Password", stkPassword(timestamp));
        body.put("Timestamp", timestamp);
        body.put("CheckoutRequestID", checkoutRequestId);

        String token = getAccessToken();
        JsonNode root;
        try {
            root = postToDaraja("/mpesa/stkpushquery/v1/query", body, token);
        } catch (Exception e) {
            throw new MpesaUnavailableException("STK push status query failed for " + checkoutRequestId, false, e);
        }

        if (!"0".equals(root.path("ResponseCode").asText())) {
            throw new MpesaUnavailableException("STK push status query was not accepted for " + checkoutRequestId
                    + ": " + root.path("ResponseDescription").asText(), false, null);
        }

        String resultCode = root.path("ResultCode").asText();
        return new StkQueryResult("0".equals(resultCode), resultCode, root.path("ResultDesc").asText());
    }

    /** The callback URL sent to Safaricom, with the shared secret as the final path segment. */
    String callbackUrlWithSecret() {
        String base = props.getCallbackUrl();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/" + props.getCallbackSecret();
    }

    private String stkPassword(String timestamp) {
        // Base64(Shortcode + Passkey + Timestamp)
        String toHash = props.getShortCode() + props.getPassKey() + timestamp;
        return Base64.getEncoder().encodeToString(toHash.getBytes(StandardCharsets.UTF_8));
    }

    private JsonNode postToDaraja(String path, Map<String, Object> body, String accessToken) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Authorization", "Bearer " + accessToken);

        ResponseEntity<String> response = restTemplate.postForEntity(
                props.getBaseUrl() + path, new HttpEntity<>(body, headers), String.class);
        return objectMapper.readTree(response.getBody());
    }
}
