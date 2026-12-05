package com.example.tikitihub.controller;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.tikitihub.dto.TicketRequest;
import com.example.tikitihub.dto.TicketResponse;
import com.example.tikitihub.exception.BusinessRuleException;
import com.example.tikitihub.exception.ResourceNotFoundException;
import com.example.tikitihub.exception.UnauthorizedException;
import com.example.tikitihub.model.Ticket;
import com.example.tikitihub.model.TicketTier;
import com.example.tikitihub.model.User;
import com.example.tikitihub.repository.BookingRepository;
import com.example.tikitihub.repository.TicketRepository;
import com.example.tikitihub.repository.TicketTierRepository;
import com.example.tikitihub.repository.TransactionRepository;
import com.example.tikitihub.repository.UserRepository;
import com.example.tikitihub.service.EventAccessService;

import jakarta.persistence.EntityManager;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/tickets")
public class TicketController {

    private final UserRepository userRepository;
    private final TicketRepository ticketRepository;
    private final TicketTierRepository ticketTierRepository;
    private final BookingRepository bookingRepository;
    private final TransactionRepository transactionRepository;
    private final EventAccessService eventAccess;
    private final EntityManager entityManager;

    public TicketController(UserRepository userRepository,
                            TicketRepository ticketRepository,
                            TicketTierRepository ticketTierRepository,
                            BookingRepository bookingRepository,
                            TransactionRepository transactionRepository,
                            EventAccessService eventAccess,
                            EntityManager entityManager) {
        this.userRepository = userRepository;
        this.ticketRepository = ticketRepository;
        this.ticketTierRepository = ticketTierRepository;
        this.bookingRepository = bookingRepository;
        this.transactionRepository = transactionRepository;
        this.eventAccess = eventAccess;
        this.entityManager = entityManager;
    }

    // CREATE an event listing. The organizer is always the caller; ids, price and stock in the body are ignored.
    @PostMapping
    @Transactional
    public ResponseEntity<TicketResponse> createTicket(
            @Valid @RequestBody TicketRequest request,
            @AuthenticationPrincipal UserDetails userDetails) {

        if (request.tiers() == null || request.tiers().isEmpty()) {
            throw new BusinessRuleException("An event needs at least one ticket tier");
        }

        User organizer = userRepository.findByEmail(userDetails.getUsername())
                .orElseThrow(() -> new UnauthorizedException("Authenticated organizer not found"));

        Ticket ticket = new Ticket();
        applyEventFields(ticket, request);
        ticket.setPrice(cheapest(request.tiers().stream().map(TicketRequest.TierRequest::price).toList()));
        ticket.setOrganizer(organizer);
        Ticket savedTicket = ticketRepository.save(ticket);

        for (TicketRequest.TierRequest tr : request.tiers()) {
            ticketTierRepository.save(new TicketTier(tr.name(), tr.price(), tr.totalQuantity(), savedTicket));
        }

        return new ResponseEntity<>(TicketResponse.from(reload(savedTicket.getId())), HttpStatus.CREATED);
    }

    @GetMapping
    public ResponseEntity<List<TicketResponse>> getAllTickets() {
        List<Ticket> upcomingTickets = ticketRepository.findByEventDateAfterOrderByEventDateAsc(LocalDateTime.now());
        upcomingTickets.forEach(this::ensureTiersLoaded);
        return ResponseEntity.ok(upcomingTickets.stream().map(TicketResponse::from).toList());
    }

    @GetMapping("/{id}")
    public ResponseEntity<TicketResponse> getTicketById(@PathVariable Long id) {
        return ticketRepository.findById(id)
                .map(ticket -> {
                    ensureTiersLoaded(ticket);
                    return ResponseEntity.ok(TicketResponse.from(ticket));
                })
                .orElse(ResponseEntity.notFound().build());
    }

    // Public: tier summaries only. Never return TicketTier entities — they reach the organizer's User row.
    @GetMapping("/{id}/tiers")
    public ResponseEntity<List<TicketResponse.TierSummary>> getTicketTiers(@PathVariable Long id) {
        return ResponseEntity.ok(ticketTierRepository.findByTicketId(id).stream()
                .map(TicketResponse.TierSummary::from)
                .toList());
    }

    // Get only the tickets managed by the authenticated agent via /my-listings
    @GetMapping("/my-listings")
    public ResponseEntity<List<TicketResponse>> getMyListings(@AuthenticationPrincipal UserDetails userDetails) {
        return ResponseEntity.ok(eventsOf(userDetails));
    }

    @GetMapping("/my-events")
    public ResponseEntity<List<TicketResponse>> getMyEvents(@AuthenticationPrincipal UserDetails userDetails) {
        return ResponseEntity.ok(eventsOf(userDetails));
    }

    /**
     * UPDATE an event. Only its organizer (or an admin) may do this. Tiers with an id must belong to this
     * event, at most once; tiers without an id are added. Capacity changes keep sold tickets sold and are
     * applied atomically, so they can't race with purchases. Tiers left out of the request are not removed.
     * The event's capacity is the sum of its tiers and its price the cheapest tier, so neither is set here.
     */
    @PutMapping("/{id}")
    @Transactional
    public ResponseEntity<TicketResponse> updateTicket(@PathVariable Long id,
                                                       @Valid @RequestBody TicketRequest request,
                                                       @AuthenticationPrincipal UserDetails userDetails) {
        Ticket ticket = ticketRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Event " + id + " not found"));
        eventAccess.requireCanManage(ticket, userDetails);

        Map<Long, TicketTier> ownTiers = new HashMap<>();
        for (TicketTier t : ticketTierRepository.findByTicketId(id)) {
            ownTiers.put(t.getId(), t);
        }
        List<TicketRequest.TierRequest> tierRequests = request.tiers() == null ? List.of() : request.tiers();
        Set<Long> seen = new HashSet<>();
        for (TicketRequest.TierRequest tr : tierRequests) {
            if (tr.id() != null && !ownTiers.containsKey(tr.id())) {
                throw new BusinessRuleException("Tier " + tr.id() + " does not belong to event " + id);
            }
            if (tr.id() != null && !seen.add(tr.id())) {
                throw new BusinessRuleException("Tier " + tr.id() + " appears more than once");
            }
        }

        applyEventFields(ticket, request);

        for (TicketRequest.TierRequest tr : tierRequests) {
            if (tr.id() == null) {
                ticketTierRepository.save(new TicketTier(tr.name(), tr.price(), tr.totalQuantity(), ticket));
                continue;
            }
            TicketTier tier = ownTiers.get(tr.id());
            tier.setName(tr.name());
            tier.setPrice(tr.price());
            int delta = tr.totalQuantity() - tier.getTotalQuantity();
            if (delta != 0 && ticketTierRepository.adjustCapacity(tier.getId(), delta) == 0) {
                throw new BusinessRuleException("Tier \"" + tr.name() + "\" capacity can't be lower than tickets already sold");
            }
        }

        entityManager.flush();
        ticket.setPrice(cheapest(ticketTierRepository.findByTicketId(id).stream().map(TicketTier::getPrice).toList()));

        return ResponseEntity.ok(TicketResponse.from(reload(id)));
    }

    // DELETE an event. Only its organizer (or an admin), and only before anything has been sold.
    @DeleteMapping("/{id}")
    @Transactional
    public ResponseEntity<Void> deleteTicket(@PathVariable Long id, @AuthenticationPrincipal UserDetails userDetails) {
        Ticket ticket = ticketRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Event " + id + " not found"));
        eventAccess.requireCanManage(ticket, userDetails);

        if (bookingRepository.existsByEventTicketId(id) || transactionRepository.existsByTicketListingId(id)) {
            throw new BusinessRuleException("This event has sales or payments in progress and can't be deleted");
        }

        ticketRepository.delete(ticket);
        return ResponseEntity.noContent().build();
    }

    // ---------------------------------------------------------------- helpers

    private void applyEventFields(Ticket ticket, TicketRequest request) {
        ticket.setEventName(request.eventName());
        ticket.setDescription(request.description());
        ticket.setVenue(request.venue());
        ticket.setEventDate(request.eventDate());
        ticket.setImageUrl(request.imageUrl());
    }

    private static BigDecimal cheapest(List<BigDecimal> prices) {
        return prices.stream().min(Comparator.naturalOrder()).orElse(BigDecimal.ZERO);
    }

    /** Flushes pending changes and re-reads, so responses reflect stock changed by atomic queries. */
    private Ticket reload(Long id) {
        entityManager.flush();
        entityManager.clear();
        Ticket fresh = ticketRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Event " + id + " not found"));
        ensureTiersLoaded(fresh);
        return fresh;
    }

    private void ensureTiersLoaded(Ticket t) {
        if (t.getTiers() == null || t.getTiers().isEmpty()) {
            List<TicketTier> tiers = ticketTierRepository.findByTicketId(t.getId());
            if (tiers != null && !tiers.isEmpty()) {
                t.setTiers(tiers);
            }
        }
    }

    private List<TicketResponse> eventsOf(UserDetails userDetails) {
        User organizer = userRepository.findByEmail(userDetails.getUsername())
                .orElseThrow(() -> new UnauthorizedException("Organizer not found"));
        List<Ticket> tickets = ticketRepository.findByOrganizer(organizer);
        tickets.forEach(this::ensureTiersLoaded);
        return tickets.stream().map(TicketResponse::from).toList();
    }
}
