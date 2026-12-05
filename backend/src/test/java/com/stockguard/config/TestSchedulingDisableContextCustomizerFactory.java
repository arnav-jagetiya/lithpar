package com.stockguard.config;

import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;
import org.springframework.test.context.MergedContextConfiguration;

import java.util.List;
import java.util.Map;

/**
 * Global Spring TestContext customizer that disables background {@code @Scheduled} workers during
 * {@code @SpringBootTest} integration runs unless a test explicitly enables
 * {@code stockguard.scheduling.enabled=true} via {@code @TestPropertySource} or {@code @DynamicPropertySource}.
 * <p>
 * This prevents Spring TestContext-cached application contexts (under {@code @ActiveProfiles("dev")})
 * from running background database sweeps against stopped per-class Testcontainers PostgreSQL instances.
 */
public class TestSchedulingDisableContextCustomizerFactory implements ContextCustomizerFactory {

    private static final String PROPERTY_SOURCE_NAME = "stockguardTestSchedulingDefaults";

    @Override
    public ContextCustomizer createContextCustomizer(
            Class<?> testClass,
            List<ContextConfigurationAttributes> configAttributes
    ) {
        return (context, mergedConfig) -> {
            ConfigurableEnvironment env = context.getEnvironment();
            if (isExplicitlyConfigured(mergedConfig, env)) {
                return;
            }
            Map<String, Object> defaults = Map.of(
                    "stockguard.scheduling.enabled", "false",
                    "stockguard.reservation.expiration.enabled", "false",
                    "stockguard.reconciliation.scheduled.enabled", "false",
                    "stockguard.idempotency.cleanup.enabled", "false"
            );
            MutablePropertySources sources = env.getPropertySources();
            String anchor = findConfigDataPropertySourceName(sources);
            if (anchor != null) {
                sources.addBefore(anchor, new MapPropertySource(PROPERTY_SOURCE_NAME, defaults));
            } else {
                sources.addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, defaults));
            }
        };
    }

    private static boolean isExplicitlyConfigured(MergedContextConfiguration mergedConfig, ConfigurableEnvironment env) {
        if (env.getPropertySources().contains("Inlined Test Properties")) {
            Object explicit = env.getPropertySources().get("Inlined Test Properties").getProperty("stockguard.scheduling.enabled");
            if ("true".equalsIgnoreCase(String.valueOf(explicit))) {
                return true;
            }
        }
        for (String prop : mergedConfig.getPropertySourceProperties()) {
            if (prop.startsWith("stockguard.scheduling.enabled=true")) {
                return true;
            }
        }
        return false;
    }

    private static String findConfigDataPropertySourceName(MutablePropertySources sources) {
        for (var ps : sources) {
            if (ps.getName().contains("application.yml") || ps.getName().contains("Config resource")) {
                return ps.getName();
            }
        }
        return null;
    }
}
