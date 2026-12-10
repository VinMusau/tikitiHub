import { create } from 'zustand';
import apiClient from '../lib/client';
import { apiErrorMessage } from '../lib/apiError';
import type { PaymentStatus, PaymentStatusResponse, PriceQuote } from '../types';

interface StkPushResponse {
  ResponseCode?: string;
  CheckoutRequestID?: string;
  CustomerMessage?: string;
}

interface PaymentState {
  loading: boolean;
  error: string | null;
  successMessage: string | null;
  checkoutRequestId: string | null;
  quote: PriceQuote | null;
  quoteError: string | null;

  /** Ask the server what this purchase will cost. The checkout page shows this, never its own sums. */
  fetchQuote: (tierId: number, quantity: number) => Promise<void>;

  /** The same quote, returned instead of stored, for pages other than checkout (e.g. the event page). */
  quoteFor: (tierId: number, quantity: number) => Promise<PriceQuote>;

  /**
   * Trigger M-Pesa STK push for a specific tier purchase. The server computes the amount — the client
   * does not send it.
   */
  initiateMpesaPush: (phone: string, tierId: number, quantity: number) => Promise<boolean>;

  /**
   * Ask the server how the current STK push ended and show the outcome. Returns the status, or null if it
   * couldn't be read this time (the caller just tries again on its next poll).
   */
  checkPaymentStatus: () => Promise<PaymentStatus | null>;

  /** Stop waiting: M-Pesa hasn't confirmed in time. The callback may still arrive and create the ticket. */
  stopWaiting: () => void;
  setError: (error: string | null) => void;
  clearPaymentState: () => void;
}

/** What the customer is told once a payment reaches a final status other than COMPLETED. */
function outcomeMessage({ status, mpesaReceiptNumber }: PaymentStatusResponse): string {
  const receipt = mpesaReceiptNumber ? ` (M-Pesa receipt ${mpesaReceiptNumber})` : '';
  switch (status) {
    case 'OVERSOLD':
      return `M-Pesa took your payment${receipt}, but these tickets sold out before it was confirmed. `
        + 'Contact support with your receipt for a refund.';
    case 'AMOUNT_MISMATCH':
      return `We received a payment${receipt} that didn't match this order, so no ticket was issued. `
        + 'Contact support with your receipt.';
    default:
      return "The M-Pesa payment didn't go through, so you haven't been charged. You can try again.";
  }
}

export const usePaymentStore = create<PaymentState>((set, get) => ({
  loading: false,
  error: null,
  successMessage: null,
  checkoutRequestId: null,
  quote: null,
  quoteError: null,

  quoteFor: async (tierId, quantity) => {
    const { data } = await apiClient.get<PriceQuote>('/payments/quote', { params: { tierId, quantity } });
    return data;
  },

  fetchQuote: async (tierId, quantity) => {
    set({ quote: null, quoteError: null });
    try {
      set({ quote: await get().quoteFor(tierId, quantity) });
    } catch (error: unknown) {
      set({ quoteError: apiErrorMessage(error, 'Could not price this order. Please try again.') });
    }
  },

  initiateMpesaPush: async (phone, tierId, quantity) => {
    set({ loading: true, error: null, successMessage: null });

    try {
      const { data } = await apiClient.post<StkPushResponse>('/payments/stk-push', {
        phone,
        tierId,
        quantity,
      });

      if (data && data.ResponseCode === '0') {
        set({
          loading: false,
          checkoutRequestId: data.CheckoutRequestID ?? null,
          successMessage:
            'STK Push sent successfully! Check your device to enter your M-Pesa PIN.',
          error: null,
        });
        return true;
      }

      set({
        loading: false,
        error: data?.CustomerMessage || 'Failed to trigger the M-Pesa push.',
      });
      return false;
    } catch (error: unknown) {
      set({ loading: false, error: apiErrorMessage(error, 'Unable to start the M-Pesa payment. Please try again.') });
      return false;
    }
  },

  checkPaymentStatus: async () => {
    const checkoutRequestId = get().checkoutRequestId;
    if (!checkoutRequestId) return null;
    try {
      const { data } = await apiClient.get<PaymentStatusResponse>(
        `/payments/${encodeURIComponent(checkoutRequestId)}/status`
      );
      if (data.status !== 'PENDING' && data.status !== 'COMPLETED') {
        set({ checkoutRequestId: null, successMessage: null, error: outcomeMessage(data) });
      }
      return data.status;
    } catch {
      return null;
    }
  },

  stopWaiting: () =>
    set({
      checkoutRequestId: null,
      successMessage: null,
      error:
        "We haven't had confirmation from M-Pesa yet. If you entered your PIN, your ticket will appear in "
        + 'My Tickets shortly; if not, you can try again.',
    }),

  setError: (error) => set({ error }),

  clearPaymentState: () =>
    set({
      loading: false,
      error: null,
      successMessage: null,
      checkoutRequestId: null,
    }),
}));
