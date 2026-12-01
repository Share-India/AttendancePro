package com.company.attendance.dto.request.exam;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Correcting the bar on an exam people have already sat.
 *
 * <p>The pass mark is carried here rather than taken from the exam, because a
 * published exam cannot be edited — deliberately, since moving the window or
 * the pass mark underneath somebody halfway through is exactly what that rule
 * prevents. Correcting a bar that was wrong when the paper was set is a
 * different act from editing a live exam, and it should look like one: a
 * single operation, with a reason, recorded against whoever did it.
 *
 * @param passMarks the mark the results should be judged against
 * @param reason    why the original was wrong; required, and kept in the audit log
 */
public record ExamRegradeRequest(

        @Min(value = 0, message = "The pass mark cannot be negative")
        int passMarks,

        @NotBlank(message = "Say why the pass mark is being changed")
        @Size(max = 500, message = "Keep the reason under 500 characters")
        String reason
) {
}
