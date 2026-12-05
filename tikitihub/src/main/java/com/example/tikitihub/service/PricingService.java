package com.example.tikitihub.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.example.tikitihub.model.TicketTier;

/**
 * The one place an order's price is worked out. The checkout page shows this quote and the STK push
 * charges it, so what the customer sees is what M-Pesa asks for.
 */
@Service
public class PricingService {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final BigDecimal feePercent;

    public PricingService(@Value("${app.platform.fee-percent:5}") BigDecimal feePercent) {
        if (feePercent == null || feePercent.signum() < 0 || feePercent.compareTo(HUNDRED) > 0) {
            throw new IllegalStateException("app.platform.fee-percent (PLATFORM_FEE_PERCENT) must be between 0 and 100");
        }
        this.feePercent = feePercent;
    }

    /**
     * @param unitPrice  the tier's price
     * @param subtotal   unitPrice × quantity
     * @param feePercent the platform fee rate
     * @param fee        total − subtotal
     * @param total      what M-Pesa will charge: subtotal plus the fee, rounded half-up to whole shillings
     *                   because STK push only accepts whole amounts
     */
    public record Quote(BigDecimal unitPrice, int quantity, BigDecimal subtotal,
                        BigDecimal feePercent, BigDecimal fee, BigDecimal total) {}

    public Quote quote(TicketTier tier, int quantity) {
        BigDecimal unitPrice = tier.getPrice() == null ? BigDecimal.ZERO : tier.getPrice();
        BigDecimal subtotal = unitPrice.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
        BigDecimal total = subtotal
                .multiply(HUNDRED.add(feePercent))
                .divide(HUNDRED, 0, RoundingMode.HALF_UP);
        return new Quote(unitPrice, quantity, subtotal, feePercent, total.subtract(subtotal), total);
    }
}
