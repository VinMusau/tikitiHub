package com.example.tikitihub.dto;

import com.example.tikitihub.model.Transaction;

/**
 * How an STK push ended, for the buyer who started it. {@code status} is one of PENDING, COMPLETED, FAILED,
 * OVERSOLD or AMOUNT_MISMATCH; the receipt is set once M-Pesa has taken the money.
 */
public record PaymentStatusResponse(String checkoutRequestId, String status, String mpesaReceiptNumber) {

    public static PaymentStatusResponse from(Transaction tx) {
        return new PaymentStatusResponse(tx.getCheckoutRequestID(), tx.getStatus(), tx.getMpesaReceiptNumber());
    }
}
