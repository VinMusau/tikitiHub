package com.example.tikitihub.service;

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
import org.springframework.web.client.RestTemplate;

import com.example.tikitihub.config.MpesaProperties;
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

    // Generate dynamic Auth token from safaricom
    public String getAccessToken() {
        String url = props.getBaseUrl() + "/oauth/v1/generate?grant_type=client_credentials";
        String auth = props.getConsumerKey() + ":" + props.getConsumerSecret();
        String encodedAuth = Base64.getEncoder().encodeToString(auth.getBytes(StandardCharsets.UTF_8));

        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Basic " + encodedAuth);
        HttpEntity<String> entity = new HttpEntity<>(headers);

        try {
            ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
            JsonNode root = objectMapper.readTree(response.getBody());
            return root.path("access_token").asText();
        } catch (Exception e) {
            throw new RuntimeException("Failed to fetch Daraja Access Token", e);
        }
    }

    // Trigger stk push pop up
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

        try {
            JsonNode root = postToDaraja("/mpesa/stkpush/v1/processrequest", body);
            return Map.of(
                "CheckoutRequestID", root.path("CheckoutRequestID").asText(),
                "ResponseCode", root.path("ResponseCode").asText(),
                "CustomerMessage", root.path("CustomerMessage").asText()
            );
        } catch (Exception e) {
            throw new RuntimeException("STK Push initialization execution failed", e);
        }
    }

    /**
     * Asks Daraja directly whether an STK push was paid. Used to confirm a callback before
     * fulfilling it, so a forged "success" callback can't mint tickets.
     *
     * @throws RuntimeException if Daraja can't be reached or can't answer yet (e.g. still processing);
     *         callers should treat this as transient and retry later.
     */
    public StkQueryResult queryStkStatus(String checkoutRequestId) {
        String timestamp = LocalDateTime.now().format(TIMESTAMP_FORMAT);

        Map<String, Object> body = new HashMap<>();
        body.put("BusinessShortCode", props.getShortCode());
        body.put("Password", stkPassword(timestamp));
        body.put("Timestamp", timestamp);
        body.put("CheckoutRequestID", checkoutRequestId);

        JsonNode root;
        try {
            root = postToDaraja("/mpesa/stkpushquery/v1/query", body);
        } catch (Exception e) {
            throw new RuntimeException("STK Push status query failed for " + checkoutRequestId, e);
        }

        if (!"0".equals(root.path("ResponseCode").asText())) {
            throw new RuntimeException("STK Push status query was not accepted for " + checkoutRequestId
                    + ": " + root.path("ResponseDescription").asText());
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

    private JsonNode postToDaraja(String path, Map<String, Object> body) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Authorization", "Bearer " + getAccessToken());

        ResponseEntity<String> response = restTemplate.postForEntity(
                props.getBaseUrl() + path, new HttpEntity<>(body, headers), String.class);
        return objectMapper.readTree(response.getBody());
    }
}
