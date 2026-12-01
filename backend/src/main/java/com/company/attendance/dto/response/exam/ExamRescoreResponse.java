package com.company.attendance.dto.response.exam;

/**
 * What a re-mark changed.
 *
 * <p>Carries the totals before and after so the size of the correction is on
 * the record, not just its direction. Twenty-eight results moving is the kind
 * of thing somebody asks about months later.
 *
 * @param examCode          the exam re-marked
 * @param marksPerQuestion  what each question is now worth
 * @param totalMarks        what the paper is now worth
 * @param passMarks         the bar it was judged against
 * @param questionsRemarked how many questions had their marks changed
 * @param attempts          submitted attempts re-marked
 * @param nowPassing        attempts that were failing and now pass
 * @param nowFailing        attempts that were passing and now fail
 * @param unchanged         attempts whose result did not move
 */
public record ExamRescoreResponse(
        String examCode,
        int marksPerQuestion,
        int totalMarks,
        int passMarks,
        int questionsRemarked,
        int attempts,
        int nowPassing,
        int nowFailing,
        int unchanged
) {
}
