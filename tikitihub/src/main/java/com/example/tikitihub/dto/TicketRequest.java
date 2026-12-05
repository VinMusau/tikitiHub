package com.example.tikitihub.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * What an organizer may set when creating or updating an event. Deliberately has no id, organizer,
 * status, price or stock: the event's price and capacity are derived from its tiers by the server.
 */
public record TicketRequest(
        @NotBlank @Size(max = 255) String eventName,
        @Size(max = 5000) String description,
        @NotBlank @Size(max = 255) String venue,
        @NotNull @Future LocalDateTime eventDate,
        @Size(max = 2048)
        @Pattern(regexp = "^https?://\\S+$", message = "must be an http(s) URL")
        String imageUrl,
        @Size(max = 20) List<@NotNull @Valid TierRequest> tiers
) {
    /**
     * A tier in a create/update request. {@code id} is only meaningful on update, where it must refer to a
     * tier of the same event; on create it is ignored. Remaining stock is never client-supplied.
     */
    public record TierRequest(
            Long id,
            @NotBlank @Size(max = 100) String name,
            @NotNull @PositiveOrZero @Digits(integer = 10, fraction = 2) BigDecimal price,
            @NotNull @Positive @Max(1_000_000) Integer totalQuantity
    ) {}
}
