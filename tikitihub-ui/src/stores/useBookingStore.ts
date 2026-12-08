import { create } from 'zustand';
import { isAxiosError } from 'axios';
import apiClient from '../lib/client';
import { apiErrorMessage } from '../lib/apiError';
import type { Booking } from '../types';

export interface ScanResponse {
  success: boolean;
  message: string;
  /** The scanned ticket's tier, when the server could identify the ticket. */
  tierName?: string;
}

interface ScanBody {
  message?: string;
  tierName?: string;
}

export interface GateScanRequest {
  qrRedemptionToken: string;
  eventId: number;
  /** Only for a single-tier gate: tickets for other tiers are turned away. */
  ticketTierId?: number;
}

interface BookingState {
  bookings: Booking[];
  loading: boolean;
  error: string | null;
  fetchUserBookings: () => Promise<void>;
  redeemTicketGateScan: (payload: GateScanRequest) => Promise<ScanResponse>;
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
      const { data } = await apiClient.post<ScanBody>('/bookings/redeem', payload);
      return { success: true, message: data.message ?? 'Access granted.', tierName: data.tierName };
    } catch (error: unknown) {
      const tierName = isAxiosError<ScanBody>(error) ? error.response?.data?.tierName : undefined;
      return { success: false, message: apiErrorMessage(error, 'Scan verification failed.'), tierName };
    }
  },
}));
