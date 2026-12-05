import { create } from 'zustand';
import apiClient from '../lib/client';
import { apiErrorMessage } from '../lib/apiError';
import type { PriceQuote } from '../types';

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

  /**
   * Trigger M-Pesa STK push for a specific tier purchase. The server computes the amount — the client
   * does not send it.
   */
  initiateMpesaPush: (phone: string, tierId: number, quantity: number) => Promise<boolean>;
  setError: (error: string | null) => void;
  clearPaymentState: () => void;
}

export const usePaymentStore = create<PaymentState>((set) => ({
  loading: false,
  error: null,
  successMessage: null,
  checkoutRequestId: null,
  quote: null,
  quoteError: null,

  fetchQuote: async (tierId, quantity) => {
    set({ quote: null, quoteError: null });
    try {
      const { data } = await apiClient.get<PriceQuote>('/payments/quote', { params: { tierId, quantity } });
      set({ quote: data });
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

  setError: (error) => set({ error }),

  clearPaymentState: () =>
    set({
      loading: false,
      error: null,
      successMessage: null,
      checkoutRequestId: null,
    }),
}));
