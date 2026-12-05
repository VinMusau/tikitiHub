package com.example.tikitihub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

import com.example.tikitihub.model.TicketTier;

class PricingServiceTest {

    @Test
    void feeOutsideZeroToHundredPercentIsRefusedAtStartup() {
        assertThatThrownBy(() -> new PricingService(new BigDecimal("-1"))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new PricingService(new BigDecimal("101"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void halfShillingRoundsUp() {
        // 10 × 1.05 = 10.50 → 11. As doubles this case only works by luck.
        PricingService.Quote q = new PricingService(new BigDecimal("5")).quote(tier("10"), 1);

        assertThat(q.total()).isEqualByComparingTo("11");
        assertThat(q.fee()).isEqualByComparingTo("1");
    }

    @Test
    void zeroFeeChargesTheSubtotalRoundedToWholeShillings() {
        PricingService.Quote q = new PricingService(BigDecimal.ZERO).quote(tier("250.40"), 2);

        assertThat(q.subtotal()).isEqualByComparingTo("500.80");
        assertThat(q.total()).isEqualByComparingTo("501");
    }

    private static TicketTier tier(String price) {
        TicketTier t = new TicketTier();
        t.setPrice(new BigDecimal(price));
        return t;
    }
}
