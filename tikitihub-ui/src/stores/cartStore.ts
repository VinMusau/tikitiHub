import { create } from 'zustand';
import { MAX_TICKETS_PER_BOOKING } from '../lib/limits';
import type { Event, TicketTier } from '../types';

export interface CartItem {
  event: Event;
  tier?: TicketTier;
  quantity: number;
}

interface CartState {
  items: CartItem[];
  totalPrice: number;
  addItem: (event: Event, quantity: number, tier?: TicketTier) => void;
  removeItem: (eventId: number, tierId?: number) => void;
  clearCart: () => void;
}

export const useCartStore = create<CartState>((set) => ({
  items: [],
  totalPrice: 0,

  addItem: (event, quantity, tier) => {
    set((state) => {
      const existing = state.items.find(
        item => item.event.id === event.id && item.tier?.id === tier?.id
      );
      const getItemPrice = (item: CartItem) => (item.tier ? item.tier.price : item.event.price);

      let updated: CartItem[];
      if (existing) {
        updated = state.items.map(item =>
          item.event.id === event.id && item.tier?.id === tier?.id
            ? { ...item, quantity: Math.min(item.quantity + quantity, MAX_TICKETS_PER_BOOKING) }
            : item
        );
      } else {
        updated = [...state.items, { event, tier, quantity }];
      }
      return {
        items: updated,
        totalPrice: updated.reduce((sum, item) => sum + (getItemPrice(item) * item.quantity), 0)
      };
    });
  },

  removeItem: (eventId, tierId) => {
    set((state) => {
      const newItems = state.items.filter(
        item => !(item.event.id === eventId && (tierId === undefined || item.tier?.id === tierId))
      );
      const getItemPrice = (item: CartItem) => (item.tier ? item.tier.price : item.event.price);
      return {
        items: newItems,
        totalPrice: newItems.reduce((sum, item) => sum + (getItemPrice(item) * item.quantity), 0)
      };
    });
  },

  clearCart: () => set({ items: [], totalPrice: 0 }),
}));
