package com.company.attendance.dto.response.leave;

import java.math.BigDecimal;

public record LeaveTypeResponse(
        Long id,
        String code,
        String name,
        String description,
        boolean paid,
        boolean allowHalfDay,
        boolean requiresAttachment,
        Short attachmentRequiredAfterDays,
        int minNoticeDays,
        Short maxConsecutiveDays,
        boolean exemptFromNotice,
        boolean allowBackdated,
        /** The earliest date this type may be applied for, today or a month start. */
        java.time.LocalDate earliestApplicableDate,
        String applicableGender,
        /** Whether holidays inside the range are charged. Shown so the count is explainable. */
        boolean countsHolidaysWeeklyOffs,
        boolean allowNegativeBalance,
        /** Whether a request may exceed the balance, the excess being loss of pay. */
        boolean allowUnpaidOverflow,
        BigDecimal hrApprovalThresholdDays,
        boolean active
) {
}
