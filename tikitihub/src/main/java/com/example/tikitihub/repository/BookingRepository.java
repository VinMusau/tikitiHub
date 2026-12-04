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
     * Marks a booking redeemed only if it hasn't been already. Returns 1 for the one scan that wins;
     * concurrent or repeat scans get 0.
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Booking b SET b.status = 'REDEEMED', b.scannedAt = :now " +
           "WHERE b.id = :id AND b.status = 'PURCHASED'")
    int markRedeemedIfUnused(@Param("id") Long id, @Param("now") LocalDateTime now);
}