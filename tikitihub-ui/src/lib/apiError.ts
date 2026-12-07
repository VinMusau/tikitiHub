import { isAxiosError } from 'axios';

/** Error body shape produced by the backend's GlobalExceptionHandler and auth endpoints. */
interface ApiErrorBody {
  error?: string;
  message?: string;
  fields?: Record<string, string>;
}

/**
 * A message fit to show the user for a failed API call: a field validation message if there is one,
 * then the server's error text, then `fallback`. Never a raw axios/network message.
 */
export function apiErrorMessage(err: unknown, fallback: string): string {
  if (isAxiosError<ApiErrorBody>(err)) {
    const body = err.response?.data;
    const firstField = body?.fields ? Object.entries(body.fields)[0] : undefined;
    if (firstField) return `${firstField[0]}: ${firstField[1]}`;
    const message = body?.error || body?.message || fallback;
    if (err.response?.status === 429) return message + retryHint(err.response.headers['retry-after']);
    return message;
  }
  if (err instanceof Error && err.message) return err.message;
  return fallback;
}

/** " You can retry in about 3 minutes." from a Retry-After header in seconds, or "" if there isn't a usable one. */
function retryHint(header: unknown): string {
  const seconds = Number(header);
  if (!Number.isFinite(seconds) || seconds <= 0) return '';
  if (seconds < 60) return ` You can retry in ${Math.ceil(seconds)} seconds.`;
  const minutes = Math.ceil(seconds / 60);
  return ` You can retry in about ${minutes} minute${minutes === 1 ? '' : 's'}.`;
}
