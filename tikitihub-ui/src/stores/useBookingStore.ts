import { create } from 'zustand';
import apiClient from '../lib/client';
import { apiErrorMessage } from '../lib/apiError';
import type { Booking } from '../types';

export interface ScanResponse {
  success: boolean;
  message: string;
}

interface BookingState {
  bookings: Booking[];
  loading: boolean;
  error: string | null;
  fetchUserBookings: () => Promise<void>;
  redeemTicketGateScan: (payload: { qrRedemptionToken: string; eventId: string | number }) => Promise<ScanResponse>;
}

export const useBookingStore = create<BookingState>((set) => ({
  bookings: [],
  loading: false,
  error: null,

  fetchUserBookings: async () => {
    set({ loading: true, error: null });
    try {
      const { data } = await apiClient.get<Booking[]>('/bookings/my-bookings');
      set({ bookings: data, loading: false });
    } catch (error: unknown) {
      set({ error: apiErrorMessage(error, 'Failed to sync your tickets'), loading: false });
    }
  },

  redeemTicketGateScan: async (payload) => {
    try {
      const { data } = await apiClient.post<{ message: string }>('/bookings/redeem', payload);
      return { success: true, message: data.message };
    } catch (error: unknown) {
      return { success: false, message: apiErrorMessage(error, 'Scan verification failed.') };
    }
  },
}));
