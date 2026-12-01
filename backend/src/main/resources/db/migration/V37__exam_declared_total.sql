-- =====================================================================
-- V37 : The exam says what it is worth, instead of finding out
--
-- total_marks has been a column on exams since the table was made, with
-- a default of 100, and nothing ever let anybody set it. The only thing
-- that wrote to it was the importer:
--
--     exam.setTotalMarks(sets.stream()
--             .mapToInt(ExamQuestionSet::getTotalMarks).max().orElse(0));
--
-- So the paper decided what the paper was worth, and the person setting
-- the exam up had no say and no warning. That is how SIIB-02 happened.
--
-- WHAT WENT WRONG, EXACTLY
--
-- The form takes marks_per_question. SIIB-02 was set up with 5, and
-- twenty questions, so whoever set it up had every reason to expect a
-- hundred-mark paper and set the pass mark to 40 meaning forty percent.
--
-- The spreadsheet carried its own marks column saying 2, and the
-- importer prefers it:
--
--     int marks = question.marks() == null
--             ? exam.getMarksPerQuestion() : question.marks();
--
-- Twenty questions at two marks is a forty-mark paper. The pass mark of
-- 40 then meant every single answer right. Twenty-eight people sat it,
-- one passed, and the average score was 52.7%. Twenty of them would
-- have passed at the forty percent that was intended.
--
-- Nothing caught it. The publish check refuses a pass mark *higher*
-- than the paper, and forty is not higher than forty.
--
-- WHAT CHANGES
--
--   * total_marks is a field the exam declares, set on the form next to
--     marks_per_question and independent of it.
--   * The importer no longer writes it. It checks against it instead,
--     and a paper that does not add up to the declared total is a
--     publish blocker that names both numbers.
--   * A pass mark equal to the total is refused as well as one above
--     it. Requiring every mark is a thing somebody might mean once in a
--     career, and never by accident at setup time.
--
-- The declared total is the contract and the questions have to meet it.
-- Scaling the scores to fit instead was the alternative and is worse:
-- a mark out of forty reported as a mark out of a hundred is a lie that
-- reconciles, which is the hardest kind to notice.
--
-- SIIB-02's own correction is not done here. It needs the pass mark
-- changed and the stored results recomputed, and both belong in the
-- application where they are audited against whoever did it.
-- =====================================================================

-- Already present and defaulted to 100. Restated so an exam that was
-- never imported into carries a sane figure rather than the zero the
-- importer would have left on a failed load.
UPDATE exams
   SET total_marks = 100
 WHERE total_marks <= 0;

-- Check after this runs. SIIB-01 and the two product-knowledge papers
-- were set up correctly and should read 100 against a pass mark of 40;
-- SIIB-02 and SIIB-03 are the mis-marked pair and still read 40/40
-- until they are corrected in the application.
SELECT exam_code, title, status, marks_per_question, total_marks, pass_marks,
       ROUND(pass_marks * 100.0 / NULLIF(total_marks, 0), 1) AS pass_pct
  FROM exams
 ORDER BY id;
