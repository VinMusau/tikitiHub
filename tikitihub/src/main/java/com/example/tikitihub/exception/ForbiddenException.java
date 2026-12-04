package com.example.tikitihub.exception;

/**
 * Thrown when the caller is authenticated and has the right role, but doesn't own the resource
 * (e.g. an organizer touching another organizer's event). Maps to HTTP 403.
 */
public class ForbiddenException extends RuntimeException {
    public ForbiddenException(String message) {
        super(message);
    }
}
