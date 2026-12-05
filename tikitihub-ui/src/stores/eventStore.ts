import { create } from 'zustand';
import type { Event, EventRequest } from '../types';
import apiClient from '../lib/client';
import { apiErrorMessage } from '../lib/apiError';

interface EventState {
  events: Event[];
  currentEvent: Event | null;
  loading: boolean;
  error: string | null;

  fetchEvents: () => Promise<void>;
  fetchMyListings: () => Promise<void>;
  fetchEvent: (id: number) => Promise<void>;
  createEvent: (eventData: EventRequest) => Promise<void>;
  updateEvent: (id: number, eventData: EventRequest) => Promise<void>;
}

/** Only the fields the backend's TicketRequest accepts. Price and stock are derived from the tiers. */
const toRequest = (e: EventRequest): EventRequest => ({
  eventName: e.eventName,
  description: e.description,
  venue: e.venue,
  eventDate: e.eventDate,
  imageUrl: e.imageUrl,
  tiers: e.tiers.map(({ id, name, price, totalQuantity }) => ({ id, name, price, totalQuantity })),
});

export const useEventStore = create<EventState>((set) => ({
  events: [],
  currentEvent: null,
  loading: false,
  error: null,

  fetchEvents: async () => {
    set({ loading: true, error: null });
    try {
      const { data } = await apiClient.get<Event[]>('/tickets');
      set({ events: data, loading: false });
    } catch (error: unknown) {
      set({ error: apiErrorMessage(error, 'Failed to fetch events'), loading: false });
    }
  },

  fetchMyListings: async () => {
    set({ loading: true, error: null });
    try {
      const { data } = await apiClient.get<Event[]>('/tickets/my-listings');
      set({ events: data, loading: false });
    } catch (error: unknown) {
      set({ error: apiErrorMessage(error, 'Failed to fetch your listings'), loading: false });
    }
  },

  fetchEvent: async (id) => {
    set({ loading: true, error: null });
    try {
      const { data } = await apiClient.get<Event>(`/tickets/${id}`);
      set({ currentEvent: data, loading: false });
    } catch (error: unknown) {
      set({ error: apiErrorMessage(error, 'Failed to fetch event'), loading: false });
    }
  },

  createEvent: async (eventData) => {
    set({ loading: true, error: null });
    try {
      // Tier ids are ignored on create; stock is server-owned and never sent.
      await apiClient.post('/tickets', toRequest(eventData));
      set({ loading: false });
    } catch (error: unknown) {
      set({ error: apiErrorMessage(error, 'Failed to publish event listing'), loading: false });
      throw error;
    }
  },

  updateEvent: async (id, eventData) => {
    try {
      const { data } = await apiClient.put<Event>(`/tickets/${id}`, toRequest(eventData));
      set((state) => ({
        events: state.events.map((e) => (e.id === id ? data : e)),
      }));
    } catch (error: unknown) {
      set({ error: apiErrorMessage(error, 'Failed to update event') });
      throw error;
    }
  },
}));
