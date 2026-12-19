package ai.firefly.testdoc.postman;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;
import org.springframework.test.context.MergedContextConfiguration;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;

/**
 * Adds {@link PostmanRecordingFilter} (first in the chain) to every Spring web test context. The
 * same customizer for every test keeps the context cache shared; the filter is inert unless a
 * {@link PostmanTests} test is running.
 */
public class PostmanContextCustomizerFactory implements ContextCustomizerFactory {

    @Override
    public ContextCustomizer createContextCustomizer(Class<?> testClass,
                                                     List<ContextConfigurationAttributes> configAttributes) {
        return new RecordingFilterCustomizer();
    }

    static final class RecordingFilterCustomizer implements ContextCustomizer {

        @Override
        public void customizeContext(ConfigurableApplicationContext context, MergedContextConfiguration config) {
            if (!(context instanceof WebApplicationContext)) {
                return;
            }
            FilterRegistrationBean<PostmanRecordingFilter> registration =
                    new FilterRegistrationBean<>(new PostmanRecordingFilter());
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
            registration.addUrlPatterns("/*");
            context.getBeanFactory().registerSingleton("postmanRecordingFilter", registration);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof RecordingFilterCustomizer;
        }

        @Override
        public int hashCode() {
            return RecordingFilterCustomizer.class.hashCode();
        }
    }
}
