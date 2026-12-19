package ai.firefly.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.event.KeyValuePair;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LoggedAspectTest {

    static class Service {
        String seenInvocationId;

        @Logged
        public String greet(String name, String password) {
            seenInvocationId = MDC.get(LoggedAspect.MDC_INVOCATION_ID);
            LoggerFactory.getLogger(Service.class).info("inside");
            return "hello " + name;
        }

        @Logged(logArgs = false, logResult = false)
        public int quiet(int x) {
            return x * 2;
        }

        @Logged
        public void fail() {
            throw new IllegalStateException("boom");
        }

        public String notLogged() {
            return "x";
        }
    }

    @Logged
    static class AllMethods {
        public int one() {
            return 1;
        }
    }

    private ListAppender<ILoggingEvent> appender;
    private Logger serviceLogger;
    private Logger allLogger;

    @BeforeEach
    void attach() {
        appender = new ListAppender<>();
        appender.start();
        serviceLogger = (Logger) LoggerFactory.getLogger(Service.class);
        allLogger = (Logger) LoggerFactory.getLogger(AllMethods.class);
        serviceLogger.addAppender(appender);
        allLogger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        serviceLogger.detachAppender(appender);
        allLogger.detachAppender(appender);
    }

    private static <T> T proxy(T target) {
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAspect(new LoggedAspect());
        return factory.getProxy();
    }

    private static Map<String, Object> kv(ILoggingEvent event) {
        List<KeyValuePair> pairs = event.getKeyValuePairs() == null ? List.of() : event.getKeyValuePairs();
        return pairs.stream().collect(Collectors.toMap(p -> p.key, p -> p.value == null ? "null" : p.value));
    }

    @Test
    void logsEntryDuringAndExitWithMaskedArgs() {
        Service target = new Service();
        String result = proxy(target).greet("ada", "hunter2");

        assertThat(result).isEqualTo("hello ada");
        assertThat(appender.list).hasSize(3);

        ILoggingEvent entry = appender.list.get(0);
        assertThat(kv(entry)).containsEntry("event", "method.entry").containsEntry("method", "Service.greet");
        @SuppressWarnings("unchecked")
        Map<String, Object> args = (Map<String, Object>) kv(entry).get("args");
        assertThat(args).containsEntry("name", "ada").containsEntry("password", LoggedAspect.MASK);

        ILoggingEvent during = appender.list.get(1);
        assertThat(during.getMDCPropertyMap())
                .containsEntry(LoggedAspect.MDC_INVOCATION_ID, target.seenInvocationId)
                .containsEntry(LoggedAspect.MDC_METHOD, "Service.greet");

        ILoggingEvent exit = appender.list.get(2);
        assertThat(kv(exit)).containsEntry("event", "method.exit").containsEntry("result", "hello ada")
                .containsKey("durationMs");
        assertThat(MDC.get(LoggedAspect.MDC_INVOCATION_ID)).isNull();
    }

    @Test
    void honoursLogArgsAndLogResultFlags() {
        assertThat(proxy(new Service()).quiet(21)).isEqualTo(42);
        assertThat(kv(appender.list.get(0))).doesNotContainKey("args");
        assertThat(kv(appender.list.get(1))).doesNotContainKey("result");
    }

    @Test
    void logsErrorAndRethrows() {
        Service service = proxy(new Service());
        assertThatThrownBy(service::fail).isInstanceOf(IllegalStateException.class).hasMessage("boom");

        ILoggingEvent error = appender.list.get(1);
        assertThat(error.getLevel().toString()).isEqualTo("ERROR");
        assertThat(kv(error)).containsEntry("event", "method.error")
                .containsEntry("exception", IllegalStateException.class.getName())
                .containsEntry("exceptionMessage", "boom");
        assertThat(error.getThrowableProxy()).isNotNull();
    }

    @Test
    void unannotatedMethodIsNotLogged() {
        assertThat(proxy(new Service()).notLogged()).isEqualTo("x");
        assertThat(appender.list).isEmpty();
    }

    @Test
    void typeLevelAnnotationCoversEveryMethod() {
        assertThat(proxy(new AllMethods()).one()).isEqualTo(1);
        assertThat(appender.list).extracting(e -> kv(e).get("event"))
                .containsExactly("method.entry", "method.exit");
        assertThat(kv(appender.list.get(1))).containsEntry("result", 1);
    }

    @Test
    void renderTruncatesLongValuesAndKeepsScalarsTyped() {
        assertThat(LoggedAspect.render("abcdef", 3)).isEqualTo("abc…(truncated)");
        assertThat(LoggedAspect.render(7, 3)).isEqualTo(7);
        assertThat(LoggedAspect.render(true, 3)).isEqualTo(true);
        assertThat(LoggedAspect.render(null, 3)).isNull();
        assertThat(LoggedAspect.isSensitive("apiKey")).isTrue();
        assertThat(LoggedAspect.isSensitive("name")).isFalse();
    }
}
