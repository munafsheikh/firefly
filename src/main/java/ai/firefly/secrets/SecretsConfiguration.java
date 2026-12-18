package ai.firefly.secrets;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class SecretsConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public MasterKeyResolver masterKeyResolver() {
        return MasterKeyResolver.fromSystem();
    }
}
