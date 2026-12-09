package com.example.tikitihub.controller;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.tikitihub.dto.BookingResponse;
import com.example.tikitihub.model.Booking;
import com.example.tikitihub.model.Ticket;
import com.example.tikitihub.model.TicketTier;
import com.example.tikitihub.model.User;
import com.example.tikitihub.repository.BookingRepository;
import com.example.tikitihub.repository.TicketRepository;
import com.example.tikitihub.repository.UserRepository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import com.example.tikitihub.exception.ResourceNotFoundException;
import com.example.tikitihub.exception.UnauthorizedException;
import com.example.tikitihub.security.PurchaseRateLimits;
import com.example.tikitihub.service.EventAccessService;

@RestController
@RequestMapping("/api/bookings")
public class BookingController {

    private final BookingRepository bookingRepository;
    private final UserRepository userRepository;
    private final TicketRepository ticketRepository;
    private final EventAccessService eventAccess;
    private final PurchaseRateLimits rateLimits;

    /** Shown for bookings made before events had tiers. */
    private static final String GENERAL_TIER = "General";

    public BookingController(BookingRepository bookingRepository,
                             UserRepository userRepository,
                             TicketRepository ticketRepository,
                             EventAccessService eventAccess,
                             PurchaseRateLimits rateLimits) {
        this.bookingRepository = bookingRepository;
        this.userRepository = userRepository;
        this.ticketRepository = ticketRepository;
        this.eventAccess = eventAccess;
        this.rateLimits = rateLimits;
    }

    public static class GateScanRequest {

        @NotBlank(message = "qrRedemptionToken is required")
        private String qrRedemptionToken;

        @NotNull(message = "eventId is required")
        @Positive(message = "eventId must be a positive number")
        private Long eventId;

        public String getQrRedemptionToken() {
            return qrRedemptionToken;
        }

        public void setQrRedemptionToken(String qrRedemptionToken) {
            this.qrRedemptionToken = qrRedemptionToken;
        }

        /** Optional: set when this gate admits only one tier (e.g. the VIP entrance). */
        @Positive(message = "ticketTierId must be a positive number")
        private Long ticketTierId;

        public Long getEventId() {
            return eventId;
        }

        public void setEventId(Long eventId) {
            this.eventId = eventId;
        }

        public Long getTicketTierId() {
            return ticketTierId;
        }

        public void setTicketTierId(Long ticketTierId) {
            this.ticketTierId = ticketTierId;
        }
    }

    /**
     * Gate scan. The scanner must manage the event being scanned for (its organizer or an admin). Each scan
     * admits one person, up to the booking's quantity, through a single conditional UPDATE, so gates scanning
     * the same QR at the same moment can't let in more people than were paid for. A gate set to one tier turns
     * away other tiers' tickets without using them up. Failed scans are rate limited per scanner (see
     * PurchaseRateLimits).
     */
    @PostMapping("/redeem")
    @Transactional
    public ResponseEntity<?> redeemTicket(@Valid @RequestBody GateScanRequest request,
                                          @AuthenticationPrincipal UserDetails caller) {
        rateLimits.checkScanAllowed(caller.getUsername());
        Long eventId = request.getEventId();
        Ticket event = ticketRepository.findById(eventId)
                .orElseThrow(() -> new ResourceNotFoundException("Event " + eventId + " not found"));
        eventAccess.requireCanManage(event, caller);

        Booking booking = bookingRepository.findByQrRedemptionToken(request.getQrRedemptionToken()).orElse(null);
        if (booking == null) {
            rateLimits.recordFailedScan(caller.getUsername());
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "INVALID QR CODE"));
        }

        if (booking.getEventTicket() == null || !booking.getEventTicket().getId().equals(eventId)) {
            rateLimits.recordFailedScan(caller.getUsername());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("error", "WRONG EVENT GATE! This ticket is registered for a different event."));
        }

        TicketTier tier = booking.getTicketTier();
        String tierName = tier != null ? tier.getName() : GENERAL_TIER;
        Long gateTierId = request.getTicketTierId();
        if (gateTierId != null && (tier == null || !gateTierId.equals(tier.getId()))) {
            // Counted like a wrong-event scan. The ticket isn't used up: it is still valid at its own gate.
            rateLimits.recordFailedScan(caller.getUsername());
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "error", "WRONG TIER! This ticket is for " + tierName + ".",
                    "tierName", tierName));
        }

        boolean admitted = bookingRepository.admitOne(booking.getId(), LocalDateTime.now()) == 1;
        // admitOne clears the persistence context, so this reads the count the UPDATE left behind.
        Booking after = bookingRepository.findById(booking.getId()).orElse(booking);
        int quantity = after.getQuantity() != null ? after.getQuantity() : 1;
        int admittedCount = after.getAdmittedCount() != null ? after.getAdmittedCount() : 0;
        String progress = admittedCount + " of " + quantity + " admitted";

        if (!admitted) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "error", "ALREADY USED! " + progress + ". Last scan at " + describeScanTime(after.getScannedAt()),
                    "admittedCount", admittedCount,
                    "quantity", quantity,
                    "tierName", tierName));
        }

        String message = quantity == 1
                ? "ACCESS GRANTED! Enjoy the show."
                : "ACCESS GRANTED! Admit one: " + progress + ".";
        return ResponseEntity.ok(Map.of(
                "message", message,
                "admittedCount", admittedCount,
                "quantity", quantity,
                "tierName", tierName));
    }

    /** Gate staff read this at a glance, e.g. "10:13 AM on 8 Dec 2026", in the venue's time zone (TimeZoneConfig). */
    private static final DateTimeFormatter SCAN_TIME = DateTimeFormatter.ofPattern("h:mm a 'on' d MMM yyyy", Locale.ENGLISH);

    static String describeScanTime(LocalDateTime scannedAt) {
        return scannedAt == null ? "an earlier scan" : SCAN_TIME.format(scannedAt);
    }

    @GetMapping("/my-bookings")
    public ResponseEntity<List<BookingResponse>> getMyBookings() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        String currentPrincipalEmail = authentication.getName();

        List<Booking> userBookings = bookingRepository.findByBuyerEmail(currentPrincipalEmail);

        List<BookingResponse> response = userBookings.stream()
                .map(BookingResponse::from)
                .toList();

        return ResponseEntity.ok(response);
    }

    /**
     * Returns per-event and per-tier booking sales data for the authenticated organizer.
     * This is the source of truth for the organizer dashboard performance metrics.
     */
    @GetMapping("/organizer-sales")
    public ResponseEntity<List<Map<String, Object>>> getOrganizerSales(@AuthenticationPrincipal UserDetails userDetails) {
        String email = userDetails.getUsername();
        User organizer = userRepository.findByEmail(email)
                .orElseThrow(() -> new UnauthorizedException("Organizer not found"));

        List<Booking> allBookings = bookingRepository.findByEventTicketOrganizer(organizer);

        Map<Long, Map<String, Object>> eventMap = new HashMap<>();

        for (Booking b : allBookings) {
            if (b.getEventTicket() == null) continue;

            Long eventId = b.getEventTicket().getId();
            Map<String, Object> eventEntry = eventMap.computeIfAbsent(eventId, k -> {
                Map<String, Object> entry = new HashMap<>();
                entry.put("eventId", eventId);
                entry.put("eventName", b.getEventTicket().getEventName());
                entry.put("totalSold", 0);
                entry.put("totalRevenue", BigDecimal.ZERO);
                entry.put("tiers", new ArrayList<Map<String, Object>>());
                return entry;
            });

            int qty = b.getQuantity() != null ? b.getQuantity() : 1;
            BigDecimal tierPrice = BigDecimal.ZERO;
            String tierName = "General";
            Long tierId = null;

            if (b.getTicketTier() != null) {
                BigDecimal price = b.getTicketTier().getPrice();
                tierPrice = price != null ? price : BigDecimal.ZERO;
                tierName = b.getTicketTier().getName();
                tierId = b.getTicketTier().getId();
            } else if (b.getEventTicket() != null) {
                BigDecimal price = b.getEventTicket().getPrice();
                tierPrice = price != null ? price : BigDecimal.ZERO;
            }

            eventEntry.put("totalSold", (int) eventEntry.get("totalSold") + qty);
            BigDecimal lineRevenue = tierPrice.multiply(BigDecimal.valueOf(qty));
            eventEntry.put("totalRevenue", ((BigDecimal) eventEntry.get("totalRevenue")).add(lineRevenue));

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> tiers = (List<Map<String, Object>>) eventEntry.get("tiers");
            final Long finalTierId = tierId;
            Map<String, Object> tierEntry = tiers.stream()
                    .filter(t -> {
                        Object id = t.get("tierId");
                        return finalTierId != null ? finalTierId.equals(id) : id == null;
                    })
                    .findFirst()
                    .orElse(null);

            if (tierEntry == null) {
                tierEntry = new HashMap<>();
                tierEntry.put("tierId", tierId);
                tierEntry.put("tierName", tierName);
                tierEntry.put("sold", 0);
                tierEntry.put("revenue", BigDecimal.ZERO);
                tiers.add(tierEntry);
            }

            tierEntry.put("sold", (int) tierEntry.get("sold") + qty);
            tierEntry.put("revenue", ((BigDecimal) tierEntry.get("revenue")).add(lineRevenue));
        }

        return ResponseEntity.ok(new ArrayList<>(eventMap.values()));
    }
}
