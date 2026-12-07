import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import type { RegisterRequest, User } from '../types';
import apiClient from '../lib/client';
import { apiErrorMessage } from '../lib/apiError';

interface AuthState {
  /** Who is signed in, for the UI. The session itself is an HttpOnly cookie this code never sees. */
  user: User | null;
  isAuthenticated: boolean;
  loading: boolean;
  error: string | null;
  login: (email: string, password: string) => Promise<void>;
  /** Ends the session on the server (clears the cookie), then locally. */
  logout: () => Promise<void>;
  /** Forgets the user locally only, e.g. after the API answered 401. */
  clearSession: () => void;
  /** Asks the API who the session cookie belongs to, so a stale local "signed in" is corrected. */
  refreshSession: () => Promise<void>;
  register: (userData: RegisterRequest) => Promise<void>;
}

interface UserEnvelope {
  user: User;
}

// Earlier versions kept the JWT in localStorage, where any script could read it. Remove it.
localStorage.removeItem('token');

export const useAuthStore = create<AuthState>()(
  persist(
    (set) => ({
      user: null,
      isAuthenticated: false,
      loading: false,
      error: null,

      login: async (email, password) => {
        set({ loading: true, error: null });
        try {
          const { data } = await apiClient.post<UserEnvelope>('/auth/login', { email, password });
          set({ user: data.user, isAuthenticated: true, loading: false, error: null });
        } catch (error: unknown) {
          const errorMessage = apiErrorMessage(error, 'Invalid email or password. Please try again.');
          set({ error: errorMessage, loading: false });
          throw new Error(errorMessage, { cause: error });
        }
      },

      logout: async () => {
        try {
          await apiClient.post('/auth/logout');
        } catch {
          // Signed out locally regardless; the cookie also expires on its own.
        }
        set({ user: null, isAuthenticated: false });
      },

      clearSession: () => set({ user: null, isAuthenticated: false }),

      refreshSession: async () => {
        try {
          const { data } = await apiClient.get<UserEnvelope>('/auth/me');
          set({ user: data.user, isAuthenticated: true });
        } catch {
          set({ user: null, isAuthenticated: false });
        }
      },

      // Registration never signs the user in: the account must be verified by email first.
      register: async (userData) => {
        try {
          await apiClient.post('/auth/register', userData);
        } catch (error: unknown) {
          throw new Error(apiErrorMessage(error, 'Registration failed. Please try again.'), { cause: error });
        }
      },
    }),
    {
      name: 'auth-storage',
      // Only the profile is stored. Version 1 drops the token that version 0 persisted.
      version: 1,
      partialize: (state) => ({ user: state.user, isAuthenticated: state.isAuthenticated }),
      migrate: (persisted) => {
        const old = (persisted ?? {}) as { user?: User | null };
        return { user: old.user ?? null, isAuthenticated: !!old.user };
      },
    }
  )
);
