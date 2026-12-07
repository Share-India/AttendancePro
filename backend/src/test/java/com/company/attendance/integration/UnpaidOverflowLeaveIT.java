package com.company.attendance.integration;

import com.company.attendance.dto.request.leave.LeaveApplyRequest;
import com.company.attendance.dto.response.leave.LeaveRequestResponse;
import com.company.attendance.entity.Employee;
import com.company.attendance.entity.LeaveBalance;
import com.company.attendance.entity.LeaveType;
import com.company.attendance.entity.Office;
import com.company.attendance.enums.EmploymentType;
import com.company.attendance.exception.BusinessException;
import com.company.attendance.repository.EmployeeRepository;
import com.company.attendance.repository.LeaveBalanceRepository;
import com.company.attendance.repository.LeaveTypeRepository;
import com.company.attendance.repository.OfficeRepository;
import com.company.attendance.security.UserPrincipal;
import com.company.attendance.service.LeaveService;
import com.company.attendance.support.DatabaseCleaner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Applying for more leave than the balance holds.
 *
 * <p>Three days in hand and five days applied for: three come off the balance
 * and two are loss of pay. The alternative the employee had before was to
 * apply for three and simply not turn up for the other two — which costs them
 * exactly the same under V32's rules, with nobody's approval and no record of
 * why they were away.
 *
 * <p><strong>Not a negative balance.</strong> {@code allow_negative_balance}
 * already existed and means something different: it lets the balance go to -2,
 * which next month's accrual quietly repays, so the days end up paid after
 * all. The tests below pin the distinction, because getting it wrong would
 * have the ledger claim the company owes the employee two days at the moment
 * they were docked for them.
 */
@SpringBootTest
@ActiveProfiles("test")
class UnpaidOverflowLeaveIT {

    @Autowired LeaveService leaveService;
    @Autowired EmployeeRepository employeeRepository;
    @Autowired OfficeRepository officeRepository;
    @Autowired LeaveTypeRepository leaveTypeRepository;
    @Autowired LeaveBalanceRepository leaveBalanceRepository;
    @Autowired DatabaseCleaner databaseCleaner;
    @Autowired com.company.attendance.service.LeaveBalanceService leaveBalanceService;

    private Employee employee;
    private LeaveType paidLeave;
    private UserPrincipal principal;

    /** A Monday far enough out that notice is never the reason something fails. */
    private LocalDate monday;

    /**
     * The leave year {@link #monday} falls in.
     *
     * <p>Derived, not written down. This was the literal 2026 for as long as
     * "three weeks out, then the Monday after" landed in 2026, and the suite
     * was green every one of those days. On 7 December it resolved to
     * 4 January, the balance seeded against 2026 was not the balance the
     * service looked up, and five tests reported every day of the leave as
     * unpaid -- which is what a real employee would have been told.
     */
    private short leaveYear;

    @BeforeEach
    void seed() {
        databaseCleaner.clean();

        monday = LocalDate.now().plusWeeks(3).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        // Resolved the way the service resolves it, from the date the leave
        // starts -- so the fixture follows the company's year-start setting
        // rather than assuming a calendar year.
        leaveYear = leaveBalanceService.resolveLeaveYear(monday);

        Office office = new Office();
        office.setCode("HO");
        office.setName("Head Office");
        office.setTimezone("Asia/Kolkata");
        office = officeRepository.save(office);

        employee = new Employee();
        employee.setEmployeeCode("EMP9301");
        employee.setFirstName("Asha");
        employee.setLastName("Rao");
        employee.setOfficialEmail("asha.overflow@company.com");
        employee.setJoiningDate(LocalDate.of(2022, 4, 1));
        employee.setOffice(office);
        employee.setEmploymentType(EmploymentType.PERMANENT);
        employee = employeeRepository.save(employee);

        paidLeave = new LeaveType();
        paidLeave.setCode("PL");
        paidLeave.setName("Paid Leave");
        paidLeave.setAllowHalfDay(true);
        paidLeave.setMinNoticeDays((short) 1);
        paidLeave.setAllowUnpaidOverflow(true);
        paidLeave.setCountsHolidaysWeeklyOffs(false);
        paidLeave.setHrApprovalThresholdDays(new BigDecimal("20"));
        paidLeave = leaveTypeRepository.save(paidLeave);

        principal = UserPrincipal.fromClaims(1L, employee.getId(), "EMP9301",
                Set.of("Employee"), Set.of());
    }

    /** Gives the employee exactly {@code days} to spend. */
    private void balanceOf(String days) {
        LeaveBalance balance = leaveBalanceRepository
                .findByEmployeeIdAndLeaveTypeIdAndLeaveYear(
                        employee.getId(), paidLeave.getId(), leaveYear)
                .orElseGet(LeaveBalance::new);
        balance.setEmployee(employee);
        balance.setLeaveType(paidLeave);
        balance.setLeaveYear(leaveYear);
        balance.setCarriedForwardDays(new BigDecimal(days));
        leaveBalanceRepository.save(balance);
    }

    private BigDecimal available() {
        return leaveBalanceRepository
                .findByEmployeeIdAndLeaveTypeIdAndLeaveYear(
                        employee.getId(), paidLeave.getId(), leaveYear)
                .orElseThrow()
                .getAvailableDays();
    }

    private LeaveRequestResponse apply(LocalDate from, LocalDate to) {
        return leaveService.apply(principal, new LeaveApplyRequest(
                paidLeave.getId(), from, to, null, null, "Overflow", null, null, null)).request();
    }

    // -----------------------------------------------------------------

    @Test
    @DisplayName("five days against a balance of three is accepted, three paid and two not")
    void threeInHandFiveApplied() {
        balanceOf("3");

        // Monday to Friday: five working days, no weekend inside.
        LeaveRequestResponse request = apply(monday, monday.plusDays(4));

        assertThat(request.totalDays()).isEqualByComparingTo("5");
        assertThat(request.paidDays()).isEqualByComparingTo("3");
        assertThat(request.unpaidDays()).isEqualByComparingTo("2");
    }

    @Test
    @DisplayName("five in hand, eight applied for: five paid and three not")
    void fiveInHandEightApplied() {
        balanceOf("5");

        // Eight consecutive chargeable days — this fixture seeds no weekly
        // offs, so every day of the span counts.
        LeaveRequestResponse request = apply(monday, monday.plusDays(7));

        assertThat(request.totalDays()).isEqualByComparingTo("8");
        assertThat(request.paidDays()).isEqualByComparingTo("5");
        assertThat(request.unpaidDays()).isEqualByComparingTo("3");
        assertThat(available()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("the balance stops at zero: overdrawing is a dock, not a loan")
    void theBalanceNeverGoesNegative() {
        balanceOf("3");

        apply(monday, monday.plusDays(4));

        // The distinction that matters. A negative balance here would be
        // repaid by next month's accrual, quietly turning two docked days
        // into paid ones.
        assertThat(available()).isEqualByComparingTo("0");
        assertThat(available()).isGreaterThanOrEqualTo(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("a request inside the balance is unchanged, and nothing is unpaid")
    void aCoveredRequestIsUnaffected() {
        balanceOf("10");

        LeaveRequestResponse request = apply(monday, monday.plusDays(4));

        assertThat(request.paidDays()).isEqualByComparingTo("5");
        assertThat(request.unpaidDays()).isEqualByComparingTo("0");
        assertThat(available()).isEqualByComparingTo("5");
    }

    @Test
    @DisplayName("with an empty balance the whole request is unpaid, and still goes for approval")
    void anEmptyBalanceMakesAllOfItUnpaid() {
        balanceOf("0");

        LeaveRequestResponse request = apply(monday, monday.plusDays(4));

        assertThat(request.paidDays()).isEqualByComparingTo("0");
        assertThat(request.unpaidDays()).isEqualByComparingTo("5");
        assertThat(available()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("a type that does not allow overdrawing still refuses outright")
    void aTypeWithoutOverflowStillRefuses() {
        balanceOf("3");

        LeaveType earned = new LeaveType();
        earned.setCode("EL");
        earned.setName("Earned Leave");
        earned.setMinNoticeDays((short) 1);
        earned.setAllowUnpaidOverflow(false);
        earned.setHrApprovalThresholdDays(new BigDecimal("20"));
        LeaveType strict = leaveTypeRepository.save(earned);

        LeaveBalance balance = new LeaveBalance();
        balance.setEmployee(employee);
        balance.setLeaveType(strict);
        balance.setLeaveYear(leaveYear);
        balance.setCarriedForwardDays(new BigDecimal("3"));
        leaveBalanceRepository.save(balance);

        // The default stays the default: no existing type starts overdrawing
        // because the capability was added.
        assertThatThrownBy(() -> leaveService.apply(principal, new LeaveApplyRequest(
                strict.getId(), monday, monday.plusDays(4), null, null, "No", null, null, null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("available");
    }

    @Test
    @DisplayName("half days split the same way")
    void halfDaysSplitToo() {
        balanceOf("0.5");

        // Monday and Tuesday, a day and a half of it chargeable.
        LeaveRequestResponse request = leaveService.apply(principal, new LeaveApplyRequest(
                paidLeave.getId(), monday, monday.plusDays(1),
                null, "FIRST_HALF", "Half", null, null, null)).request();

        assertThat(request.totalDays()).isEqualByComparingTo("1.5");
        assertThat(request.paidDays()).isEqualByComparingTo("0.5");
        assertThat(request.unpaidDays()).isEqualByComparingTo("1.0");
        assertThat(available()).isEqualByComparingTo("0");
    }
}
