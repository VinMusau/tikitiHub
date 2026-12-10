package com.example.tikitihub.exception;

/**
 * M-Pesa (Daraja) couldn't be reached or didn't accept a request. Maps to HTTP 503 with a message for the customer;
 * the message here, and the cause, are for the log only.
 *
 * {@code pushMayHaveBeenSent} is true only when an STK push request went out and its reply never came back (a
 * timeout), so a PIN prompt could still reach the customer's phone. In every other case nothing was sent.
 */
public class MpesaUnavailableException extends RuntimeException {

    private final boolean pushMayHaveBeenSent;

    public MpesaUnavailableException(String message, boolean pushMayHaveBeenSent, Throwable cause) {
        super(message, cause);
        this.pushMayHaveBeenSent = pushMayHaveBeenSent;
    }

    public boolean pushMayHaveBeenSent() {
        return pushMayHaveBeenSent;
    }
}
