-- =====================================================================
-- V36 : Apply for five days when you have three
--
-- Until now a request for more days than the balance held was refused
-- outright: "You have 3 day(s) of Paid Leave available, and this
-- request needs 5." The employee's only route was to apply for three,
-- then be absent for two and take the loss of pay as an unexplained
-- absence -- which, since V32, is exactly what an unapplied absence
-- costs them anyway, with nobody's approval and no record of why.
--
-- Now the request goes through: three days come off the balance and
-- two are loss of pay, stated up front and approved by somebody who
-- can see what they are approving.
--
-- WHY NOT allow_negative_balance, WHICH ALREADY EXISTS
--
-- Because it means something else. That flag lets the balance itself go
-- to -2, which is a loan: next month's accrual silently repays it and
-- the two days end up paid after all. What was asked for is a dock --
-- the balance stops at zero and the two days are not paid, now or
-- later. Reusing the flag would have made the ledger say the company
-- owes the employee two days when the opposite just happened.
--
-- It is left alone and still does what it says.
--
-- THE SPLIT IS RECORDED, NOT CALCULATED FROM
--
-- paid_days and unpaid_days on the request are what the balance was
-- actually moved by and what the employee was told at the time. They
-- are a record of the decision, not an input to payroll: the salary
-- sheet works the split out again when it runs, because it replays the
-- month and knows what the balance held on each date. The two can
-- legitimately differ -- apply in November for leave in December and a
-- month of accrual lands in between, making a day that was going to be
-- unpaid paid after all. The sheet is right in that case and the
-- request is a record of what was known when it was raised.
-- =====================================================================

-- Off by default. A type that refuses to overdraw should keep refusing
-- unless somebody says otherwise.
ALTER TABLE leave_types
    ADD COLUMN allow_unpaid_overflow BOOLEAN NOT NULL DEFAULT FALSE
        AFTER allow_negative_balance;

-- What the balance was moved by, and what was docked. Nullable because
-- every request raised before this migration predates the split; null
-- reads as "all of it was paid", which is what being refused otherwise
-- guaranteed.
ALTER TABLE leave_requests
    ADD COLUMN paid_days DECIMAL(5,2) NULL AFTER total_days;

ALTER TABLE leave_requests
    ADD COLUMN unpaid_days DECIMAL(5,2) NULL AFTER paid_days;

-- Every existing request was fully covered or it would not exist.
UPDATE leave_requests
   SET paid_days = total_days,
       unpaid_days = 0.00
 WHERE paid_days IS NULL;

-- Paid Leave is the only everyday type that is active, and the one the
-- loss-of-pay rule actually points at.
UPDATE leave_types
   SET allow_unpaid_overflow = TRUE
 WHERE code = 'PL';

-- Check after this runs: PL overdrawable, every existing request fully
-- paid, and allow_negative_balance untouched.
SELECT code, name, allow_negative_balance, allow_unpaid_overflow, is_active
  FROM leave_types
 ORDER BY is_active DESC, code;

SELECT COUNT(*)                        AS requests,
       SUM(unpaid_days > 0)            AS with_unpaid_days,
       SUM(paid_days IS NULL)          AS unsplit
  FROM leave_requests;
