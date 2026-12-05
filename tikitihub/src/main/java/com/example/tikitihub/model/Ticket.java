package com.example.tikitihub.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.Formula;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@DynamicUpdate // only write changed columns, so a save never clobbers stock updated atomically
@Table(name = "tickets")
@Data
@NoArgsConstructor
public class Ticket {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String eventName;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(nullable = false)
    private String venue;

    @Column(nullable = false)
    private LocalDateTime eventDate;

    /** The cheapest tier's price ("from KES …"). Set by the server from the tiers, never by the client. */
    @Column(nullable = false)
    private BigDecimal price;

    /*
     * Stock lives on the tiers only. These are read-only sums of the tiers' columns, evaluated by the
     * database when the event is loaded, so they can never drift from what is actually for sale.
     */
    @Formula("(SELECT COALESCE(SUM(tt.total_quantity), 0) FROM ticket_tiers tt WHERE tt.ticket_id = id)")
    @Setter(AccessLevel.NONE)
    private Integer totalQuantity;

    @Formula("(SELECT COALESCE(SUM(tt.remaining_quantity), 0) FROM ticket_tiers tt WHERE tt.ticket_id = id)")
    @Setter(AccessLevel.NONE)
    private Integer remainingQuantity;

    @Column(columnDefinition = "TEXT")
    private String imageUrl;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TicketStatus status = TicketStatus.UPCOMING;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "organizer_id", nullable = false)
    private User organizer;

    @OneToMany(mappedBy = "ticket", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @JsonIgnoreProperties("ticket")
    private List<TicketTier> tiers = new ArrayList<>();

    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now();
        if (this.tiers != null) {
            for (TicketTier tier : this.tiers) {
                tier.setTicket(this);
                if (tier.getRemainingQuantity() == null) {
                    tier.setRemainingQuantity(tier.getTotalQuantity());
                }
            }
        }
        updateStatus();
    }

    @PreUpdate
    @PostLoad
    public void updateStatus() {
        if (this.status == TicketStatus.CANCELLED) {
            return;
        }

        LocalDateTime now = LocalDateTime.now();
        
        if (this.eventDate != null && this.eventDate.isBefore(now)) {
            this.status = TicketStatus.EXPIRED;
        } 
        else if (this.remainingQuantity != null && this.remainingQuantity <= 0) {
            this.status = TicketStatus.SOLD_OUT;
        } 
        else {
            this.status = TicketStatus.UPCOMING;
        }
    }
}
