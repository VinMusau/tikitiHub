package com.example.tikitihub.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import com.example.tikitihub.model.Transaction;
import java.util.Optional;

public interface TransactionRepository extends JpaRepository<Transaction, Long> {
    Optional<Transaction> findByCheckoutRequestID(String checkoutRequestID);

    /** The transaction only if {@code email} is its buyer, so nobody can read another customer's payment. */
    Optional<Transaction> findByCheckoutRequestIDAndCustomer_Email(String checkoutRequestID, String email);

    boolean existsByTicketListingId(Long ticketId);
}