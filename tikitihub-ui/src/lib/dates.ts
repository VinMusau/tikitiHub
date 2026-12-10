import { format, isValid, parseISO } from 'date-fns';

// Event times are the venue's wall-clock time, sent as a LocalDateTime string like "2027-01-07T10:30:00"
// (see AGENTS.md). parseISO reads that as local time and format writes it back unchanged, so the venue time is
// shown in any browser. The patterns are fixed, not the browser's locale: "1/7/2027" reads as 1 July in Kenya.

function parse(value: string | null | undefined): Date | null {
  if (!value) return null;
  const date = parseISO(value);
  return isValid(date) ? date : null;
}

/** "Thu, 7 Jan 2027", or "Thursday, 7 Jan 2027" with `long`. Returns `fallback` for a missing or bad date. */
export function formatEventDate(value: string | null | undefined, opts: { long?: boolean; fallback?: string } = {}): string {
  const date = parse(value);
  if (!date) return opts.fallback ?? '';
  return format(date, opts.long ? 'EEEE, d MMM yyyy' : 'EEE, d MMM yyyy');
}

/** "10:30 AM", the same style the gate uses for scan times. */
export function formatEventTime(value: string | Date | null | undefined, fallback = ''): string {
  const date = value instanceof Date ? value : parse(value);
  return date ? format(date, 'h:mm a') : fallback;
}
