import { lazy, Suspense, useEffect, type ReactNode } from 'react';
import { BrowserRouter, Routes, Route, useLocation } from 'react-router-dom';
import { Navigate } from 'react-router-dom';
import { useAuthStore } from './stores/authStore';
import Home from './pages/Home';
import Layout from './components/layout/Layout';
import PageErrorBoundary from './components/common/PageErrorBoundary';

// Home is the landing page, so it ships in the main bundle. Every other page (and the heavy libraries only
// it uses: the QR scanner, PDF export) loads on first visit.
const EventDetail = lazy(() => import('./pages/EventDetail'));
const Checkout = lazy(() => import('./pages/Checkout'));
const MyTickets = lazy(() => import('./pages/MyTickets'));
const Login = lazy(() => import('./pages/Login'));
const AgentDashboard = lazy(() => import('./pages/AgentDashboard'));
const Register = lazy(() => import('./pages/Register').then((m) => ({ default: m.Register })));
const VerifyEmail = lazy(() => import('./pages/VerifyEmail'));

function PageLoading() {
  return (
    <div className="flex justify-center py-24" role="status" aria-live="polite">
      <span className="text-sm text-gray-500">Loading…</span>
    </div>
  );
}

/** A failed page load is shown in place of that page only; navigating elsewhere clears it. */
function RoutedPages({ children }: { children: ReactNode }) {
  const { pathname } = useLocation();
  return (
    <PageErrorBoundary resetKey={pathname}>
      <Suspense fallback={<PageLoading />}>{children}</Suspense>
    </PageErrorBoundary>
  );
}

function App() {
  const user = useAuthStore((s) => s.user);
  const refreshSession = useAuthStore((s) => s.refreshSession);
  const isAgent = user?.role === 'ROLE_AGENT';

  // The stored profile is only a hint; the session cookie decides who is signed in.
  useEffect(() => {
    void refreshSession();
  }, [refreshSession]);

  return (
    <BrowserRouter>
      <Layout>
        <RoutedPages>
        <Routes>
          <Route path="/" element={isAgent ? <Navigate to="/organizer/dashboard" replace /> : <Home />} />
          <Route path="/event/:id" element={isAgent ? <Navigate to="/organizer/dashboard" replace /> : <EventDetail />} />
          <Route path="/checkout" element={isAgent ? <Navigate to="/organizer/dashboard" replace /> : <Checkout />} />
          <Route path="/my-tickets" element={isAgent ? <Navigate to="/organizer/dashboard" replace /> : <MyTickets />} />
          <Route path="/verify-email" element={<VerifyEmail />} />
          
          <Route 
            path="/organizer/dashboard" 
            element={isAgent ? <AgentDashboard /> : <Navigate to="/login" replace />} 
          />
          
          <Route path="/login" element={user ? (isAgent ? <Navigate to="/organizer/dashboard" replace /> : <Navigate to="/" replace />) : <Login />} />
          <Route path="/register" element={<Register />} />
        </Routes>
        </RoutedPages>
      </Layout>
    </BrowserRouter>
  );
}

export default App;