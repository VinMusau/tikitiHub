package com.example.tikitihub.model;

import java.math.BigDecimal;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import org.hibernate.annotations.DynamicUpdate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;

@Entity
@DynamicUpdate // only write changed columns, so a save never clobbers stock updated atomically
@Table(name = "ticket_tiers")
@Data
@AllArgsConstructor
public class TicketTier {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name; 

    /** Exact money. Maps to DECIMAL(38,2), the same as {@link Ticket#getPrice()}. */
    @Column(nullable = false)
    private BigDecimal price;

    @Column(nullable = false)
    private Integer totalQuantity;

    @Column(nullable = false)
    private Integer remainingQuantity;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ticket_id", nullable = false)
    @JsonIgnoreProperties({"tiers", "hibernateLazyInitializer", "handler"})
    private Ticket ticket; 

    @jakarta.persistence.PrePersist
    protected void onCreate() {
        if (this.remainingQuantity == null) {
            this.remainingQuantity = this.totalQuantity;
        }
    }

    public TicketTier() {}

    public TicketTier(String name, BigDecimal price, Integer totalQuantity, Ticket ticket) {
        this.name = name;
        this.price = price;
        this.totalQuantity = totalQuantity;
        this.remainingQuantity = totalQuantity;
        this.ticket = ticket;
    }
}
