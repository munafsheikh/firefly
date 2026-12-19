package ai.firefly.testdoc.postman;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Turns every {@code @Test} of the annotated class into a Postman request folder, written to
 * {@code target/postman/<Suite>.postman_collection.json} (plus a run-wide
 * {@code target/postman/firefly.postman_collection.json}).
 *
 * <p>Each folder is named after the test and holds every HTTP exchange the test made — method,
 * full {@code {{baseUrl}}} URL, headers, pretty-printed JSON request body, the recorded response as
 * a saved example, and a {@code pm.test} script asserting the status, content type and JSON fields
 * the test observed. Volatile fields (tokens, ids, timestamps) are asserted by type, not value, so
 * the collection replays green with Newman against a live server.
 *
 * <p>Recording works with zero wiring for {@code @SpringBootTest} (any web environment, including
 * {@code @AutoConfigureMockMvc}); a standalone {@code MockMvcBuilders.standaloneSetup(...)} must add
 * {@code .addFilters(new PostmanRecordingFilter())}. Tests are assumed to run sequentially.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
public @interface PostmanTests {

    /** Suite (top-level folder) name. Defaults to the test class's simple name. */
    String suite() default "";
}
