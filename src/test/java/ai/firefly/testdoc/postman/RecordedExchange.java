package ai.firefly.testdoc.postman;

import java.util.List;
import java.util.Map;

/** One HTTP request/response pair captured while a {@link PostmanTests} test was running. */
public record RecordedExchange(
        String method,
        String path,
        String query,
        List<Map.Entry<String, String>> requestHeaders,
        String requestContentType,
        byte[] requestBody,
        int status,
        List<Map.Entry<String, String>> responseHeaders,
        String responseContentType,
        byte[] responseBody) {
}
