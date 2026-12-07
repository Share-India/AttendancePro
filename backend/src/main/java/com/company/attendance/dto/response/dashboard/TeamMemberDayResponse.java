package com.company.attendance.dto.response.dashboard;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

/** Where one person stands on one day. The roster is a list of these. */
public record TeamMemberDayResponse(
        Long employeeId,
        String employeeCode,
        String employeeName,
        String departmentName,
        String designationName,
        String officeName,

        LocalDate date,
        /** See DayState — the reason someone is away is part of the answer. */
        String dayState,

        String shiftName,
        LocalTime shiftStartTime,
        LocalTime shiftEndTime,

        Instant punchInTime,
        Instant punchOutTime,
        Integer workingMinutes,
        Integer lateMinutes,
        String workMode,
        String attendanceStatus,

        /** Set when the day is ON_LEAVE, so the manager sees which leave. */
        String leaveTypeName,
        String leaveDayPortion,

        /**
         * The whole leave this day belongs to, not just this day.
         *
         * <p>A roster row answers "where is this person today", and for
         * somebody on leave the manager's actual next question is when they
         * are back. That used to mean opening the leave module. These three
         * come from the request the day was approved under, so a single day
         * in the middle of a week off still reports the week.
         */
        LocalDate leaveFromDate,
        LocalDate leaveToDate,
        java.math.BigDecimal leaveTotalDays
) {
}
