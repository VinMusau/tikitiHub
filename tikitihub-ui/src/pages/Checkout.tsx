import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useCartStore } from '../stores/cartStore';
import { useAuthStore } from '../stores/authStore';
import Button from '../components/common/Button';
import Input from '../components/common/Input';
import Card from '../components/common/Card';
import { ShieldCheck, CreditCard, ShoppingBag, ArrowLeft, AlertCircle, Phone } from 'lucide-react';
import { usePaymentStore } from '../stores/paymentStore';

/** How long to wait for M-Pesa to confirm before telling the customer to check back. */
const PAYMENT_WAIT_MS = 2 * 60 * 1000;

export default function Checkout() {
  const navigate = useNavigate();
  const items = useCartStore((s) => s.items);
  const isAuthenticated = useAuthStore((s) => s.isAuthenticated);

  const loading = usePaymentStore((s) => s.loading);
  const error = usePaymentStore((s) => s.error);
  const successMessage = usePaymentStore((s) => s.successMessage);
  const checkoutRequestId = usePaymentStore((s) => s.checkoutRequestId);
  const initiateMpesaPush = usePaymentStore((s) => s.initiateMpesaPush);
  const setPaymentError = usePaymentStore((s) => s.setError);
  const clearPaymentState = usePaymentStore((s) => s.clearPaymentState);
  const quote = usePaymentStore((s) => s.quote);
  const quoteError = usePaymentStore((s) => s.quoteError);
  const fetchQuote = usePaymentStore((s) => s.fetchQuote);
  const checkPaymentStatus = usePaymentStore((s) => s.checkPaymentStatus);
  const stopWaiting = usePaymentStore((s) => s.stopWaiting);

  const [paymentMethod, setPaymentMethod] = useState('mpesa');
  const [mpesaPhone, setMpesaPhone] = useState('');
  // The cart line being paid for. It leaves the cart only once the payment is confirmed.
  const [payingLine, setPayingLine] = useState<{ eventId: number; tierId: number } | null>(null);

  // One STK push pays for one cart line: the first. The server prices it; this page only shows the quote.
  const payingItem = items[0];
  const payingTierId = payingItem?.tier?.id;
  const payingQuantity = payingItem?.quantity;

  useEffect(() => {
    if (isAuthenticated && payingTierId != null && payingQuantity) {
      fetchQuote(payingTierId, payingQuantity);
    }
  }, [isAuthenticated, payingTierId, payingQuantity, fetchQuote]);

  // Ask the server how the payment ended: a new booking only counts once the callback has completed it.
  useEffect(() => {
    if (!checkoutRequestId) return;
    const startedAt = Date.now();
    let finished = false;
    const intervalId = setInterval(async () => {
      if (finished) return;
      const status = await checkPaymentStatus();
      if (status === 'COMPLETED') {
        finished = true;
        clearInterval(intervalId);
        if (payingLine) useCartStore.getState().removeItem(payingLine.eventId, payingLine.tierId);
        clearPaymentState();
        navigate('/my-tickets');
      } else if (status !== null && status !== 'PENDING') {
        finished = true;
        clearInterval(intervalId);
      } else if (Date.now() - startedAt > PAYMENT_WAIT_MS) {
        finished = true;
        clearInterval(intervalId);
        stopWaiting();
      }
    }, 2500);
    return () => {
      finished = true;
      clearInterval(intervalId);
    };
  }, [checkoutRequestId, checkPaymentStatus, stopWaiting, clearPaymentState, navigate, payingLine]);

  if (!isAuthenticated) {
    return (
      <div className="container mx-auto px-4 py-16 text-center max-w-md">
        <div className="w-12 h-12 bg-indigo-50 rounded-full flex items-center justify-center mx-auto mb-4">
          <ShieldCheck className="w-6 h-6 text-indigo-600" />
        </div>
        <h2 className="text-xl font-black text-slate-900 tracking-tight mb-2">Authentication Required</h2>
        <p className="text-xs text-slate-400 mb-6 leading-relaxed">
          You need to be logged in to securely purchase tickets and link them to your user profile.
        </p>
        <Button onClick={() => navigate('/login')} className="w-full bg-indigo-600 text-white font-bold text-xs py-2.5 rounded-xl shadow-xs">
          Sign In to Account
        </Button>
      </div>
    );
  }

  if (items.length === 0) {
    return (
      <div className="container mx-auto px-4 py-16 text-center max-w-md">
        <div className="w-12 h-12 bg-slate-100 rounded-full flex items-center justify-center mx-auto mb-4">
          <ShoppingBag className="w-5 h-5 text-slate-400" />
        </div>
        <h2 className="text-xl font-black text-slate-900 tracking-tight mb-2">Your Cart is Empty</h2>
        <p className="text-xs text-slate-400 mb-6 leading-relaxed">
          There are no reserved event passes pending checkout at this moment.
        </p>
        <Button onClick={() => navigate('/')} className="w-full bg-indigo-600 text-white font-bold text-xs py-2.5 rounded-xl shadow-xs">
          Browse Upcoming Events
        </Button>
      </div>
    );
  }

  const formatMpesaNumber = (rawPhone: string) => {
    let clean = rawPhone.replace(/\D/g, '');
    if (clean.startsWith('0')) clean = '254' + clean.substring(1);
    else if (clean.startsWith('7') || clean.startsWith('1')) clean = '254' + clean;
    return clean;
  };

  const handleCheckout = async () => {
    const targetItem = payingItem;

    if (paymentMethod !== "mpesa" || !targetItem) return;

    // A tier without an id can't be paid for: the server prices the order from the tier id.
    const tierId = targetItem.tier?.id;
    if (tierId == null) {
      setPaymentError("Please select a tier for this event before checking out.");
      return;
    }

    const formattedPhone = formatMpesaNumber(mpesaPhone);
    if (!/^254(7|1)\d{8}$/.test(formattedPhone)) {
      setPaymentError("Please supply a valid Safaricom phone number (07XX... or 01XX...)");
      return;
    }

    setPayingLine({ eventId: targetItem.event.id, tierId });
    await initiateMpesaPush(formattedPhone, tierId, targetItem.quantity);
  };

  return (
    <div className="container mx-auto px-4 py-8 max-w-4xl text-slate-800">
      <button
        onClick={() => navigate("/")}
        className="flex items-center gap-1.5 text-xs text-slate-400 font-bold hover:text-slate-600 transition-colors mb-4"
      >
        <ArrowLeft className="w-3.5 h-3.5" /> Back to listings
      </button>

      <h1 className="text-2xl font-black text-slate-900 tracking-tight mb-8">
        Secure Checkout
      </h1>

      {error && (
        <div className="mb-6 bg-rose-50 border border-rose-100 rounded-2xl p-4 flex items-start gap-3">
          <AlertCircle className="w-4 h-4 text-rose-600 mt-0.5 shrink-0" />
          <div className="text-xs font-semibold text-rose-700 leading-relaxed">
            {error}
          </div>
        </div>
      )}

      {successMessage && (
        <div className="mb-6 bg-emerald-50 border border-emerald-100 rounded-2xl p-4 flex items-start gap-3">
          <div className="text-xs font-semibold text-emerald-700 leading-relaxed">
            {successMessage}
          </div>
        </div>
      )}

      <div className="grid grid-cols-1 md:grid-cols-3 gap-8 items-start">
        <div className="md:col-span-2 space-y-6">
          {/* Order Summary Panel */}
          <Card className="p-6 bg-white border border-slate-200 rounded-2xl shadow-2xs">
            <h3 className="text-sm font-black text-slate-900 uppercase tracking-wider mb-4">
              Pass Summary
            </h3>
            <div className="divide-y divide-slate-100">
              {items.map((item) => {
                const unitPrice = item.tier?.price ?? item.event.price;
                const lineTotal = unitPrice * item.quantity;
                return (
                  <div
                    key={`${item.event.id}-${item.tier?.id ?? "base"}`}
                    className="flex justify-between py-3 first:pt-0 last:pb-0 text-xs"
                  >
                    <div>
                      <p className="font-bold text-slate-800">
                        {item.event.eventName}
                      </p>
                      {item.tier && (
                        <p className="text-[10px] text-purple-600 font-bold mt-0.5">
                          {item.tier.name}
                        </p>
                      )}
                      <p className="text-[10px] text-slate-400 font-semibold mt-0.5">
                        Quantity: {item.quantity} × KES {unitPrice.toFixed(2)}
                      </p>
                    </div>
                    <p className="font-bold text-slate-900 font-mono">
                      KES {lineTotal.toFixed(2)}
                    </p>
                  </div>
                );
              })}
            </div>
          </Card>

          {/* Payment Form Block */}
          <Card className="p-6 bg-white border border-slate-200 rounded-2xl shadow-2xs">
            <h3 className="text-sm font-black text-slate-900 uppercase tracking-wider mb-4 flex items-center gap-1.5">
              <CreditCard className="w-4 h-4 text-indigo-600" /> Payment
              Parameters
            </h3>
            <div className="space-y-4">
              <div>
                <label className="block text-[11px] font-bold text-slate-500 uppercase tracking-wider mb-2">
                  Gateway Protocol
                </label>
                <select
                  value={paymentMethod}
                  onChange={(e) => setPaymentMethod(e.target.value)}
                  className="w-full px-3 py-2 bg-slate-50 border border-slate-200 rounded-xl text-xs font-medium text-slate-700 focus:outline-none focus:ring-1 focus:ring-indigo-500 cursor-pointer"
                >
                  <option value="mpesa">
                    Lipa Na M-Pesa Online (STK Push)
                  </option>
                  <option value="credit">
                    Credit Card (Simulation Gateway)
                  </option>
                </select>
              </div>

              {paymentMethod === "mpesa" ? (
                <div className="p-4 bg-emerald-50/50 border border-emerald-100 rounded-2xl space-y-3">
                  <div className="flex items-center gap-2 text-emerald-800 text-xs font-bold mb-1">
                    <Phone className="w-4 h-4" /> M-Pesa Direct STK Push
                  </div>
                  <p className="text-[11px] text-slate-500 leading-relaxed mb-2">
                    Enter your active Safaricom phone number below. A secure PIN
                    prompt menu will be sent to your device.
                  </p>
                  <Input
                    label="M-Pesa Mobile Number"
                    placeholder="e.g. 0712345678"
                    value={mpesaPhone}
                    onChange={(e) => setMpesaPhone(e.target.value)}
                    className="text-xs font-mono tracking-wide"
                  />
                </div>
              ) : (
                <div className="space-y-4">
                  <Input
                    label="Card Number"
                    placeholder="1234 5678 9012 3456"
                    className="text-xs"
                  />
                  <div className="grid grid-cols-2 gap-4">
                    <Input
                      label="Expiry Date"
                      placeholder="MM/YY"
                      className="text-xs"
                    />
                    <Input
                      label="CVV"
                      placeholder="123"
                      type="password"
                      maxLength={4}
                      className="text-xs"
                    />
                  </div>
                  <Input
                    label="Name on Card"
                    placeholder="John Doe"
                    className="text-xs"
                  />
                </div>
              )}
            </div>
          </Card>
        </div>

        <div className="sticky top-24">
          <Card className="p-5 bg-slate-50/60 border border-slate-200 rounded-2xl shadow-2xs">
            <h3 className="text-sm font-black text-slate-900 uppercase tracking-wider mb-4">
              Total Breakdown
            </h3>

            <div className="space-y-2.5 text-xs font-medium text-slate-500">
              {quoteError ? (
                <p className="text-rose-600 font-semibold">{quoteError}</p>
              ) : !quote ? (
                <p className="text-slate-400">Calculating total…</p>
              ) : (
                <>
                  <div className="flex justify-between">
                    <span>Subtotal</span>
                    <span className="font-bold text-slate-700 font-mono">
                      KES {quote.subtotal.toFixed(2)}
                    </span>
                  </div>
                  <div className="flex justify-between">
                    <span>Platform fee ({quote.feePercent}%, rounded to whole KES)</span>
                    <span className="font-bold text-slate-700 font-mono">
                      KES {quote.fee.toFixed(2)}
                    </span>
                  </div>

                  <div className="border-t border-slate-200 border-dashed pt-3 mt-3">
                    <div className="flex justify-between items-baseline">
                      <span className="text-slate-900 font-bold">Total Due</span>
                      <span className="text-lg font-black text-slate-900 font-mono">
                        KES {quote.total.toLocaleString()}
                      </span>
                    </div>
                  </div>
                </>
              )}
              {items.length > 1 && (
                <p className="text-[10px] text-slate-400 leading-relaxed pt-2">
                  This payment covers the first pass listed. The others stay in your cart to pay for next.
                </p>
              )}
            </div>

            <Button
              onClick={handleCheckout}
              variant="primary"
              fullWidth
              className="mt-5 bg-indigo-600 hover:bg-indigo-700 text-white font-bold text-xs py-2.5 rounded-xl shadow-xs transition-colors cursor-pointer"
              disabled={loading || !quote || !!checkoutRequestId}
            >
              {loading
                ? "Processing Order..."
                : checkoutRequestId
                  ? "Waiting for M-Pesa confirmation..."
                  : paymentMethod === "mpesa"
                  ? "Prompt M-Pesa STK Menu"
                  : "Authorize & Book Tickets"}
            </Button>

            <span className="block text-[10px] text-slate-400 text-center mt-3 leading-relaxed">
              Secured connection to TikitiHub.
            </span>
          </Card>
        </div>
      </div>
    </div>
  );
}