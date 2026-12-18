package ai.firefly.testdoc.postman;

import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Auto-detected (see {@code META-INF/services}); only acts on classes annotated
 * {@link PostmanTests}. Never fails a test: write errors are logged and swallowed.
 */
public class PostmanCollectionExtension implements BeforeEachCallback, AfterEachCallback, AfterAllCallback {

    private static final Logger LOG = Logger.getLogger(PostmanCollectionExtension.class.getName());
    static final Path OUTPUT_DIR = Path.of("target", "postman");
    static final String RUN_COLLECTION = "firefly";

    /** Every suite seen in this JVM, so the run-wide collection grows as classes finish. */
    private static final Map<String, List<PostmanCollectionBuilder.TestRecord>> RUN = new LinkedHashMap<>();
    private static final ExtensionContext.Namespace NS = ExtensionContext.Namespace.create(PostmanCollectionExtension.class);

    @Override
    public void beforeEach(ExtensionContext context) {
        if (suiteName(context) != null) {
            PostmanRecorder.start(context.getUniqueId());
        }
    }

    @Override
    public void afterEach(ExtensionContext context) {
        String suite = suiteName(context);
        if (suite == null) {
            return;
        }
        List<RecordedExchange> exchanges = PostmanRecorder.stop();
        String outcome = context.getExecutionException().isPresent() ? "FAIL" : "PASS";
        suiteRecords(context).add(new PostmanCollectionBuilder.TestRecord(
                suite, context.getRequiredTestMethod().getName(), context.getDisplayName(), outcome, exchanges));
    }

    @Override
    public void afterAll(ExtensionContext context) {
        String suite = suiteName(context);
        if (suite == null) {
            return;
        }
        List<PostmanCollectionBuilder.TestRecord> records = suiteRecords(context);
        Map<String, List<PostmanCollectionBuilder.TestRecord>> snapshot;
        synchronized (RUN) {
            RUN.put(suite, List.copyOf(records));
            snapshot = new LinkedHashMap<>(RUN);
        }
        write(suite, Map.of(suite, records));
        write(RUN_COLLECTION, snapshot);
    }

    @SuppressWarnings("unchecked")
    private static List<PostmanCollectionBuilder.TestRecord> suiteRecords(ExtensionContext context) {
        ExtensionContext classContext = context.getTestMethod().isPresent()
                ? context.getParent().orElseThrow() : context;
        return classContext.getStore(NS).getOrComputeIfAbsent("records", k -> new ArrayList<>(), List.class);
    }

    static String suiteName(ExtensionContext context) {
        Class<?> type = context.getTestClass().orElse(null);
        PostmanTests annotation = type == null ? null : type.getAnnotation(PostmanTests.class);
        if (annotation == null) {
            return null;
        }
        return annotation.suite().isBlank() ? type.getSimpleName() : annotation.suite();
    }

    static String fileName(String suite) {
        String cleaned = suite.replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("(^-+|-+$)", "");
        return cleaned.isEmpty() ? "suite" : cleaned;
    }

    private static void write(String name, Map<String, List<PostmanCollectionBuilder.TestRecord>> suites) {
        try {
            Files.createDirectories(OUTPUT_DIR);
            Path file = OUTPUT_DIR.resolve(fileName(name) + ".postman_collection.json");
            Files.writeString(file, PostmanCollectionBuilder.toJson(
                    PostmanCollectionBuilder.collection(name, suites)), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Could not write Postman collection " + name + ": " + e.getMessage(), e);
        }
    }
}
