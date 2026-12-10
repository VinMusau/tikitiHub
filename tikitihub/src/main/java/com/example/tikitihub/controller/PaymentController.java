package com.example.tikitihub.controller;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.tikitihub.model.Booking;
import com.example.tikitihub.model.Ticket;
import com.example.tikitihub.model.Transaction;
import com.example.tikitihub.model.User;
import com.example.tikitihub.model.TicketTier;

import com.example.tikitihub.repository.BookingRepository;
import com.example.tikitihub.repository.TicketTierRepository;
import com.example.tikitihub.repository.TransactionRepository;
import com.example.tikitihub.repository.UserRepository;

import com.example.tikitihub.config.MpesaProperties;
import com.example.tikitihub.service.MpesaService;
import com.example.tikitihub.service.EmailService;
import com.example.tikitihub.service.PricingService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.example.tikitihub.dto.PaymentStatusResponse;
import com.example.tikitihub.dto.StkPushRequest;
import com.example.tikitihub.model.TicketStatus;
import com.example.tikitihub.exception.ResourceNotFoundException;
import com.example.tikitihub.exception.UnauthorizedException;
import com.example.tikitihub.exception.BusinessRuleException;
import com.example.tikitihub.exception.MpesaUnavailableException;
import com.example.tikitihub.security.PurchaseRateLimits;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    private static final Logger log = LoggerFactory.getLogger(PaymentController.class);

    /** Statuses after which a transaction is never processed again (Safaricom retries callbacks). */
    private static final Set<String> FINAL_STATUSES = Set.of("COMPLETED", "FAILED", "OVERSOLD", "AMOUNT_MISMATCH");

    private final MpesaService mpesaService;
    private final TransactionRepository transactionRepository;
    private final BookingRepository bookingRepository;
    private final UserRepository userRepository;
    private final TicketTierRepository ticketTierRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EmailService emailService;
    private final MpesaProperties mpesaProperties;
    private final PricingService pricingService;
    private final PurchaseRateLimits rateLimits;

    public PaymentController(
            MpesaService mpesaService,
            TransactionRepository transactionRepository,
            BookingRepository bookingRepository,
            UserRepository userRepository,
            TicketTierRepository ticketTierRepository,
            EmailService emailService,
            MpesaProperties mpesaProperties,
            PricingService pricingService,
            PurchaseRateLimits rateLimits) {
        this.mpesaService = mpesaService;
        this.transactionRepository = transactionRepository;
        this.bookingRepository = bookingRepository;
        this.userRepository = userRepository;
        this.ticketTierRepository = ticketTierRepository;
        this.emailService = emailService;
        this.mpesaProperties = mpesaProperties;
        this.pricingService = pricingService;
        this.rateLimits = rateLimits;
    }

    /** What an STK push for this tier and quantity would charge. The checkout page shows this, never its own sums. */
    @GetMapping("/quote")
    public ResponseEntity<PricingService.Quote> quote(@RequestParam Long tierId, @RequestParam int quantity) {
        if (quantity < 1 || quantity > StkPushRequest.MAX_QUANTITY) {
            throw new BusinessRuleException("quantity must be between 1 and " + StkPushRequest.MAX_QUANTITY);
        }
        TicketTier tier = ticketTierRepository.findById(tierId)
                .orElseThrow(() -> new ResourceNotFoundException("Ticket tier " + tierId + " not found"));
        return ResponseEntity.ok(pricingService.quote(tier, quantity));
    }

    @PostMapping("/stk-push")
    public ResponseEntity<?> checkout(@Valid @RequestBody StkPushRequest request) {
        String phone = normalizePhone(request.getPhone());
        Long tierId = request.getTierId();
        int quantity = request.getQuantity();

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        String currentUserEmail = authentication.getName();
        User buyer = userRepository.findByEmail(currentUserEmail)
                .orElseThrow(() -> new UnauthorizedException("Buyer account profile not found"));

        TicketTier tier = ticketTierRepository.findById(tierId)
                .orElseThrow(() -> new ResourceNotFoundException("Ticket tier " + tierId + " not found"));

        Ticket eventTicket = tier.getTicket();
        if (eventTicket == null) {
            throw new BusinessRuleException("Tier " + tierId + " is not linked to an event");
        }

        // Only ask for money for tickets that can be issued. The callback's conditional decrement is still the
        // final guard (two buyers can race for the last tickets), but this stops the obvious cases before the
        // customer is charged: past, cancelled or sold-out events, and more tickets than the tier has left.
        if (eventTicket.getStatus() != TicketStatus.UPCOMING) {
            throw new BusinessRuleException("This event is no longer on sale");
        }
        int remaining = tier.getRemainingQuantity() == null ? 0 : tier.getRemainingQuantity();
        if (remaining < quantity) {
            throw new BusinessRuleException(remaining == 0
                    ? "This ticket tier is sold out"
                    : "Only " + remaining + " ticket" + (remaining == 1 ? "" : "s") + " left in this tier");
        }

        // The server prices the order; the client never sends an amount.
        BigDecimal total = pricingService.quote(tier, quantity).total();
        if (total.signum() < 1) {
            throw new BusinessRuleException("Computed amount is too low to process");
        }

        // Counted only for pushes that would actually reach Safaricom: requests refused above don't use the limit.
        rateLimits.acquireStkPush(currentUserEmail, phone);

        String amount = total.toPlainString();
        Map<String, String> mpesaResponse;
        try {
            mpesaResponse = mpesaService.initiateStkPush(phone, amount, "TierRef-" + tierId);
        } catch (MpesaUnavailableException e) {
            // Nothing reached the customer's phone, so this attempt shouldn't count against them. A push that
            // may have gone out still counts: it could have produced a PIN prompt.
            if (!e.pushMayHaveBeenSent()) {
                rateLimits.releaseStkPush(currentUserEmail, phone);
            }
            throw e;
        }

        if (mpesaResponse != null && "0".equals(mpesaResponse.get("ResponseCode"))) {
            Transaction pendingTransaction = new Transaction();
            pendingTransaction.setCheckoutRequestID(mpesaResponse.get("CheckoutRequestID"));
            pendingTransaction.setCustomer(buyer);
            pendingTransaction.setTicketListing(eventTicket);
            pendingTransaction.setTierListing(tier);
            pendingTransaction.setQuantity(quantity);
            pendingTransaction.setTotalAmount(total);
            pendingTransaction.setPhoneNumber(phone);
            pendingTransaction.setStatus("PENDING");
            pendingTransaction.setCreatedAt(java.time.LocalDateTime.now());

            transactionRepository.save(pendingTransaction);
            log.info("Transaction registered as PENDING: {}", mpesaResponse.get("CheckoutRequestID"));
        }

        return ResponseEntity.ok(mpesaResponse);
    }

    /**
     * How the caller's STK push ended. Another customer's payment (or an unknown id) is a 404, so ids can't be
     * probed. The checkout page polls this instead of guessing from the booking list.
     */
    @GetMapping("/{checkoutRequestId}/status")
    public ResponseEntity<PaymentStatusResponse> paymentStatus(@PathVariable String checkoutRequestId) {
        String caller = SecurityContextHolder.getContext().getAuthentication().getName();
        Transaction tx = transactionRepository.findByCheckoutRequestIDAndCustomer_Email(checkoutRequestId, caller)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found"));
        return ResponseEntity.ok(PaymentStatusResponse.from(tx));
    }

    private String normalizePhone(String phone) {
        String digits = phone.replaceAll("[^0-9]", "");  // strip +, spaces
        if (digits.startsWith("0")) {
            return "254" + digits.substring(1);
        }
        if (digits.startsWith("254")) {
            return digits;
        }
        return digits;
    }

    /**
     * Safaricom's STK push result callback. This endpoint is public, so nothing in the request is
     * trusted on its own:
     *  1. the URL must carry the shared callback secret,
     *  2. a "success" is confirmed with Daraja's STK query before anything is fulfilled,
     *  3. the amount paid must match what we asked for.
     */
    @PostMapping("/mpesa-callback/{callbackToken}")
    @Transactional
    public ResponseEntity<?> handleMpesaCallback(@PathVariable String callbackToken,
                                                 @RequestBody String callbackPayload) {
        if (!isValidCallbackToken(callbackToken)) {
            log.warn("Rejected M-Pesa callback with an invalid callback token");
            return ResponseEntity.notFound().build();
        }

        String checkoutId = null;

        try {
            JsonNode jsonNode = objectMapper.readTree(callbackPayload);
            JsonNode stkCallback = jsonNode.path("Body").path("stkCallback");

            final String cid = stkCallback.path("CheckoutRequestID").asText();
            checkoutId = cid;
            int resultCode = stkCallback.path("ResultCode").asInt();

            Transaction transaction = transactionRepository.findByCheckoutRequestID(cid).orElse(null);
            if (transaction == null) {
                // The secret already proved this came via our callback URL, so an unknown id is a bug or a
                // race with saving the PENDING row — not something a retry can fix. Acknowledge it so
                // Safaricom stops retrying, and log loudly so a real payment can be reconciled by hand.
                log.error("M-Pesa callback for unknown CheckoutRequestID={} (ResultCode={}) — reconcile manually if this was a real payment",
                        cid, resultCode);
                return ResponseEntity.ok(Map.of("ResultCode", 0, "ResultDesc", "Accepted"));
            }

            // Safaricom retries callbacks. If we've already finalized this transaction, do nothing.
            if (FINAL_STATUSES.contains(transaction.getStatus())) {
                log.warn("Duplicate callback ignored for {} (already {})", checkoutId, transaction.getStatus());
                return ResponseEntity.ok(Map.of("ResultCode", 0, "ResultDesc", "Already processed"));
            }

            // ---------- Failed payment ----------
            if (resultCode != 0) {
                transaction.setStatus("FAILED");
                transactionRepository.save(transaction);
                log.info("Payment failed/aborted for {}", checkoutId);
                return ResponseEntity.ok(Map.of("ResultCode", 0, "ResultDesc", "Accept Success"));
            }

            // ---------- Successful payment (claimed) ----------
            // Confirm with Daraja before trusting the callback. If Daraja can't answer yet this
            // throws, we return 500 and the transaction stays PENDING for the retry.
            MpesaService.StkQueryResult confirmed = mpesaService.queryStkStatus(cid);
            if (!confirmed.success()) {
                transaction.setStatus("FAILED");
                transactionRepository.save(transaction);
                log.warn("Callback for {} claimed success but Daraja reports ResultCode {} ({}) — not fulfilled",
                        checkoutId, confirmed.resultCode(), confirmed.resultDesc());
                return ResponseEntity.ok(Map.of("ResultCode", 0, "ResultDesc", "Accept Success"));
            }

            String mpesaReceipt = "";
            BigDecimal amountPaid = null;
            for (JsonNode item : stkCallback.path("CallbackMetadata").path("Item")) {
                String name = item.path("Name").asText();
                if ("MpesaReceiptNumber".equals(name)) {
                    mpesaReceipt = item.path("Value").asText();
                } else if ("Amount".equals(name) && item.path("Value").isNumber()) {
                    amountPaid = item.path("Value").decimalValue();
                }
            }

            if (amountPaid == null || transaction.getTotalAmount() == null
                    || amountPaid.compareTo(transaction.getTotalAmount()) != 0) {
                transaction.setStatus("AMOUNT_MISMATCH");
                transaction.setMpesaReceiptNumber(mpesaReceipt);
                transactionRepository.save(transaction);
                log.error("CRITICAL: Amount mismatch for {} — expected {} but callback reported {} (receipt {}) — manual review required",
                        checkoutId, transaction.getTotalAmount(), amountPaid, mpesaReceipt);
                return ResponseEntity.ok(Map.of("ResultCode", 0, "ResultDesc", "Accept Success"));
            }

            Ticket eventListing = transaction.getTicketListing();
            TicketTier tierListing = transaction.getTierListing();
            int qty = transaction.getQuantity();

            // Tiers are the only stock. Every STK push is for a tier, so a missing one means a bad row.
            if (tierListing == null || ticketTierRepository.decrementIfAvailable(tierListing.getId(), qty) == 0) {
                transaction.setStatus("OVERSOLD");
                transaction.setMpesaReceiptNumber(mpesaReceipt);
                transactionRepository.save(transaction);
                log.error("CRITICAL: Can't fulfil transaction {} (tier {}) — customer {} paid receipt {} — manual refund required",
                        checkoutId, tierListing == null ? "missing" : tierListing.getId(),
                        transaction.getCustomer().getEmail(), mpesaReceipt);
                return ResponseEntity.ok(Map.of("ResultCode", 0, "ResultDesc", "Accept Success"));
            }

            transaction.setStatus("COMPLETED");
            transaction.setMpesaReceiptNumber(mpesaReceipt);
            transactionRepository.save(transaction);

            Booking booking = new Booking();
            booking.setBuyer(transaction.getCustomer());
            booking.setEventTicket(eventListing);
            booking.setTicketTier(tierListing);   
            booking.setQuantity(qty);
            bookingRepository.save(booking);

            scheduleTicketEmail(booking, eventListing, tierListing, transaction.getCustomer());

            log.info("TikitiHub success: receipt {} for booking {}", mpesaReceipt, booking.getId());

        } catch (Exception e) {
            // Full trace so the failure is visible in the console
            log.error("M-Pesa callback processing failed for CheckoutRequestID={}", checkoutId, e);

            // Return 500 so Safaricom retries. @Transactional rolls back — the transaction
            // stays PENDING and will be processed on the retry.
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("ResultCode", 1, "ResultDesc", "Processing failed — please retry"));
        }

        return ResponseEntity.ok(Map.of("ResultCode", 0, "ResultDesc", "Accept Success"));
    }
    private boolean isValidCallbackToken(String presented) {
        String expected = mpesaProperties.getCallbackSecret();
        if (expected == null || expected.isBlank() || presented == null) {
            return false; // fail closed if the secret isn't configured
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }

    private void scheduleTicketEmail(Booking booking, Ticket ticket, TicketTier tier, User buyer) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            // No transaction — send immediately (shouldn't happen in this path)
            emailService.sendTicketConfirmation(booking, ticket, tier, buyer);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                emailService.sendTicketConfirmation(booking, ticket, tier, buyer);
            }
        });
    }
}