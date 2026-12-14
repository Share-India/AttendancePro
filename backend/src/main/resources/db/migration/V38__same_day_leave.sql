-- =====================================================================
-- V38 : Let somebody apply for leave on the day they need it
--
-- Paid Leave asked for one day's notice. Given how the check reads --
--
--     long notice = ChronoUnit.DAYS.between(today, request.fromDate());
--     if (notice < leaveType.getMinNoticeDays()) ...refuse
--
-- -- a value of 1 blocks exactly one date: today. Tomorrow gives one
-- day's notice and passes. So the rule never protected a plan; it
-- blocked emergencies and nothing else.
--
-- WHAT IT ACTUALLY DID
--
-- Somebody who cannot come in this morning opens the form and is told
-- "Paid Leave needs 1 day(s) notice; this request gives 0." Since V35
-- the same type allows backdating, so tomorrow they may apply for
-- today and it is approved without comment. The leave happens either
-- way. All the notice rule bought was a day's delay, a WhatsApp
-- message to a manager instead of a record in the system, and an
-- absence that looks unexplained until the paperwork catches up.
--
-- That is the wrong way round. The system should be easiest to use at
-- the moment somebody is least able to plan.
--
-- WHY NOT SICK LEAVE
--
-- SL exists for precisely this -- min_notice_days 0, exempt_from_notice
-- true, backdating allowed -- and is inactive, so Paid Leave is the
-- only door an employee has. Switching SL on is a separate decision
-- about entitlement and balances, not a fix for this. Until it is
-- made, Paid Leave has to be usable on the day.
--
-- WHAT THIS DOES NOT CHANGE
--
-- Approval. Every request still goes to a manager, and beyond five
-- consecutive days to HR. Removing notice decides when somebody may
-- ask, never whether they get it. Maternity and Paternity keep their
-- 30 and 15 days, which are planning horizons rather than notice in
-- this sense.
-- =====================================================================

UPDATE leave_types
   SET min_notice_days = 0
 WHERE code = 'PL';

SELECT code, name, is_active, min_notice_days, exempt_from_notice, allow_backdated
  FROM leave_types
 WHERE is_active = TRUE
 ORDER BY display_order;
