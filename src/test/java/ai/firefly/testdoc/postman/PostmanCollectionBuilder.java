package ai.firefly.testdoc.postman;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Builds Postman Collection v2.1 JSON from recorded test exchanges. Pure — no I/O. */
public final class PostmanCollectionBuilder {

    public static final String SCHEMA = "https://schema.getpostman.com/json/collection/v2.1.0/collection.json";
    static final String BASE_URL = "{{baseUrl}}";
    static final String TOKEN_VARIABLE = "accessToken";
    static final int MAX_BODY_CHARS = 64 * 1024;
    static final int MAX_FIELD_ASSERTIONS = 25;

    /** Field names whose values change run to run: asserted by type, never by value. */
    private static final Pattern VOLATILE_FIELD = Pattern.compile(
            ".*(token|secret|password|uuid|nonce|timestamp|time|date|expires|_at|encrypted)$|^id$");
    /** Request headers that are transport noise rather than part of the API call. */
    private static final Set<String> DROPPED_REQUEST_HEADERS = Set.of(
            "host", "content-length", "connection", "user-agent", "accept-encoding", "x-request-id",
            "upgrade", "http2-settings");

    static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    private PostmanCollectionBuilder() {
    }

    public record TestRecord(String suite, String name, String displayName, String outcome,
                             List<RecordedExchange> exchanges) {
    }

    public static Map<String, Object> collection(String name, Map<String, List<TestRecord>> suites) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", name);
        info.put("description", "Generated from JUnit tests annotated with @PostmanTests. "
                + "Folder = suite, sub-folder = test, requests = HTTP calls the test made.");
        info.put("schema", SCHEMA);

        Set<String> issued = issuedTokens(suites);
        List<Object> suiteFolders = new ArrayList<>();
        suites.forEach((suite, tests) -> suiteFolders.add(folder(suite, "Suite: " + suite,
                tests.stream().map(t -> testFolder(t, issued)).toList())));

        Map<String, Object> collection = new LinkedHashMap<>();
        collection.put("info", info);
        collection.put("item", suiteFolders);
        collection.put("variable", List.of(
                Map.of("key", "baseUrl", "value", "http://localhost:17922"),
                Map.of("key", TOKEN_VARIABLE, "value", "")));
        return collection;
    }

    public static String toJson(Object value) {
        return JSON.writeValueAsString(value);
    }

    /**
     * Bearer values handed out by a recorded {@code access_token} response. Only these are replaced
     * by {@code {{accessToken}}}; any other bearer value (e.g. a deliberately invalid one in a
     * negative test) is kept verbatim so the exported request still tests the same thing.
     */
    static Set<String> issuedTokens(Map<String, List<TestRecord>> suites) {
        Set<String> tokens = new java.util.HashSet<>();
        suites.values().forEach(tests -> tests.forEach(t -> t.exchanges().forEach(ex -> {
            if (isJson(ex.responseContentType()) && ex.responseBody() != null && ex.responseBody().length > 0) {
                try {
                    JsonNode token = JSON.readTree(new String(ex.responseBody(), StandardCharsets.UTF_8)).get("access_token");
                    if (token != null && token.isString()) {
                        tokens.add(token.asString());
                    }
                } catch (RuntimeException notJson) {
                    // no token here
                }
            }
        })));
        return tokens;
    }

    static Map<String, Object> testFolder(TestRecord test) {
        return testFolder(test, Set.of());
    }

    static Map<String, Object> testFolder(TestRecord test, Set<String> issuedTokens) {
        String description = "Suite: " + test.suite() + "\nTest: " + test.name()
                + (test.displayName().equals(test.name() + "()") ? "" : "\nDisplay name: " + test.displayName())
                + "\nOutcome: " + test.outcome()
                + (test.exchanges().isEmpty() ? "\n(no HTTP calls recorded)" : "");
        List<Object> items = new ArrayList<>();
        for (int i = 0; i < test.exchanges().size(); i++) {
            items.add(requestItem(test.exchanges().get(i), i + 1, issuedTokens));
        }
        return folder(test.name(), description, items);
    }

    private static Map<String, Object> folder(String name, String description, List<?> items) {
        Map<String, Object> folder = new LinkedHashMap<>();
        folder.put("name", name);
        folder.put("description", description);
        folder.put("item", items);
        return folder;
    }

    static Map<String, Object> requestItem(RecordedExchange ex, int index) {
        return requestItem(ex, index, Set.of());
    }

    static Map<String, Object> requestItem(RecordedExchange ex, int index, Set<String> issuedTokens) {
        Map<String, Object> request = request(ex, issuedTokens);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("name", "Recorded during test");
        response.put("originalRequest", request);
        response.put("status", reason(ex.status()));
        response.put("code", ex.status());
        response.put("_postman_previewlanguage", isJson(ex.responseContentType()) ? "json" : "text");
        response.put("header", headerList(ex.responseHeaders(), false, Set.of()));
        response.put("body", bodyText(ex.responseBody(), ex.responseContentType()));

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", index + ". " + ex.method() + " " + ex.path());
        item.put("request", request);
        item.put("response", List.of(response));
        item.put("event", List.of(Map.of(
                "listen", "test",
                "script", Map.of("type", "text/javascript", "exec", assertions(ex)))));
        return item;
    }

    static Map<String, Object> request(RecordedExchange ex, Set<String> issuedTokens) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("method", ex.method());
        request.put("header", headerList(ex.requestHeaders(), true, issuedTokens));
        if (ex.requestBody() != null && ex.requestBody().length > 0) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("mode", "raw");
            body.put("raw", bodyText(ex.requestBody(), ex.requestContentType()));
            if (isJson(ex.requestContentType())) {
                body.put("options", Map.of("raw", Map.of("language", "json")));
            }
            request.put("body", body);
        }
        request.put("url", url(ex.path(), ex.query()));
        return request;
    }

    static Map<String, Object> url(String path, String query) {
        Map<String, Object> url = new LinkedHashMap<>();
        url.put("raw", BASE_URL + path + (query == null || query.isEmpty() ? "" : "?" + query));
        url.put("host", List.of(BASE_URL));
        url.put("path", List.of(path.replaceFirst("^/", "").split("/", -1)));
        if (query != null && !query.isEmpty()) {
            List<Object> params = new ArrayList<>();
            for (String pair : query.split("&")) {
                int eq = pair.indexOf('=');
                params.add(Map.of("key", eq < 0 ? pair : pair.substring(0, eq),
                        "value", eq < 0 ? "" : pair.substring(eq + 1)));
            }
            url.put("query", params);
        }
        return url;
    }

    private static List<Object> headerList(List<Map.Entry<String, String>> headers, boolean isRequest,
                                           Set<String> issuedTokens) {
        List<Object> result = new ArrayList<>();
        for (Map.Entry<String, String> h : headers) {
            String name = h.getKey().toLowerCase(Locale.ROOT);
            if (isRequest && DROPPED_REQUEST_HEADERS.contains(name)) {
                continue;
            }
            String value = h.getValue();
            if (name.equals("authorization") && value.regionMatches(true, 0, "Bearer ", 0, 7)
                    && issuedTokens.contains(value.substring(7).trim())) {
                value = "Bearer {{" + TOKEN_VARIABLE + "}}";
            }
            result.add(Map.of("key", h.getKey(), "value", value));
        }
        return result;
    }

    static String bodyText(byte[] body, String contentType) {
        if (body == null || body.length == 0) {
            return "";
        }
        String text = new String(body, StandardCharsets.UTF_8);
        if (isJson(contentType)) {
            try {
                return JSON.writeValueAsString(JSON.readTree(text));
            } catch (RuntimeException notJson) {
                // fall through to raw text
            }
        }
        return text.length() > MAX_BODY_CHARS ? text.substring(0, MAX_BODY_CHARS) + "\n…(truncated)" : text;
    }

    static boolean isJson(String contentType) {
        return contentType != null && contentType.toLowerCase(Locale.ROOT).contains("json");
    }

    /** pm.test lines derived from what the JUnit test actually observed. */
    static List<String> assertions(RecordedExchange ex) {
        List<String> lines = new ArrayList<>();
        lines.add("pm.test(\"status is " + ex.status() + "\", function () {");
        lines.add("    pm.response.to.have.status(" + ex.status() + ");");
        lines.add("});");
        if (ex.responseContentType() != null) {
            String mediaType = ex.responseContentType().split(";")[0].trim();
            lines.add("pm.test(\"Content-Type is " + mediaType + "\", function () {");
            lines.add("    pm.expect(pm.response.headers.get(\"Content-Type\")).to.include(" + js(mediaType) + ");");
            lines.add("});");
        }
        if (isJson(ex.responseContentType()) && ex.responseBody() != null && ex.responseBody().length > 0) {
            JsonNode root;
            try {
                root = JSON.readTree(new String(ex.responseBody(), StandardCharsets.UTF_8));
            } catch (RuntimeException notJson) {
                return lines;
            }
            lines.add("const body = pm.response.json();");
            List<String> fieldChecks = new ArrayList<>();
            flatten(root, "body", "$", null, fieldChecks);
            lines.addAll(fieldChecks.subList(0, Math.min(fieldChecks.size(), MAX_FIELD_ASSERTIONS * 3)));
            if (root.isObject() && root.has("access_token")) {
                lines.add("pm.collectionVariables.set(\"" + TOKEN_VARIABLE + "\", body.access_token);");
            }
        }
        return lines;
    }

    private static void flatten(JsonNode node, String jsPath, String jsonPath, String fieldName, List<String> out) {
        if (out.size() >= MAX_FIELD_ASSERTIONS * 3) {
            return;
        }
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.properties().iterator();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> f = fields.next();
                flatten(f.getValue(), jsPath + "[" + js(f.getKey()) + "]", jsonPath + "." + f.getKey(), f.getKey(), out);
            }
            return;
        }
        if (node.isArray()) {
            out.add("pm.test(" + js(jsonPath + " has " + node.size() + " element(s)") + ", function () {");
            out.add("    pm.expect(" + jsPath + ").to.have.lengthOf(" + node.size() + ");");
            out.add("});");
            for (int i = 0; i < node.size(); i++) {
                flatten(node.get(i), jsPath + "[" + i + "]", jsonPath + "[" + i + "]", fieldName, out);
            }
            return;
        }
        boolean volatileValue = fieldName != null && VOLATILE_FIELD.matcher(fieldName).matches();
        if (volatileValue && !node.isNull()) {
            String type = node.isNumber() ? "number" : node.isBoolean() ? "boolean" : "string";
            out.add("pm.test(" + js(jsonPath + " is a " + type) + ", function () {");
            out.add("    pm.expect(" + jsPath + ").to.be.a(" + js(type) + ");");
        } else {
            out.add("pm.test(" + js(jsonPath + " equals " + node) + ", function () {");
            out.add("    pm.expect(" + jsPath + ").to.eql(" + node + ");");
        }
        out.add("});");
    }

    /** A JS string literal (JSON string encoding is valid JS). */
    static String js(String value) {
        return JSON.writeValueAsString(value).replace("\n", "");
    }

    private static String reason(int status) {
        return switch (status) {
            case 200 -> "OK";
            case 201 -> "Created";
            case 204 -> "No Content";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 500 -> "Internal Server Error";
            case 503 -> "Service Unavailable";
            default -> String.valueOf(status);
        };
    }
}
