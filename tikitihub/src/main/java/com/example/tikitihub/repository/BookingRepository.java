package com.example.tikitihub.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.example.tikitihub.model.Booking;
import com.example.tikitihub.model.User;

@Repository
public interface BookingRepository extends JpaRepository<Booking, Long> {
    // Crucial lookup function for when we scan a QR code string
    Optional<Booking> findByQrRedemptionToken(String qrRedemptionToken);

    List<Booking> findByBuyerEmail(String email);

    List<Booking> findByEventTicketId(Long eventId);

    List<Booking> findByEventTicketOrganizer(User organizer);

    boolean existsByEventTicketId(Long eventId);

    /**
     * Admits one more person on a booking if any are left, in a single conditional UPDATE so concurrent scans at
     * several gates can never admit more than {@code quantity}. The booking turns REDEEMED with the last admission.
     * Returns 1 if this scan admitted someone, 0 if the booking was already fully used.
     *
     * The status is assigned before the count on purpose: MySQL evaluates SET assignments left to right using
     * values already updated, so this order makes both MySQL and H2 compare against the count before this scan.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE Booking b SET " +
           "b.status = CASE WHEN b.admittedCount + 1 >= b.quantity THEN 'REDEEMED' ELSE b.status END, " +
           "b.scannedAt = :now, " +
           "b.admittedCount = b.admittedCount + 1 " +
           "WHERE b.id = :id AND b.status = 'PURCHASED' AND b.admittedCount < b.quantity")
    int admitOne(@Param("id") Long id, @Param("now") LocalDateTime now);
}