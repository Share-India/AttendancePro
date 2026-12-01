package com.company.attendance.service;

import com.company.attendance.entity.AttendancePolicy;
import com.company.attendance.entity.Shift;
import com.company.attendance.enums.AttendanceStatus;
import com.company.attendance.enums.DayType;
import com.company.attendance.enums.WorkMode;
import com.company.attendance.util.DateTimeUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Turns punch times into minutes and a status.
 *
 * <p>Every threshold arrives as an argument; nothing is read from a constant.
 * The shift's own values win where it defines them, because a night shift and a
 * general shift legitimately disagree about what a full day is; the policy is
 * the fallback.
 *
 * <p>Deliberately free of repository and clock access so the arithmetic can be
 * tested exhaustively without a database.
 */
@Service
public class AttendanceCalculationService {

    private static final Logger log = LoggerFactory.getLogger(AttendanceCalculationService.class);

    /**
     * The computed shape of one day.
     */
    public record DayCalculation(
            int workingMinutes,
            int breakMinutes,
            int lateMinutes,
            /** Before any grace: {@link EarlyExitAllowanceService} decides what is forgiven. */
            int rawEarlyExitMinutes,
            int overtimeMinutes,
            AttendanceStatus status
    ) {
    }

    /**
     * Minutes late, measured against the shift start plus its grace period.
     *
     * <p>Grace is forgiveness, not a shifted start: arriving 7 minutes into a
     * 15-minute grace is 0 late, and arriving at 22 minutes is 7 late, not 22.
     */
    public int calculateLateMinutes(Instant punchInTime, LocalDate businessDate, ZoneId zone,
                                    Shift shift, AttendancePolicy policy) {
        if (punchInTime == null || shift == null) {
            return 0;
        }
        int graceMinutes = shift.getGracePeriodMinutes() > 0
                ? shift.getGracePeriodMinutes()
                : policy.getGracePeriodMinutes();

        Instant graceEnds = DateTimeUtils.shiftStartInstant(businessDate, zone, shift)
                .plusSeconds(graceMinutes * 60L);

        return DateTimeUtils.minutesBetween(graceEnds, punchInTime);
    }

    /** Minutes left early, measured against the shift end minus its grace. */
    /**
     * Minutes between the punch-out and the end of the shift, before any
     * grace.
     *
     * <p>Raw on purpose. Grace is no longer a property of the day: it is an
     * allowance of two departures a month, and only
     * {@link EarlyExitAllowanceService} knows how many of them are left. A
     * figure with the grace already subtracted cannot be told apart from a
     * day nobody left early on, so the allowance would have nothing to
     * decide about.
     */
    public int calculateRawEarlyExitMinutes(Instant punchOutTime, LocalDate businessDate,
                                            ZoneId zone, Shift shift) {
        if (punchOutTime == null || shift == null) {
            return 0;
        }
        return DateTimeUtils.minutesBetween(punchOutTime,
                DateTimeUtils.shiftEndInstant(businessDate, zone, shift));
    }

    /**
     * Working minutes: gross elapsed time less the breaks that are deductible.
     *
     * <p>A paid break still counts as working time, which is why the caller
     * passes only the deductible total rather than every break.
     */
    public int calculateWorkingMinutes(Instant punchInTime, Instant punchOutTime, int deductibleBreakMinutes) {
        if (punchInTime == null || punchOutTime == null) {
            return 0;
        }
        if (punchOutTime.isBefore(punchInTime)) {
            // Tested on the instants, not on the result: minutesBetween already
            // returns 0 for an inverted pair, so by the time it has an answer
            // the inversion is indistinguishable from a day somebody punched
            // out the same minute they punched in. Zero minutes falls through
            // every band in determineStatus to ABSENT, which is how six
            // corrections in November turned worked days into lost pay.
            // Callers are supposed to refuse the pair before it gets here.
            log.warn("Punch-out {} is before punch-in {}: the day is being valued at zero minutes.",
                    punchOutTime, punchInTime);
        }
        int gross = DateTimeUtils.minutesBetween(punchInTime, punchOutTime);
        return Math.max(0, gross - Math.max(0, deductibleBreakMinutes));
    }

    /**
     * Overtime beyond the shift's standard working time.
     *
     * <p>Returned unapproved and uncapped; the overtime policy decides the
     * minimum that counts and the daily ceiling.
     */
    public int calculateOvertimeMinutes(int workingMinutes, Shift shift) {
        if (shift == null) {
            return 0;
        }
        return Math.max(0, workingMinutes - shift.getStandardWorkMinutes());
    }

    /**
     * The settled status for a completed day.
     *
     * <p>A day that is a holiday or weekly off keeps that identity even when
     * someone worked it — the hours still count, and overtime policy decides
     * what they are worth, but the day is not converted into an ordinary
     * present day.
     */
    public AttendanceStatus determineStatus(int workingMinutes,
                                            DayType dayType,
                                            WorkMode workMode,
                                            Shift shift,
                                            AttendancePolicy policy) {

        int fullDay = shift != null && shift.getFullDayMinutes() > 0
                ? shift.getFullDayMinutes() : policy.getFullDayMinutes();
        int shortDay = shift != null && shift.getShortDayMinutes() > 0
                ? shift.getShortDayMinutes() : policy.getShortDayMinutes();
        int halfDay = shift != null && shift.getHalfDayMinutes() > 0
                ? shift.getHalfDayMinutes() : policy.getHalfDayMinutes();
        int minimum = shift != null && shift.getMinAttendanceMinutes() > 0
                ? shift.getMinAttendanceMinutes() : policy.getMinAttendanceMinutes();

        if (dayType == DayType.HOLIDAY) {
            return AttendanceStatus.HOLIDAY;
        }
        if (dayType == DayType.WEEKLY_OFF) {
            return AttendanceStatus.WEEKLY_OFF;
        }

        if (workingMinutes >= fullDay) {
            return workMode == WorkMode.WFH ? AttendanceStatus.WFH : AttendanceStatus.PRESENT;
        }
        // Short of a full day, but not by much. Paid in full and flagged, so
        // that twenty minutes costs a conversation rather than half a day's
        // pay -- which is the only other thing this could have been called.
        if (workingMinutes >= shortDay) {
            return AttendanceStatus.SHORT_DAY;
        }
        if (workingMinutes >= halfDay) {
            return AttendanceStatus.HALF_DAY;
        }
        if (workingMinutes >= minimum) {
            return AttendanceStatus.INSUFFICIENT_HOURS;
        }
        return AttendanceStatus.ABSENT;
    }

    /**
     * Computes the whole day at once. Used at punch-out and whenever a day is
     * recomputed after a correction.
     */
    public DayCalculation calculateDay(Instant punchInTime,
                                       Instant punchOutTime,
                                       int deductibleBreakMinutes,
                                       int totalBreakMinutes,
                                       LocalDate businessDate,
                                       ZoneId zone,
                                       Shift shift,
                                       AttendancePolicy policy,
                                       DayType dayType,
                                       WorkMode workMode) {

        int workingMinutes = calculateWorkingMinutes(punchInTime, punchOutTime, deductibleBreakMinutes);
        int lateMinutes = calculateLateMinutes(punchInTime, businessDate, zone, shift, policy);
        int rawEarlyExitMinutes = calculateRawEarlyExitMinutes(punchOutTime, businessDate, zone, shift);
        int overtimeMinutes = calculateOvertimeMinutes(workingMinutes, shift);
        AttendanceStatus status = determineStatus(workingMinutes, dayType, workMode, shift, policy);

        return new DayCalculation(
                workingMinutes, totalBreakMinutes, lateMinutes, rawEarlyExitMinutes, overtimeMinutes, status);
    }
}
