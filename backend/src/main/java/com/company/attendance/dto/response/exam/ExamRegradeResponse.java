package com.company.attendance.dto.response.exam;

/**
 * What a re-grade changed.
 *
 * <p>Deliberately says who moved in each direction rather than just how many
 * rows were touched. A re-grade that flips people from pass to fail is a very
 * different event from one that does the reverse, and whoever ran it should
 * see which they have just caused.
 *
 * @param examCode      the exam re-graded
 * @param passMarks     the pass mark the results were recomputed against
 * @param paperTotal    what the loaded paper is actually worth
 * @param attempts      submitted attempts examined
 * @param nowPassing    attempts that were failing and now pass
 * @param nowFailing    attempts that were passing and now fail
 * @param unchanged     attempts whose result did not move
 */
public record ExamRegradeResponse(
        String examCode,
        int passMarks,
        int paperTotal,
        int attempts,
        int nowPassing,
        int nowFailing,
        int unchanged
) {
}
