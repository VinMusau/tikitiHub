package com.example.tikitihub.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * What an organizer may set when creating or updating an event. Deliberately has no id, organizer,
 * status or remaining stock: those are owned by the server.
 */
public record TicketRequest(
        @NotBlank @Size(max = 255) String eventName,
        @Size(max = 5000) String description,
        @NotBlank @Size(max = 255) String venue,
        @NotNull LocalDateTime eventDate,
        @NotNull @PositiveOrZero BigDecimal price,
        @NotNull @Positive Integer totalQuantity,
        @Size(max = 2048) String imageUrl,
        @Valid List<TierRequest> tiers
) {
    /**
     * A tier in a create/update request. {@code id} is only meaningful on update, where it must refer to a
     * tier of the same event; on create it is ignored. Remaining stock is never client-supplied.
     */
    public record TierRequest(
            Long id,
            @NotBlank @Size(max = 100) String name,
            @NotNull @PositiveOrZero Double price,
            @NotNull @Positive Integer totalQuantity
    ) {}
}
