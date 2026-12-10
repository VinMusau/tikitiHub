package com.example.tikitihub.security;

import java.time.Duration;
import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.example.tikitihub.exception.TooManyRequestsException;

/**
 * Limits on the signed-in purchase and gate endpoints, keyed by account (and phone), not by IP: these callers
 * are authenticated, and carrier NAT puts many Kenyan mobile users behind one address.
 *
 * <ul>
 *   <li>STK push: per buyer account, and per destination phone across all accounts, so nobody can run up
 *       Daraja calls or flood someone's phone with PIN prompts.</li>
 *   <li>Gate scans: only failed scans (unknown code, or a code for another event) count. Once a scanner hits
 *       the limit every scan is refused until the window resets, so guessing can't tell a hit from a miss,
 *       while a busy gate scanning real tickets is never slowed down.</li>
 * </ul>
 */
@Component
public class PurchaseRateLimits {

    private final RateLimiter rateLimiter;
    private final int stkPushPerAccount;
    private final Duration stkPushPerAccountWindow;
    private final int stkPushPerPhone;
    private final Duration stkPushPerPhoneWindow;
    private final int redeemFailedPerAccount;
    private final Duration redeemFailedWindow;

    public PurchaseRateLimits(RateLimiter rateLimiter,
                              @Value("${app.rate-limit.stk-push.per-account:10}") int stkPushPerAccount,
                              @Value("${app.rate-limit.stk-push.per-account-window:PT15M}") Duration stkPushPerAccountWindow,
                              @Value("${app.rate-limit.stk-push.per-phone:5}") int stkPushPerPhone,
                              @Value("${app.rate-limit.stk-push.per-phone-window:PT15M}") Duration stkPushPerPhoneWindow,
                              @Value("${app.rate-limit.redeem.failed-per-account:30}") int redeemFailedPerAccount,
                              @Value("${app.rate-limit.redeem.failed-window:PT5M}") Duration redeemFailedWindow) {
        this.rateLimiter = rateLimiter;
        this.stkPushPerAccount = stkPushPerAccount;
        this.stkPushPerAccountWindow = stkPushPerAccountWindow;
        this.stkPushPerPhone = stkPushPerPhone;
        this.stkPushPerPhoneWindow = stkPushPerPhoneWindow;
        this.redeemFailedPerAccount = redeemFailedPerAccount;
        this.redeemFailedWindow = redeemFailedWindow;
    }

    /** Records one STK push by {@code accountEmail} to the normalized {@code phone}, or throws if either is over its limit. */
    public void acquireStkPush(String accountEmail, String phone) {
        // Account first, so an account that is already blocked doesn't also use up the phone's quota.
        long retryAfter = rateLimiter.tryAcquire("stk-account:" + key(accountEmail), stkPushPerAccount, stkPushPerAccountWindow);
        if (retryAfter == 0) {
            retryAfter = rateLimiter.tryAcquire("stk-phone:" + phone, stkPushPerPhone, stkPushPerPhoneWindow);
        }
        if (retryAfter > 0) {
            throw new TooManyRequestsException("Too many payment requests. Please wait and try again.", retryAfter);
        }
    }

    /** Undoes one {@link #acquireStkPush}, for a push that never left the server (Daraja unreachable or refused it). */
    public void releaseStkPush(String accountEmail, String phone) {
        rateLimiter.release("stk-account:" + key(accountEmail));
        rateLimiter.release("stk-phone:" + phone);
    }

    /** Throws if {@code scannerEmail} has had too many failed scans recently. Records nothing. */
    public void checkScanAllowed(String scannerEmail) {
        long retryAfter = rateLimiter.retryAfter("redeem-failed:" + key(scannerEmail), redeemFailedPerAccount);
        if (retryAfter > 0) {
            throw new TooManyRequestsException("Too many invalid scans. Please wait and try again.", retryAfter);
        }
    }

    /** Records one failed scan by {@code scannerEmail}. */
    public void recordFailedScan(String scannerEmail) {
        rateLimiter.tryAcquire("redeem-failed:" + key(scannerEmail), redeemFailedPerAccount, redeemFailedWindow);
    }

    private static String key(String email) {
        return email.toLowerCase(Locale.ROOT);
    }
}
