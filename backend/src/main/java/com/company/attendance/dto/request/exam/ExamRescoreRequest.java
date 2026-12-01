package com.company.attendance.dto.request.exam;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Re-marking a paper that was loaded at the wrong marks.
 *
 * <p>Stronger than {@link ExamRegradeRequest}, which only moves the bar. This
 * changes what every question is worth and marks every paper again from the
 * question bank, which is the only honest fix when the marks themselves were
 * wrong rather than the pass mark.
 *
 * <p>It is possible at all because an answer never carried its own score: the
 * client submits which options were chosen and nothing else, and the marks are
 * derived from the bank every time. Nobody's choices change — only what those
 * choices are worth.
 *
 * @param marksPerQuestion what each question should have been worth
 * @param passMarks        the bar, against the new total
 * @param reason           why the original was wrong; required, and kept in the audit log
 */
public record ExamRescoreRequest(

        @Min(value = 1, message = "A question has to be worth at least one mark")
        int marksPerQuestion,

        @Min(value = 0, message = "The pass mark cannot be negative")
        int passMarks,

        @NotBlank(message = "Say why the paper is being re-marked")
        @Size(max = 500, message = "Keep the reason under 500 characters")
        String reason
) {
}
