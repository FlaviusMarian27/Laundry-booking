package ro.upt.laundry.mcp.kafka;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

@JsonIgnoreProperties(ignoreUnknown = true)
public record FeedbackPayload(
        Long feedbackId,
        Long userId,
        String message,
        Instant submittedAt
) {
}
