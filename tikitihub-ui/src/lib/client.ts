import axios, { type AxiosRequestConfig, isAxiosError } from 'axios';
import { useAuthStore } from '../stores/authStore';

const baseURL = import.meta.env.VITE_API_URL || 'http://localhost:8080/api';

/**
 * The session is an HttpOnly cookie set by the API: scripts here never see or store the token.
 * withCredentials makes the browser send that cookie on cross-origin API calls.
 */
const apiClient = axios.create({
  baseURL,
  withCredentials: true,
  headers: {
    'Content-Type': 'application/json',
  },
});

// ---------- CSRF ----------
// Writes made with the session cookie must also carry a CSRF token. It comes from GET /auth/csrf
// (which sets the matching HttpOnly cookie) and is kept only in memory. One token lasts the whole session.
const UNSAFE_METHODS = new Set(['post', 'put', 'patch', 'delete']);
let csrfToken: string | null = null;
let csrfRequest: Promise<string> | null = null;

function fetchCsrfToken(): Promise<string> {
  csrfRequest ??= axios
    .get<{ token: string }>(`${baseURL}/auth/csrf`, { withCredentials: true })
    .then(({ data }) => {
      csrfToken = data.token;
      return data.token;
    })
    .finally(() => {
      csrfRequest = null;
    });
  return csrfRequest;
}

apiClient.interceptors.request.use(async (config) => {
  if (UNSAFE_METHODS.has((config.method ?? 'get').toLowerCase())) {
    config.headers.set('X-XSRF-TOKEN', csrfToken ?? (await fetchCsrfToken()));
  }
  return config;
});

interface RetriableConfig extends AxiosRequestConfig {
  csrfRetried?: boolean;
}

// The API issues a new CSRF token at sign-in and sign-out, so the one in memory is stale after either.
const CSRF_RESETTING_PATHS = new Set(['/auth/login', '/auth/logout']);

apiClient.interceptors.response.use(
  (response) => {
    if (response.config.url && CSRF_RESETTING_PATHS.has(response.config.url)) {
      csrfToken = null;
    }
    return response;
  },
  async (error: unknown) => {
    if (!isAxiosError(error) || !error.response) {
      return Promise.reject(error);
    }
    const config = error.config as RetriableConfig | undefined;

    // A stale CSRF token (e.g. the browser dropped its cookie): fetch a fresh one and retry once.
    const body = error.response.data as { type?: string } | undefined;
    if (error.response.status === 403 && body?.type === 'CsrfError' && config && !config.csrfRetried) {
      csrfToken = null;
      config.csrfRetried = true;
      await fetchCsrfToken();
      return apiClient.request(config);
    }

    // The session cookie is missing, expired or revoked: forget the signed-in user locally.
    if (error.response.status === 401) {
      useAuthStore.getState().clearSession();
    }
    return Promise.reject(error);
  }
);

export default apiClient;
