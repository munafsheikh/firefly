package ai.firefly.logging;

import org.slf4j.event.Level;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Wraps a method (or every public method of a type) in structured JSON logging:
 * <ul>
 *   <li><b>before</b> — {@code event=method.entry} with the (masked, truncated) arguments</li>
 *   <li><b>during</b> — {@code logged.invocationId} and {@code logged.method} are put on the MDC for
 *       the whole call, so every log line emitted inside the method (or anything it calls) carries
 *       the same correlation id</li>
 *   <li><b>after</b> — {@code event=method.exit} with the result and {@code durationMs}, or
 *       {@code event=method.error} with the exception type/message and {@code durationMs}</li>
 * </ul>
 * Output is JSON because console/file logging use Spring Boot structured logging
 * ({@code logging.structured.format.*} in {@code application.yaml}); the fields are emitted as
 * SLF4J key/value pairs, so they become top-level JSON members, not text inside {@code message}.
 *
 * <p>Arguments whose parameter name contains {@code password}, {@code secret}, {@code token},
 * {@code credential} or {@code key} are always logged as {@code ****}.
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Logged {

    /** Level for the entry/exit events. Errors are always logged at ERROR. */
    Level level() default Level.INFO;

    /** Include method arguments in the entry event. */
    boolean logArgs() default true;

    /** Include the return value in the exit event. */
    boolean logResult() default true;

    /** Rendered argument/result values longer than this are truncated. */
    int maxValueLength() default 500;
}
