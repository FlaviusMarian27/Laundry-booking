package ro.upt.laundry.mcp.store;

import org.springframework.stereotype.Component;
import ro.upt.laundry.mcp.model.FeedbackView;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class FeedbackStore {

    private final Map<Long, FeedbackView> feedbacks =
            new ConcurrentHashMap<>();

    private final Set<String> processedEventIds =
            ConcurrentHashMap.newKeySet();

    public boolean isProcessed(String eventId) {
        return processedEventIds.contains(eventId);
    }

    public void markProcessed(String eventId) {
        processedEventIds.add(eventId);
    }

    public void save(FeedbackView feedback) {
        feedbacks.putIfAbsent(
                feedback.feedbackId(),
                feedback
        );
    }

    public Optional<FeedbackView> findById(Long feedbackId) {
        return Optional.ofNullable(feedbacks.get(feedbackId));
    }

    public List<FeedbackView> all() {
        return feedbacks.values()
                .stream()
                .sorted(Comparator.comparing(FeedbackView::submittedAt))
                .toList();
    }

    public int size() {
        return feedbacks.size();
    }
}
