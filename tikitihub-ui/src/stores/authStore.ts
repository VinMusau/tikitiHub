import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import type { RegisterRequest, User } from '../types';
import apiClient from '../lib/client';
import { apiErrorMessage } from '../lib/apiError';

interface AuthState {
  user: User | null;
  token: string | null;
  isAuthenticated: boolean;
  loading: boolean;
  error: string | null;
  login: (email: string, password: string) => Promise<void>;
  logout: () => void;
  register: (userData: RegisterRequest) => Promise<void>;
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
        } catch (error: unknown) {
          const errorMessage = apiErrorMessage(error, 'Invalid email or password. Please try again.');
          set({ error: errorMessage, loading: false });
          throw new Error(errorMessage, { cause: error });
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
          throw new Error(apiErrorMessage(error, 'Registration failed. Please try again.'), { cause: error });
        }
      },
    }),
    {
      name: 'auth-storage',
    }
  )
);