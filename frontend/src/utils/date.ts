/**
 * Every date the application shows, in one format: dd-mm-yyyy.
 *
 * <p>What this replaces was not one format but none. Most screens called
 * {@code toLocaleDateString()} with no locale, which hands the decision to
 * whatever the browser is set to — so the same leave request read 20/11/2026
 * to one person and 11/20/2026 to another, and the approval email that went
 * with it said 2026-11-20. Three readings of one date, and the one that is
 * wrong by a fortnight looks exactly as plausible as the one that is right.
 *
 * <p>The format is fixed in code rather than taken from the browser. A
 * company whose staff are all in one country wants one answer, and a date on
 * an attendance record is read against a payslip, not against a preference.
 *
 * <p><strong>Date-only strings are parsed as local.</strong> `new Date('2026-12-02')`
 * is midnight UTC, which is the day before in any timezone behind it. The
 * server sends calendar days as plain `yyyy-mm-dd` — an attendance date is a
 * day, not an instant — so those get a time appended before parsing. Values
 * that already carry a time are instants and are left alone.
 */

const TWO = (value: number): string => String(value).padStart(2, '0');

/** `yyyy-mm-dd` exactly, which the server sends for anything that is a calendar day. */
const DATE_ONLY = /^\d{4}-\d{2}-\d{2}$/;

const toDate = (value: string | number | Date | null | undefined): Date | null => {
  if (value === null || value === undefined || value === '') return null;
  if (value instanceof Date) return Number.isNaN(value.getTime()) ? null : value;

  const parsed =
    typeof value === 'string' && DATE_ONLY.test(value)
      ? new Date(`${value}T00:00:00`)
      : new Date(value);

  return Number.isNaN(parsed.getTime()) ? null : parsed;
};

/** What an unreadable or missing date shows as, so a row never renders "Invalid Date". */
export const NO_DATE = '—';

/** `02-12-2026` */
export const formatDate = (value: string | number | Date | null | undefined): string => {
  const date = toDate(value);
  if (!date) return NO_DATE;
  return `${TWO(date.getDate())}-${TWO(date.getMonth() + 1)}-${date.getFullYear()}`;
};

/** `14:30`, in 24-hour time — the clock the attendance records are kept in. */
export const formatTime = (value: string | number | Date | null | undefined): string => {
  const date = toDate(value);
  if (!date) return NO_DATE;
  return `${TWO(date.getHours())}:${TWO(date.getMinutes())}`;
};

/**
 * `14:30:07`, for the live clock on the dashboard.
 */
export const formatClockWithSeconds = (
  value: string | number | Date | null | undefined,
): string => {
  const date = toDate(value);
  if (!date) return NO_DATE;
  return `${formatTime(date)}:${TWO(date.getSeconds())}`;
};

/** `Monday` — the weekday on its own, where the date is already shown beside it. */
export const formatWeekday = (
  value: string | number | Date | null | undefined,
): string => {
  const date = toDate(value);
  if (!date) return NO_DATE;
  return WEEKDAYS[date.getDay()];
};

/** `02-12-2026 14:30` */
export const formatDateTime = (value: string | number | Date | null | undefined): string => {
  const date = toDate(value);
  if (!date) return NO_DATE;
  return `${formatDate(date)} ${formatTime(date)}`;
};

/**
 * `02-12-2026` for one day, `02-12-2026 – 04-12-2026` for a span.
 *
 * A single-day leave written as a range reads as a mistake, so the two are
 * collapsed where they are the same day.
 */
export const formatDateRange = (
  from: string | number | Date | null | undefined,
  to: string | number | Date | null | undefined,
): string => {
  const start = formatDate(from);
  const end = formatDate(to);
  return start === end ? start : `${start} – ${end}`;
};

/**
 * `Tuesday, 02-12-2026`.
 *
 * For the few places where the day of the week is the point — a dashboard
 * greeting, a calendar day being inspected. The date itself stays numeric, so
 * the rule holds; the weekday is extra information rather than a second format.
 */
export const formatDateWithWeekday = (
  value: string | number | Date | null | undefined,
): string => {
  const date = toDate(value);
  if (!date) return NO_DATE;
  return `${WEEKDAYS[date.getDay()]}, ${formatDate(date)}`;
};

/** `Tue, 02-12-2026` — the same thing where space is short. */
export const formatDateWithShortWeekday = (
  value: string | number | Date | null | undefined,
): string => {
  const date = toDate(value);
  if (!date) return NO_DATE;
  return `${WEEKDAYS[date.getDay()].slice(0, 3)}, ${formatDate(date)}`;
};

/** `Tue, 02-12-2026 14:30` */
export const formatDateTimeWithWeekday = (
  value: string | number | Date | null | undefined,
): string => {
  const date = toDate(value);
  if (!date) return NO_DATE;
  return `${formatDateWithShortWeekday(date)} ${formatTime(date)}`;
};

/**
 * `November 2026`, for a month heading.
 *
 * Not a date and so not dd-mm-yyyy: there is no day in it to put first. A
 * calendar whose heading read 01-11-2026 would be claiming to be about a day.
 */
export const formatMonthAndYear = (year: number, month: number): string =>
  `${MONTHS[month - 1]} ${year}`;

const WEEKDAYS = [
  'Sunday',
  'Monday',
  'Tuesday',
  'Wednesday',
  'Thursday',
  'Friday',
  'Saturday',
];

const MONTHS = [
  'January',
  'February',
  'March',
  'April',
  'May',
  'June',
  'July',
  'August',
  'September',
  'October',
  'November',
  'December',
];
