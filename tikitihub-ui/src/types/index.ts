// Field names mirror the backend DTOs (com.example.tikitihub.dto / AuthController). Money arrives as JSON
// numbers from BigDecimal; the UI only displays it, the server computes it.

/** The profile returned by POST /auth/login and GET /auth/me (AuthController.profileOf). */
export interface User {
  email: string;
  /** Empty for accounts without a name; older saved sessions may not have it at all. */
  fullName?: string;
  role: 'ROLE_CUSTOMER' | 'ROLE_AGENT' | 'ROLE_ADMIN' | string;
}

/** TicketResponse.TierSummary */
export interface TicketTier {
  id?: number;
  name: string;
  price: number;
  totalQuantity: number;
  remainingQuantity?: number;
}

export interface OrganizerSummary {
  id: number;
  email: string;
  fullName: string;
  role: string;
}

/** TicketResponse. price is the cheapest tier; quantities are sums over the tiers. */
export interface Event {
  id: number;
  eventName: string;
  description: string;
  venue: string;
  eventDate: string; // ISO local date-time
  totalQuantity: number;
  remainingQuantity: number;
  price: number;
  imageUrl?: string | null;
  status: 'UPCOMING' | 'SOLD_OUT' | 'EXPIRED' | 'CANCELLED';
  organizer?: OrganizerSummary | null;
  tiers?: TicketTier[];
  createdAt?: string;
}

/** TicketRequest.TierRequest. id only on update, to change an existing tier. */
export interface TierRequest {
  id?: number;
  name: string;
  price: number;
  totalQuantity: number;
}

/** TicketRequest. No price or stock: the server derives both from the tiers. */
export interface EventRequest {
  eventName: string;
  description: string;
  venue: string;
  eventDate: string;
  imageUrl?: string | null;
  tiers: TierRequest[];
}

/** BookingResponse */
export interface Booking {
  id: number;
  eventId: number | null;
  eventName: string | null;
  venue: string | null;
  eventDate: string | null;
  imageUrl?: string | null;
  tierId: number | null;
  tierName: string | null;
  tierPrice: number | null;
  quantity: number;
  qrRedemptionToken: string;
  status: 'PURCHASED' | 'REDEEMED' | string;
  createdAt: string;
  scannedAt?: string | null;
  /** People let in so far on this booking's QR code (one scan each), out of quantity. */
  admittedCount: number;
  /** The buyer's registered name, printed on the pass. */
  buyerName: string | null;
}

/** PricingService.Quote — exactly what an STK push for this tier and quantity will charge. */
export interface PriceQuote {
  unitPrice: number;
  quantity: number;
  subtotal: number;
  feePercent: number;
  fee: number;
  total: number;
}

/** How an STK push ended (GET /payments/{checkoutRequestId}/status). */
export type PaymentStatus = 'PENDING' | 'COMPLETED' | 'FAILED' | 'OVERSOLD' | 'AMOUNT_MISMATCH';

export interface PaymentStatusResponse {
  checkoutRequestId: string;
  status: PaymentStatus;
  mpesaReceiptNumber: string | null;
}

/** GET /bookings/organizer-sales */
export interface TierSales {
  tierId: number | null;
  tierName: string;
  sold: number;
  revenue: number;
}

export interface EventSales {
  eventId: number;
  eventName: string;
  totalSold: number;
  totalRevenue: number;
  tiers: TierSales[];
}

export interface RegisterRequest {
  email: string;
  password: string;
  fullName: string;
}
