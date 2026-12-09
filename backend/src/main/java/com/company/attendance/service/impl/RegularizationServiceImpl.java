package com.company.attendance.service.impl;

import com.company.attendance.audit.AuditLogService;
import com.company.attendance.dto.request.request.RegularizationApplyRequest;
import com.company.attendance.dto.request.request.RequestDecisionRequest;
import com.company.attendance.dto.response.PageResponse;
import com.company.attendance.dto.response.request.RegularizationResponse;
import com.company.attendance.entity.Attendance;
import com.company.attendance.entity.AttendancePolicy;
import com.company.attendance.entity.AttendancePunchEvent;
import com.company.attendance.entity.AttendanceRegularization;
import com.company.attendance.entity.Employee;
import com.company.attendance.entity.RegularizationApproval;
import com.company.attendance.entity.Shift;
import com.company.attendance.event.RequestEventPublisher;
import com.company.attendance.enums.AccessScope;
import com.company.attendance.enums.ApprovalAction;
import com.company.attendance.enums.AttendanceSource;
import com.company.attendance.enums.AuditAction;
import com.company.attendance.enums.DayType;
import com.company.attendance.enums.ErrorCode;
import com.company.attendance.enums.PunchEventType;
import com.company.attendance.enums.RegularizationReason;
import com.company.attendance.enums.RequestStatus;
import com.company.attendance.enums.WorkMode;
import com.company.attendance.exception.BusinessException;
import com.company.attendance.repository.AttendanceBreakRepository;
import com.company.attendance.repository.AttendancePunchEventRepository;
import com.company.attendance.repository.AttendanceRegularizationRepository;
import com.company.attendance.repository.AttendanceRepository;
import com.company.attendance.repository.EmployeeRepository;
import com.company.attendance.repository.EmployeeShiftRepository;
import com.company.attendance.service.ShiftResolutionService;
import com.company.attendance.repository.RegularizationApprovalRepository;
import com.company.attendance.security.AccessScopeResolver;
import com.company.attendance.security.UserPrincipal;
import com.company.attendance.service.AttendanceCalculationService;
import com.company.attendance.service.EarlyExitAllowanceService;
import com.company.attendance.service.MonthlyGraceService;
import com.company.attendance.service.CalendarService;
import com.company.attendance.service.PolicyResolutionService;
import com.company.attendance.service.RegularizationService;
import com.company.attendance.service.RequestApproverResolver;
import com.company.attendance.util.DateTimeUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import com.company.attendance.util.DisplayDates;

/**
 * Attendance correction.
 *
 * <p>This is the only path that rewrites an attendance record, so it is
 * deliberately the most conservative one in the system: a frozen before-image
 * on the request, the original punch events left untouched in their append-only
 * log, a synthetic event recording that a correction happened, and an audit row
 * carrying both states.
 */
@Service
public class RegularizationServiceImpl implements RegularizationService {

    private static final Logger log = LoggerFactory.getLogger(RegularizationServiceImpl.class);

    /** Times are quoted back in the employee's own clock, which is the one they typed in. */
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    private static final String PERM_APPROVE_L2 = "REGULARIZATION_APPROVE_L2";
    private static final String PERM_VIEW_ALL = "ATTENDANCE_VIEW_ALL";
    private static final String PERM_VIEW_TEAM = "ATTENDANCE_VIEW_TEAM";

    private final AttendanceRegularizationRepository regularizationRepository;
    private final RegularizationApprovalRepository approvalRepository;
    private final AttendanceRepository attendanceRepository;
    private final AttendancePunchEventRepository punchEventRepository;
    private final AttendanceBreakRepository breakRepository;
    private final EmployeeRepository employeeRepository;
    private final EmployeeShiftRepository employeeShiftRepository;
    private final ShiftResolutionService shiftResolutionService;
    private final PolicyResolutionService policyResolutionService;
    private final CalendarService calendarService;
    private final AttendanceCalculationService calculationService;
    private final MonthlyGraceService monthlyGraceService;
    private final EarlyExitAllowanceService earlyExitAllowanceService;
    private final RequestApproverResolver approverResolver;
    private final AccessScopeResolver accessScopeResolver;
    private final AuditLogService auditLogService;
    private final RequestEventPublisher eventPublisher;

    public RegularizationServiceImpl(AttendanceRegularizationRepository regularizationRepository,
                                     RegularizationApprovalRepository approvalRepository,
                                     AttendanceRepository attendanceRepository,
                                     AttendancePunchEventRepository punchEventRepository,
                                     AttendanceBreakRepository breakRepository,
                                     EmployeeRepository employeeRepository,
                                     EmployeeShiftRepository employeeShiftRepository,
                                 ShiftResolutionService shiftResolutionService,
                                     PolicyResolutionService policyResolutionService,
                                     CalendarService calendarService,
                                     AttendanceCalculationService calculationService,
                               MonthlyGraceService monthlyGraceService,
                               EarlyExitAllowanceService earlyExitAllowanceService,
                                     RequestApproverResolver approverResolver,
                                     AccessScopeResolver accessScopeResolver,
                                     AuditLogService auditLogService,
                                        RequestEventPublisher eventPublisher) {
        this.regularizationRepository = regularizationRepository;
        this.approvalRepository = approvalRepository;
        this.attendanceRepository = attendanceRepository;
        this.punchEventRepository = punchEventRepository;
        this.breakRepository = breakRepository;
        this.employeeRepository = employeeRepository;
        this.employeeShiftRepository = employeeShiftRepository;
        this.shiftResolutionService = shiftResolutionService;
        this.policyResolutionService = policyResolutionService;
        this.calendarService = calendarService;
        this.calculationService = calculationService;
        this.monthlyGraceService = monthlyGraceService;
        this.earlyExitAllowanceService = earlyExitAllowanceService;
        this.approverResolver = approverResolver;
        this.accessScopeResolver = accessScopeResolver;
        this.auditLogService = auditLogService;
        this.eventPublisher = eventPublisher;
    }

    // -----------------------------------------------------------------
    // Apply
    // -----------------------------------------------------------------

    @Override
    @Transactional
    public RegularizationResponse apply(UserPrincipal principal, RegularizationApplyRequest request) {
        Employee employee = requireEmployee(principal);
        LocalDate date = request.attendanceDate();

        AttendancePolicy policy = policyResolutionService.resolveAttendancePolicy(employee, date);
        RegularizationReason reasonType = parseReason(request.reasonType());

        validateWindow(date, policy);
        validateMonthlyCap(employee, date, policy);

        regularizationRepository.findPendingForDate(employee.getId(), date).ifPresent(existing -> {
            throw new BusinessException(ErrorCode.DUPLICATE_REGULARIZATION,
                    "You already have a request awaiting a decision for " + DisplayDates.of(date)
                            + " (" + existing.getRequestNumber() + ").");
        });

        Optional<Attendance> existing = attendanceRepository
                .findByEmployeeIdAndAttendanceDate(employee.getId(), date);

        existing.filter(Attendance::isLocked).ifPresent(locked -> {
            throw new BusinessException(ErrorCode.POLICY_VIOLATION,
                    "That day has been locked for payroll and can no longer be corrected. Contact HR.");
        });

        validateRequestedTimes(request, reasonType, existing, DateTimeUtils.zoneOf(employee));

        AttendanceRegularization regularization = new AttendanceRegularization();
        regularization.setRequestNumber(nextRequestNumber(date));
        regularization.setEmployee(employee);
        regularization.setAttendanceDate(date);
        regularization.setAttendance(existing.orElse(null));
        regularization.setReasonType(reasonType);
        regularization.setRequestedPunchInTime(request.requestedPunchInTime());
        regularization.setRequestedPunchOutTime(request.requestedPunchOutTime());
        regularization.setRequestedWorkMode(parseWorkMode(request.requestedWorkMode()));
        regularization.setReason(request.reason().trim());
        regularization.setAttachmentUrl(blankToNull(request.attachmentUrl()));

        // Freeze the before-image now. Deriving it at approval time would read
        // a row the approval itself is about to overwrite.
        existing.ifPresent(attendance -> {
            regularization.setOriginalPunchInTime(attendance.getPunchInTime());
            regularization.setOriginalPunchOutTime(attendance.getPunchOutTime());
            regularization.setOriginalWorkingMinutes(attendance.getWorkingMinutes());
            regularization.setOriginalStatus(attendance.getAttendanceStatus());
        });

        AttendanceRegularization saved = regularizationRepository.save(regularization);

        RegularizationApproval level = new RegularizationApproval();
        level.setRegularization(saved);
        level.setLevel((short) 1);
        level.setApproverRole("MANAGER");

        Optional<Employee> approver = approverResolver.resolveApprover(employee, date);
        if (approver.isPresent()) {
            level.setApproverEmployeeId(approver.get().getId());
            saved.setCurrentApproverEmployeeId(approver.get().getId());
        } else {
            level.setComments("No approver could be resolved");
            log.warn("Regularization {} has no approver", saved.getRequestNumber());
        }
        approvalRepository.save(level);
        regularizationRepository.save(saved);

        auditLogService.record(AuditAction.CREATE, "AttendanceRegularization", saved.getId(),
                "Requested correction for " + DisplayDates.of(date) + " (" + reasonType + ")",
                null, Map.of("requestNumber", saved.getRequestNumber(), "date", date.toString()));

        RegularizationResponse response = toResponse(saved, principal);
        eventPublisher.regularizationRequested(response);
        return response;
    }

    // -----------------------------------------------------------------
    // Approve — the only path that rewrites attendance
    // -----------------------------------------------------------------

    @Override
    @Transactional
    public RegularizationResponse approve(UserPrincipal principal, Long id, RequestDecisionRequest decision) {
        AttendanceRegularization regularization = requirePending(id);
        assertCanAct(principal, regularization);

        Employee employee = regularization.getEmployee();
        LocalDate date = regularization.getAttendanceDate();
        ZoneId zone = DateTimeUtils.zoneOf(employee);

        Shift shift = shiftResolutionService.resolve(employee, date)
                .orElseThrow(() -> new BusinessException(ErrorCode.NO_SHIFT_ASSIGNED,
                        "No shift was assigned on " + DisplayDates.of(date)
                                + ", so the day cannot be recomputed."));

        AttendancePolicy policy = policyResolutionService.resolveAttendancePolicy(employee, date);
        DayType dayType = calendarService.resolveDayType(employee, date);

        Attendance attendance = attendanceRepository
                .findByEmployeeIdAndAttendanceDate(employee.getId(), date)
                .orElseGet(() -> {
                    Attendance created = new Attendance();
                    created.setEmployee(employee);
                    created.setAttendanceDate(date);
                    return created;
                });

        if (attendance.isLocked()) {
            throw new BusinessException(ErrorCode.POLICY_VIOLATION,
                    "That day has been locked for payroll and can no longer be corrected.");
        }

        Map<String, Object> before = snapshot(attendance);

        // Requested times win where given; anything omitted keeps what was there.
        Instant punchIn = regularization.getRequestedPunchInTime() != null
                ? regularization.getRequestedPunchInTime()
                : attendance.getPunchInTime();
        Instant punchOut = regularization.getRequestedPunchOutTime() != null
                ? regularization.getRequestedPunchOutTime()
                : attendance.getPunchOutTime();

        WorkMode workMode = regularization.getRequestedWorkMode() != null
                ? regularization.getRequestedWorkMode()
                : attendance.getWorkMode();

        // Checked again here, and not only at apply time, for two reasons: the
        // day can move between the two -- a late device punch landing after the
        // request was raised -- and every correction filed before this guard
        // existed is still sitting in the queue unvalidated. An approval that
        // writes an inverted pair produces a day with zero working minutes,
        // which reads as ABSENT on the calendar and costs a day's pay on the
        // salary sheet. Refusing is the only honest outcome: the approver is
        // told what the day would become, and the employee re-raises it.
        if (punchIn == null && punchOut != null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "That day has no punch-in, so a punch-out on its own cannot be applied to it. "
                            + "Reject this and ask for a punch-in time as well.");
        }
        if (punchIn != null && punchOut != null && !punchOut.isAfter(punchIn)) {
            throw new BusinessException(ErrorCode.INVALID_DATE_RANGE,
                    "Approving this would set the punch-out to " + localTime(punchOut, zone)
                            + " against a punch-in of " + localTime(punchIn, zone)
                            + ", leaving the day with no working time at all and marking it absent. "
                            + "Reject it and ask for the right times -- am and pm are the usual cause.");
        }

        attendance.setShift(shift);
        attendance.setPunchInTime(punchIn);
        attendance.setPunchOutTime(punchOut);
        attendance.setWorkMode(workMode);
        attendance.setSource(AttendanceSource.REGULARIZATION);
        attendance.setRegularized(true);
        attendance.setRemarks("Regularized " + regularization.getRequestNumber());

        if (punchIn != null && punchOut != null) {
            int deductibleBreaks = attendance.getId() != null
                    ? breakRepository.sumDeductibleMinutes(attendance.getId()) : 0;
            int totalBreaks = attendance.getId() != null
                    ? breakRepository.sumAllMinutes(attendance.getId()) : 0;

            var calculation = calculationService.calculateDay(
                    punchIn, punchOut, deductibleBreaks, totalBreaks,
                    date, zone, shift, policy, dayType, workMode);

            attendance.setWorkingMinutes(calculation.workingMinutes());
            attendance.setBreakMinutes(calculation.breakMinutes());
            monthlyGraceService.applyTo(attendance, calculation.lateMinutes());
            earlyExitAllowanceService.applyTo(attendance, calculation.rawEarlyExitMinutes(),
                shift, policy);
            attendance.setOvertimeMinutes(calculation.overtimeMinutes());
            attendance.setAttendanceStatus(calculation.status());
        } else if (punchIn != null) {
            // Half a correction: the day is open again rather than settled.
            monthlyGraceService.applyTo(attendance,
                    calculationService.calculateLateMinutes(punchIn, date, zone, shift, policy));
            attendance.setAttendanceStatus(com.company.attendance.enums.AttendanceStatus.MISSING_PUNCH_OUT);
        }

        Attendance savedAttendance = attendanceRepository.save(attendance);

        // The correction may have handed minutes back to the month's grace
        // pool -- a 12:36 punch-in corrected to 10:10 releases most of what it
        // drew. Days later in the month that were charged only because the
        // pool was empty get them back.
        monthlyGraceService.refundRestOfMonth(employee.getId(), date, zone);

        // The original punch events are untouched. This one records that a
        // correction happened, so the log still explains the summary.
        recordCorrectionEvent(savedAttendance, employee, regularization);

        regularization.setAttendance(savedAttendance);
        regularization.setStatus(RequestStatus.APPROVED);
        regularization.setDecidedAt(Instant.now());
        regularization.setCurrentApproverEmployeeId(null);
        regularizationRepository.save(regularization);

        RegularizationApproval level = currentLevel(regularization);
        level.setAction(ApprovalAction.APPROVED);
        level.setApproverEmployeeId(principal.getEmployeeId());
        level.setComments(blankToNull(decision != null ? decision.comments() : null));
        level.setActedAt(Instant.now());
        approvalRepository.save(level);

        auditLogService.record(AuditAction.APPROVE, "AttendanceRegularization", regularization.getId(),
                "Approved correction of " + DisplayDates.of(date) + " for " + employee.getEmployeeCode(),
                before, snapshot(savedAttendance));

        RegularizationResponse response = toResponse(regularization, principal);
        eventPublisher.regularizationDecided(response, principal, "APPROVED", blankToNull(decision != null ? decision.comments() : null));
        return response;
    }

    @Override
    @Transactional
    public RegularizationResponse reject(UserPrincipal principal, Long id, RequestDecisionRequest decision) {
        AttendanceRegularization regularization = requirePending(id);
        assertCanAct(principal, regularization);

        String comments = decision != null ? blankToNull(decision.comments()) : null;
        if (comments == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "Give a reason for the rejection so the employee knows why.");
        }

        RegularizationApproval level = currentLevel(regularization);
        level.setAction(ApprovalAction.REJECTED);
        level.setApproverEmployeeId(principal.getEmployeeId());
        level.setComments(comments);
        level.setActedAt(Instant.now());
        approvalRepository.save(level);

        regularization.setStatus(RequestStatus.REJECTED);
        regularization.setDecidedAt(Instant.now());
        regularization.setCurrentApproverEmployeeId(null);
        regularizationRepository.save(regularization);

        auditLogService.record(AuditAction.REJECT, "AttendanceRegularization", regularization.getId(),
                "Rejected correction of " + regularization.getAttendanceDate() + ": " + comments);

        RegularizationResponse response = toResponse(regularization, principal);
        eventPublisher.regularizationDecided(response, principal, "REJECTED", comments);
        return response;
    }

    @Override
    @Transactional
    public RegularizationResponse withdraw(UserPrincipal principal, Long id, String reason) {
        AttendanceRegularization regularization = regularizationRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Regularization request not found"));

        if (!regularization.getEmployee().getId().equals(principal.getEmployeeId())) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "That is not your request.");
        }
        if (regularization.getStatus() != RequestStatus.PENDING) {
            throw new BusinessException(ErrorCode.POLICY_VIOLATION,
                    "Only a request still awaiting a decision can be withdrawn.");
        }

        regularization.setStatus(RequestStatus.WITHDRAWN);
        regularization.setDecidedAt(Instant.now());
        regularization.setCurrentApproverEmployeeId(null);
        regularization.setCancellationReason(blankToNull(reason));
        regularizationRepository.save(regularization);

        auditLogService.record(AuditAction.CANCEL, "AttendanceRegularization", regularization.getId(),
                "Withdrew " + regularization.getRequestNumber());

        RegularizationResponse response = toResponse(regularization, principal);
        eventPublisher.regularizationDecided(response, principal, "WITHDRAWN", reason);
        return response;
    }

    // -----------------------------------------------------------------
    // Reads
    // -----------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public PageResponse<RegularizationResponse> getMyRequests(UserPrincipal principal, String status,
                                                               Pageable pageable) {
        Employee employee = requireEmployee(principal);

        Page<AttendanceRegularization> page = (status == null || status.isBlank())
                ? regularizationRepository.findByEmployeeIdOrderByAppliedAtDesc(employee.getId(), pageable)
                : regularizationRepository.findByEmployeeIdAndStatusOrderByAppliedAtDesc(
                        employee.getId(), parseStatus(status), pageable);

        return PageResponse.of(page, request -> toResponse(request, principal));
    }

    @Override
    @Transactional(readOnly = true)
    public RegularizationResponse getById(UserPrincipal principal, Long id) {
        AttendanceRegularization regularization = regularizationRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Regularization request not found"));

        if (!regularization.getEmployee().getId().equals(principal.getEmployeeId())) {
            AccessScope scope = accessScopeResolver.resolve(principal, PERM_VIEW_ALL, PERM_VIEW_TEAM);
            accessScopeResolver.assertCanAccess(principal, scope, regularization.getEmployee().getId());
        }
        return toResponse(regularization, principal);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<RegularizationResponse> getPendingApprovals(UserPrincipal principal, Pageable pageable) {
        if (principal.getEmployeeId() == null) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED,
                    "This account is not linked to an employee record, so it has no approval inbox.");
        }
        // Same as the decision path: an L2 approver may act on any correction,
        // so unrouted ones surface here rather than sitting in no inbox.
        boolean canActOnAny = principal.hasPermission(PERM_APPROVE_L2);

        Page<AttendanceRegularization> page = regularizationRepository.findPendingForApprover(
                principal.getEmployeeId(),
                approverResolver.subordinateIdsOf(principal.getEmployeeId(), LocalDate.now()),
                canActOnAny,
                pageable);
        return PageResponse.of(page, request -> toResponse(request, principal));
    }

    // -----------------------------------------------------------------
    // Validation
    // -----------------------------------------------------------------

    /**
     * Corrections have a window. Without one, a year-old day could be rewritten
     * long after payroll closed on it.
     */
    private String localTime(Instant instant, ZoneId zone) {
        return CLOCK.format(instant.atZone(zone));
    }

    private void validateWindow(LocalDate date, AttendancePolicy policy) {
        LocalDate today = LocalDate.now();

        if (date.isAfter(today)) {
            throw new BusinessException(ErrorCode.INVALID_DATE_RANGE,
                    "You cannot correct a day that has not happened yet.");
        }

        long age = ChronoUnit.DAYS.between(date, today);
        if (age > policy.getRegularizationWindowDays()) {
            throw new BusinessException(ErrorCode.POLICY_VIOLATION,
                    "Corrections can be raised within " + policy.getRegularizationWindowDays()
                            + " day(s). " + DisplayDates.of(date) + " is " + age
                            + " days ago — ask HR to adjust it.");
        }
    }

    private void validateMonthlyCap(Employee employee, LocalDate date, AttendancePolicy policy) {
        LocalDate monthStart = date.withDayOfMonth(1);
        LocalDate monthEnd = date.withDayOfMonth(date.lengthOfMonth());

        long used = regularizationRepository.countInPeriod(employee.getId(), monthStart, monthEnd);
        if (used >= policy.getMaxRegularizationsPerMonth()) {
            throw new BusinessException(ErrorCode.POLICY_VIOLATION,
                    "You have used all " + policy.getMaxRegularizationsPerMonth()
                            + " corrections allowed for " + date.getMonth() + ".");
        }
    }

    /**
     * Checks the request actually changes something, and that the times make
     * sense together.
     */
    /**
     * The times a correction asks for, checked against the day they land on.
     *
     * <p><strong>The pair is the effective one, not the requested one.</strong>
     * A forgotten punch-out sends a punch-out and nothing else, so comparing
     * only the two values on the request compares one value with null and
     * passes. The punch-in it has to be after is the one already on the
     * attendance row, and that is what this reads.
     *
     * <p>Getting this wrong is not theoretical. Six corrections were filed and
     * approved in November with an evening punch-out entered as morning — the
     * browser's clock renders am/pm on an Indian locale and 7:15 pm was picked
     * as 07:15. The resulting pair put the punch-out hours before the
     * punch-in, {@code calculateWorkingMinutes} floored the negative span at
     * zero, and zero minutes falls through every band to ABSENT. Three people
     * were marked absent for days they had worked, by a correction they raised
     * to fix the opposite problem.
     */
    private void validateRequestedTimes(RegularizationApplyRequest request,
                                        RegularizationReason reasonType,
                                        Optional<Attendance> existing,
                                        ZoneId zone) {
        Instant in = request.requestedPunchInTime();
        Instant out = request.requestedPunchOutTime();

        if (in == null && out == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "Give at least a punch-in or a punch-out time to correct.");
        }

        // What the day would hold if this were approved: the times given here,
        // and whatever is already recorded wherever nothing is given.
        Instant effectiveIn = in != null ? in
                : existing.map(Attendance::getPunchInTime).orElse(null);
        Instant effectiveOut = out != null ? out
                : existing.map(Attendance::getPunchOutTime).orElse(null);

        if (effectiveIn != null && effectiveOut != null && !effectiveOut.isAfter(effectiveIn)) {
            String inWhere = in != null ? "you have asked for" : "already recorded for that day";
            String outWhere = out != null ? "you have asked for" : "already recorded for that day";
            throw new BusinessException(ErrorCode.INVALID_DATE_RANGE,
                    "The punch-out " + outWhere + " is " + localTime(effectiveOut, zone)
                            + ", which is not after the punch-in " + inWhere + " ("
                            + localTime(effectiveIn, zone) + "). If you meant the evening, "
                            + "check am and pm on the clock before sending it.");
        }
        if (in != null && in.isAfter(Instant.now())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "A punch-in time cannot be in the future.");
        }
        if (out != null && out.isAfter(Instant.now())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "A punch-out time cannot be in the future.");
        }

        // Asking to change nothing wastes an approver's attention.
        existing.ifPresent(attendance -> {
            boolean inSame = in == null || in.equals(attendance.getPunchInTime());
            boolean outSame = out == null || out.equals(attendance.getPunchOutTime());
            if (inSame && outSame && request.requestedWorkMode() == null) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                        "Those times already match what is recorded, so there is nothing to correct.");
            }
        });

        if (reasonType == RegularizationReason.FORGOT_PUNCH_IN && in == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "A forgotten punch-in needs a punch-in time.");
        }
        if (reasonType == RegularizationReason.FORGOT_PUNCH_OUT && out == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "A forgotten punch-out needs a punch-out time.");
        }
    }

    // -----------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------

    private void recordCorrectionEvent(Attendance attendance, Employee employee,
                                       AttendanceRegularization regularization) {
        AttendancePunchEvent event = new AttendancePunchEvent();
        event.setAttendance(attendance);
        event.setEmployeeId(employee.getId());
        // The correction is logged against whichever end was actually changed.
        event.setEventType(regularization.getRequestedPunchOutTime() != null
                ? PunchEventType.PUNCH_OUT : PunchEventType.PUNCH_IN);
        event.setEventTime(regularization.getRequestedPunchOutTime() != null
                ? regularization.getRequestedPunchOutTime() : regularization.getRequestedPunchInTime());
        event.setWorkMode(attendance.getWorkMode());
        event.setSource(AttendanceSource.REGULARIZATION);
        event.setCreatedAt(Instant.now());
        punchEventRepository.save(event);
    }

    private Employee requireEmployee(UserPrincipal principal) {
        if (principal.getEmployeeId() == null) {
            throw new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND,
                    "This account is not linked to an employee record.");
        }
        return employeeRepository.findById(principal.getEmployeeId())
                .orElseThrow(() -> new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND, "Employee not found"));
    }

    private AttendanceRegularization requirePending(Long id) {
        AttendanceRegularization regularization = regularizationRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Regularization request not found"));

        if (regularization.getStatus() != RequestStatus.PENDING) {
            throw new BusinessException(ErrorCode.POLICY_VIOLATION,
                    "This request has already been "
                            + regularization.getStatus().name().toLowerCase(Locale.ROOT) + ".");
        }
        return regularization;
    }

    private void assertCanAct(UserPrincipal principal, AttendanceRegularization regularization) {
        boolean override = principal.hasPermission(PERM_APPROVE_L2);

        boolean allowed = approverResolver.canActOn(
                regularization.getEmployee().getId(),
                regularization.getCurrentApproverEmployeeId(),
                principal.getEmployeeId(),
                regularization.getAttendanceDate(),
                override);

        if (!allowed) {
            if (regularization.getEmployee().getId().equals(principal.getEmployeeId())) {
                throw new BusinessException(ErrorCode.NOT_AUTHORIZED_APPROVER,
                        "You cannot approve your own correction.");
            }
            throw new BusinessException(ErrorCode.NOT_AUTHORIZED_APPROVER,
                    "This request is not assigned to you for approval.");
        }
    }

    private RegularizationApproval currentLevel(AttendanceRegularization regularization) {
        return approvalRepository
                .findByRegularizationIdAndLevel(regularization.getId(), regularization.getCurrentLevel())
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR,
                        "The approval chain for this request is incomplete."));
    }

    private Map<String, Object> snapshot(Attendance attendance) {
        Map<String, Object> values = new HashMap<>();
        values.put("punchInTime", attendance.getPunchInTime() != null
                ? attendance.getPunchInTime().toString() : null);
        values.put("punchOutTime", attendance.getPunchOutTime() != null
                ? attendance.getPunchOutTime().toString() : null);
        values.put("workingMinutes", attendance.getWorkingMinutes());
        values.put("status", attendance.getAttendanceStatus() != null
                ? attendance.getAttendanceStatus().name() : null);
        return values;
    }

    private RegularizationReason parseReason(String value) {
        try {
            return RegularizationReason.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "Reason type must be one of FORGOT_PUNCH_IN, FORGOT_PUNCH_OUT, WRONG_PUNCH, "
                            + "TECHNICAL_ISSUE, CLIENT_LOCATION, WORK_FROM_HOME or OTHER.");
        }
    }

    private WorkMode parseWorkMode(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return WorkMode.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "Work mode must be OFFICE, WFH, FIELD or CLIENT_SITE.");
        }
    }

    private RequestStatus parseStatus(String value) {
        try {
            return RequestStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "Status must be PENDING, APPROVED, REJECTED, WITHDRAWN or CANCELLED.");
        }
    }

    private String nextRequestNumber(LocalDate date) {
        return String.format("RG-%d-%06d", date.getYear(), regularizationRepository.count() + 1);
    }

    private String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private RegularizationResponse toResponse(AttendanceRegularization regularization,
                                              UserPrincipal principal) {
        Employee employee = regularization.getEmployee();

        List<RegularizationResponse.ApprovalStep> approvals = approvalRepository
                .findByRegularizationIdOrderByLevelAsc(regularization.getId()).stream()
                .map(step -> new RegularizationResponse.ApprovalStep(
                        step.getLevel(),
                        step.getApproverEmployeeId(),
                        nameOf(step.getApproverEmployeeId()),
                        step.getApproverRole(),
                        step.getAction().name(),
                        step.getComments(),
                        step.getActedAt()))
                .toList();

        boolean own = employee.getId().equals(principal.getEmployeeId());

        return new RegularizationResponse(
                regularization.getId(),
                regularization.getRequestNumber(),
                employee.getId(),
                employee.getEmployeeCode(),
                employee.getFullName(),
                regularization.getAttendanceDate(),
                regularization.getAttendanceDate().getDayOfWeek().name(),
                regularization.getReasonType().name(),
                regularization.getReason(),
                regularization.getAttachmentUrl(),
                regularization.getRequestedPunchInTime(),
                regularization.getRequestedPunchOutTime(),
                regularization.getRequestedWorkMode() != null
                        ? regularization.getRequestedWorkMode().name() : null,
                regularization.getOriginalPunchInTime(),
                regularization.getOriginalPunchOutTime(),
                regularization.getOriginalWorkingMinutes(),
                regularization.getOriginalStatus() != null
                        ? regularization.getOriginalStatus().name() : null,
                regularization.isCreatingMissingDay(),
                regularization.getStatus().name(),
                regularization.getCurrentLevel(),
                regularization.getCurrentApproverEmployeeId(),
                nameOf(regularization.getCurrentApproverEmployeeId()),
                regularization.getAppliedAt(),
                regularization.getDecidedAt(),
                regularization.getCancellationReason(),
                own && regularization.getStatus() == RequestStatus.PENDING,
                approvals);
    }

    private String nameOf(Long employeeId) {
        if (employeeId == null) {
            return null;
        }
        return employeeRepository.findById(employeeId).map(Employee::getFullName).orElse(null);
    }
}
