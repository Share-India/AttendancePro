package com.company.attendance.service;

import com.company.attendance.entity.Attendance;
import com.company.attendance.entity.CompanySetting;
import com.company.attendance.repository.AttendanceRepository;
import com.company.attendance.repository.CompanySettingRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.company.attendance.util.DateTimeUtils;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;

/**
 * The month's shared grace allowance.
 *
 * <p>Grace used to be per day — 15 minutes every morning, with nothing
 * counting the total — so somebody could arrive a quarter of an hour late on
 * every working day of a month and never be recorded late. This is a budget
 * instead: 30 minutes for the whole month, spent by whichever late arrivals
 * come first.
 *
 * <p>Only the excess is recorded. With 5 minutes of the month left and a
 * 12-minute arrival, the day shows 7 minutes late. The remaining 5 are spent,
 * and the next late arrival gets nothing.
 *
 * <p><strong>A day is no longer independent.</strong> Whether the 20th counts
 * as late depends on what the 3rd spent. Two consequences follow, and both are
 * deliberate:
 *
 * <ul>
 *   <li>Recomputing a day excludes that day's own prior spend from the total,
 *       so settling the same day twice does not charge the pool twice.
 *   <li>Changing a day so that it draws less — a regularisation, a corrected
 *       punch — refunds the rest of that month. The minutes released belong
 *       to the pool, not to the day that gives them back, and a day charged
 *       only because the pool was empty on the morning it was settled has a
 *       claim on them. Without this the same 10:02 arrival is forgiven on one
 *       date and a late mark on another, which is not a rule anybody can
 *       follow. See {@link #refundRestOfMonth}.
 * </ul>
 */
@Service
public class MonthlyGraceService {

    private static final Logger log = LoggerFactory.getLogger(MonthlyGraceService.class);

    private static final String SETTING_KEY = "attendance.monthly_grace_minutes";

    /** Used when the setting is missing or unreadable. */
    private static final int DEFAULT_MONTHLY_GRACE = 30;

    private final AttendanceRepository attendanceRepository;
    private final CompanySettingRepository companySettingRepository;
    private final CalendarService calendarService;

    public MonthlyGraceService(AttendanceRepository attendanceRepository,
                               CompanySettingRepository companySettingRepository,
                               CalendarService calendarService) {
        this.attendanceRepository = attendanceRepository;
        this.companySettingRepository = companySettingRepository;
        this.calendarService = calendarService;
    }

    /**
     * How a day's raw lateness is split between the month's allowance and the
     * record.
     *
     * @param graceUsedMinutes what this day draws from the month's pool
     * @param lateMinutes      what is recorded against the day after that
     */
    public record Allowance(int graceUsedMinutes, int lateMinutes) {

        static Allowance none(int lateMinutes) {
            return new Allowance(0, Math.max(0, lateMinutes));
        }
    }

    /**
     * Applies the month's remaining allowance to one day's lateness.
     *
     * <p>Reads what the rest of the month has already spent, so settling the
     * same day repeatedly is safe: the day's own earlier spend is excluded
     * from the total rather than counted against it.
     *
     * @param employeeId whose allowance
     * @param date       the business date being settled
     * @param rawLateMinutes minutes past the shift start, before any grace
     */
    @Transactional(readOnly = true)
    public Allowance apply(Long employeeId, LocalDate date, int rawLateMinutes) {
        if (rawLateMinutes <= 0 || employeeId == null || date == null) {
            return Allowance.none(rawLateMinutes);
        }

        int monthly = monthlyGraceMinutes();
        if (monthly <= 0) {
            return Allowance.none(rawLateMinutes);
        }

        // The pool covers the month, but never reaches back past go-live.
        // Grace recorded before the system was in use — a test punch, a trial
        // run — would otherwise come out of the minutes people actually have
        // from day one, spending the buffer before anybody had used it.
        LocalDate monthStart = monthStartNotBeforeTracking(date);
        LocalDate monthEnd = date.withDayOfMonth(1).plusMonths(1).minusDays(1);

        // Excluding this date is what makes re-settlement idempotent.
        Integer spentElsewhere = attendanceRepository
                .sumGraceUsedInMonthExcluding(employeeId, monthStart, monthEnd, date);
        int alreadySpent = spentElsewhere == null ? 0 : spentElsewhere;

        int remaining = Math.max(0, monthly - alreadySpent);
        int used = Math.min(rawLateMinutes, remaining);

        return new Allowance(used, rawLateMinutes - used);
    }

    /**
     * Applies the allowance to a day and writes both figures onto it.
     *
     * <p>The two belong together — the minutes recorded and the minutes
     * forgiven are one decision — and every settlement path needs both. A
     * caller that set only the late minutes would leave the pool unspent and
     * forgive the same lateness again next week.
     *
     * @param rawLateMinutes minutes past the shift start, before any grace
     */
    @Transactional(readOnly = true)
    public void applyTo(Attendance attendance, int rawLateMinutes) {
        Allowance allowance = apply(
                attendance.getEmployee() == null ? null : attendance.getEmployee().getId(),
                attendance.getAttendanceDate(),
                rawLateMinutes);

        attendance.setGraceUsedMinutes(allowance.graceUsedMinutes());
        attendance.setLateMinutes(allowance.lateMinutes());
    }

    /**
     * Gives the rest of the month back whatever the pool can now absorb.
     *
     * <p>Called after a day has been re-settled for less than it drew before.
     * The minutes that releases belong to the month rather than to that day,
     * so the days charged only because the pool was empty are entitled to
     * them, and the caller's own day is left alone — it has just been settled.
     *
     * <p>Two bounds, both deliberate:
     *
     * <ul>
     *   <li><strong>The current month only.</strong> A correction made in
     *       February to a day in December does not rewrite December. That
     *       month has been through payroll, and an approval should not
     *       silently restate a payslip already paid.
     *   <li><strong>Downwards only.</strong> A day is rewritten only where the
     *       recomputation charges it less than it carries. A correction that
     *       takes minutes <em>out</em> of the pool instead of returning them
     *       can leave the month overdrawn, and the days already settled keep
     *       what they were given: nobody acquires a late mark from somebody
     *       else's approval.
     * </ul>
     *
     * <p>A day's raw lateness is reconstructed as what it drew plus what it
     * was charged — which is precisely what those two figures mean. No punch
     * time, shift or policy is consulted, so this cannot disagree with the
     * original settlement about anything except the pool.
     *
     * @param date the day just re-settled, excluded from the sweep
     * @param zone the employee's zone, which decides what month it is now
     * @return minutes of recorded lateness withdrawn across the month
     */
    @Transactional
    public int refundRestOfMonth(Long employeeId, LocalDate date, ZoneId zone) {
        if (employeeId == null || date == null) {
            return 0;
        }
        ZoneId resolved = zone == null ? DateTimeUtils.FALLBACK_ZONE : zone;
        if (!YearMonth.from(date).equals(YearMonth.now(resolved))) {
            return 0;
        }

        LocalDate monthStart = monthStartNotBeforeTracking(date);
        LocalDate monthEnd = date.withDayOfMonth(1).plusMonths(1).minusDays(1);

        int refunded = 0;
        for (Attendance day : attendanceRepository
                .findLateDaysInMonthExcluding(employeeId, monthStart, monthEnd, date)) {

            int raw = day.getGraceUsedMinutes() + day.getLateMinutes();
            Allowance allowance = apply(employeeId, day.getAttendanceDate(), raw);

            if (allowance.lateMinutes() >= day.getLateMinutes()) {
                continue;
            }

            refunded += day.getLateMinutes() - allowance.lateMinutes();
            day.setGraceUsedMinutes(allowance.graceUsedMinutes());
            day.setLateMinutes(allowance.lateMinutes());

            // Flushed, not merely saved: the next day's allowance is read back
            // out of this same table, and an unflushed change would be spent
            // twice.
            attendanceRepository.saveAndFlush(day);
        }

        if (refunded > 0) {
            log.info("Refunded {} late minute(s) to employee {} across {} after {} was re-settled",
                    refunded, employeeId, YearMonth.from(date), date);
        }
        return refunded;
    }

    /** Minutes still available to this employee for the month containing {@code date}. */
    @Transactional(readOnly = true)
    public int remainingFor(Long employeeId, LocalDate date) {
        LocalDate monthStart = monthStartNotBeforeTracking(date);
        Integer spent = attendanceRepository.sumGraceUsedInMonth(
                employeeId, monthStart, date.withDayOfMonth(1).plusMonths(1).minusDays(1));
        return Math.max(0, monthlyGraceMinutes() - (spent == null ? 0 : spent));
    }

    /**
     * The first day of {@code date}'s month, or go-live if that is later.
     *
     * <p>In the month the system went live the pool runs from go-live to month
     * end, not from the 1st — so nothing recorded before anybody was using it
     * can eat into the allowance.
     */
    private LocalDate monthStartNotBeforeTracking(LocalDate date) {
        LocalDate monthStart = date.withDayOfMonth(1);
        LocalDate tracking = calendarService.trackingStartDate();
        return tracking != null && tracking.isAfter(monthStart) ? tracking : monthStart;
    }

    /**
     * The configured allowance.
     *
     * <p>An unreadable value falls back to the default rather than throwing: a
     * typo in a settings row should not stop people punching in, and the log
     * names the row.
     */
    public int monthlyGraceMinutes() {
        return companySettingRepository.findBySettingKey(SETTING_KEY)
                .map(CompanySetting::getSettingValue)
                .map(value -> {
                    try {
                        return Integer.parseInt(value.trim());
                    } catch (NumberFormatException e) {
                        log.warn("{} is not a number: '{}'. Using {} instead.",
                                SETTING_KEY, value, DEFAULT_MONTHLY_GRACE);
                        return DEFAULT_MONTHLY_GRACE;
                    }
                })
                .orElse(DEFAULT_MONTHLY_GRACE);
    }
}
