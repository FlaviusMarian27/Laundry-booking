package ro.upt.laundry.mcp.model;

import java.time.Instant;

public record FeedbackView(
        Long feedbackId,
        Long userId,
        String message,
        Instant submittedAt
) {
}
