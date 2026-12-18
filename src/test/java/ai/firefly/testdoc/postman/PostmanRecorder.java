package ai.firefly.testdoc.postman;

import java.util.ArrayList;
import java.util.List;

/**
 * Process-wide "which test is running" slot. Global rather than thread-local because with
 * {@code RANDOM_PORT} the server handles requests on its own threads.
 */
public final class PostmanRecorder {

    private static final Object LOCK = new Object();
    private static String activeTest;
    private static final List<RecordedExchange> EXCHANGES = new ArrayList<>();

    private PostmanRecorder() {
    }

    static void start(String testId) {
        synchronized (LOCK) {
            activeTest = testId;
            EXCHANGES.clear();
        }
    }

    static List<RecordedExchange> stop() {
        synchronized (LOCK) {
            activeTest = null;
            List<RecordedExchange> copy = List.copyOf(EXCHANGES);
            EXCHANGES.clear();
            return copy;
        }
    }

    public static boolean isRecording() {
        synchronized (LOCK) {
            return activeTest != null;
        }
    }

    static void record(RecordedExchange exchange) {
        synchronized (LOCK) {
            if (activeTest != null) {
                EXCHANGES.add(exchange);
            }
        }
    }
}
