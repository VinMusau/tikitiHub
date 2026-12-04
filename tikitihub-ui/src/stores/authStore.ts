import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import type { User } from '../types';
import apiClient from '../lib/client';

interface AuthState {
  user: User | null;
  token: string | null;
  isAuthenticated: boolean;
  loading: boolean;
  error: string | null;
  login: (email: string, password: string) => Promise<void>;
  logout: () => void;
  register: (userData: Partial<User>) => Promise<void>;
}

export const useAuthStore = create<AuthState>()(
  persist(
    (set) => ({
      user: null,
      token: null,
      isAuthenticated: false,
      loading: false,
      error: null,

      login: async (email, password) => {
        set({ loading: true, error: null });
        try {
          const { data } = await apiClient.post('/auth/login', { email, password });
          
          if (data && data.token) {
            set({ 
              user: data.user, 
              token: data.token,
              isAuthenticated: true,
              loading: false,
              error: null 
            });
          } else {
            set({ error: 'Invalid response format from server', loading: false });
          }
        } catch (error: any) {
          const errorMessage = error.response?.data?.error || 'Invalid email or password. Please try again.';
          set({ error: errorMessage, loading: false });
          throw new Error(errorMessage);
        }
      },

      logout: () => {
        set({ user: null, token: null, isAuthenticated: false });
      },

      // Registration never signs the user in: the account must be verified by email first.
      register: async (userData) => {
        try {
          await apiClient.post('/auth/register', userData);
        } catch (error: unknown) {
          const apiError = (error as { response?: { data?: { error?: string } } }).response?.data?.error;
          throw new Error(apiError || 'Registration failed. Please try again.', { cause: error });
        }
      },
    }),
    {
      name: 'auth-storage',
    }
  )
);