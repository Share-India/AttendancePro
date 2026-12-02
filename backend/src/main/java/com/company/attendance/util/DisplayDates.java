package com.company.attendance.util;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Every date this application shows a person: dd-MM-yyyy, and nothing else.
 *
 * <p>Not a formatting preference. The same leave request used to reach the
 * employee three ways — the screen rendered it through the browser's locale,
 * so 20/11/2026 to one person and 11/20/2026 to another; the approval email
 * said 2026-11-20; and a refusal said "20 November 2026". A date that is
 * wrong by a fortnight looks exactly as plausible as one that is right, and
 * attendance dates are read against payslips.
 *
 * <p>{@link DateTimeUtils} decides what day it is for somebody. This decides
 * how that day is written down. They are kept apart because the first is a
 * correctness question and the second is a presentation one, and only the
 * second is allowed to change because somebody preferred the look of it.
 *
 * <p><strong>Storage and wire formats are untouched.</strong> The database,
 * the JSON the API returns and the ISO strings in between all stay
 * {@code yyyy-MM-dd}, which sorts, parses and compares. This is for text a
 * person reads: email bodies, refusal messages, the header of an export.
 */
public final class DisplayDates {

    /** {@code 02-12-2026} */
    public static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    /** {@code 14:30}, in 24-hour time — the clock punches are recorded in. */
    public static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    /** {@code 02-12-2026 14:30} */
    public static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm");

    /**
     * The Excel number format for a real date cell.
     *
     * <p>Lower case, unlike the Java pattern: Excel's masks spell the month
     * {@code mm} and would read {@code MM} as minutes.
     */
    public static final String EXCEL_DATE_MASK = "dd-mm-yyyy";

    private DisplayDates() {
    }

    /** {@code 02-12-2026}, or an empty string for a date that is not there. */
    public static String of(LocalDate date) {
        return date == null ? "" : DATE.format(date);
    }

    /** {@code 02-12-2026 14:30} in the given zone. */
    public static String of(Instant instant, ZoneId zone) {
        return instant == null ? "" : DATE_TIME.format(instant.atZone(zone));
    }

    /** {@code 14:30} in the given zone. */
    public static String timeOf(Instant instant, ZoneId zone) {
        return instant == null ? "" : TIME.format(instant.atZone(zone));
    }

    /** {@code 02-12-2026 14:30} */
    public static String of(LocalDateTime dateTime) {
        return dateTime == null ? "" : DATE_TIME.format(dateTime);
    }

    /**
     * One day, or a span.
     *
     * <p>A single-day leave written as a range reads as a mistake, so the two
     * ends are collapsed when they are the same day.
     */
    public static String range(LocalDate from, LocalDate to) {
        if (from == null && to == null) {
            return "";
        }
        if (from == null || from.equals(to)) {
            return of(to == null ? from : to);
        }
        if (to == null) {
            return of(from);
        }
        return of(from) + " to " + of(to);
    }
}
