package ai.firefly.logging;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** Implements {@link Logged}. See that annotation for the emitted events. */
@Aspect
@Component
public class LoggedAspect {

    static final String MDC_INVOCATION_ID = "logged.invocationId";
    static final String MDC_METHOD = "logged.method";
    static final String MASK = "****";

    private static final Pattern SENSITIVE =
            Pattern.compile(".*(password|secret|token|credential|key).*");

    @Around("@annotation(ai.firefly.logging.Logged) || @within(ai.firefly.logging.Logged)")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        Logged logged = resolve(method, joinPoint.getTarget());
        if (logged == null) {
            return joinPoint.proceed();
        }

        Class<?> type = joinPoint.getTarget() != null ? joinPoint.getTarget().getClass() : method.getDeclaringClass();
        Logger log = LoggerFactory.getLogger(type);
        String methodName = type.getSimpleName() + "." + method.getName();
        String invocationId = UUID.randomUUID().toString();

        String previousId = MDC.get(MDC_INVOCATION_ID);
        String previousMethod = MDC.get(MDC_METHOD);
        MDC.put(MDC_INVOCATION_ID, invocationId);
        MDC.put(MDC_METHOD, methodName);
        long start = System.nanoTime();
        try {
            var entry = log.atLevel(logged.level())
                    .addKeyValue("event", "method.entry")
                    .addKeyValue("method", methodName);
            if (logged.logArgs()) {
                entry = entry.addKeyValue("args",
                        renderArgs(signature.getParameterNames(), joinPoint.getArgs(), logged.maxValueLength()));
            }
            entry.log("Entering {}", methodName);

            Object result = joinPoint.proceed();

            var exit = log.atLevel(logged.level())
                    .addKeyValue("event", "method.exit")
                    .addKeyValue("method", methodName)
                    .addKeyValue("durationMs", elapsedMs(start));
            if (logged.logResult() && method.getReturnType() != void.class) {
                exit = exit.addKeyValue("result", render(result, logged.maxValueLength()));
            }
            exit.log("Exiting {}", methodName);
            return result;
        } catch (Throwable t) {
            log.atLevel(Level.ERROR)
                    .addKeyValue("event", "method.error")
                    .addKeyValue("method", methodName)
                    .addKeyValue("durationMs", elapsedMs(start))
                    .addKeyValue("exception", t.getClass().getName())
                    .addKeyValue("exceptionMessage", String.valueOf(t.getMessage()))
                    .setCause(t)
                    .log("Failed {}", methodName);
            throw t;
        } finally {
            restore(MDC_INVOCATION_ID, previousId);
            restore(MDC_METHOD, previousMethod);
        }
    }

    private static Logged resolve(Method method, Object target) {
        Logged onMethod = AnnotatedElementUtils.findMergedAnnotation(method, Logged.class);
        if (onMethod != null) {
            return onMethod;
        }
        Class<?> type = target != null ? target.getClass() : method.getDeclaringClass();
        return AnnotatedElementUtils.findMergedAnnotation(type, Logged.class);
    }

    static Map<String, Object> renderArgs(String[] names, Object[] args, int maxLength) {
        Map<String, Object> rendered = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String name = names != null && i < names.length && names[i] != null ? names[i] : "arg" + i;
            rendered.put(name, isSensitive(name) ? MASK : render(args[i], maxLength));
        }
        return rendered;
    }

    static boolean isSensitive(String name) {
        return SENSITIVE.matcher(name.toLowerCase(Locale.ROOT)).matches();
    }

    /** Scalars stay typed in the JSON; everything else becomes a (truncated) string. */
    static Object render(Object value, int maxLength) {
        if (value == null || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        String text = String.valueOf(value);
        return text.length() > maxLength ? text.substring(0, maxLength) + "…(truncated)" : text;
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static void restore(String key, String previous) {
        if (previous == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, previous);
        }
    }
}
