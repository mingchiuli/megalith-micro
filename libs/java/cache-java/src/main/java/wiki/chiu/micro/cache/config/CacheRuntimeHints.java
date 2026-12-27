package wiki.chiu.micro.cache.config;

import static org.springframework.util.ReflectionUtils.findMethod;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aot.hint.ExecutableMode;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;

import wiki.chiu.micro.cache.adapter.in.messaging.RabbitCacheEvictMessageListener;
import wiki.chiu.micro.cache.application.model.CacheEvictionMessage;

class CacheRuntimeHints implements RuntimeHintsRegistrar {

    private static final Logger log = LoggerFactory.getLogger(CacheRuntimeHints.class);

    @SuppressWarnings("all")
    @Override
    public void registerHints(@NonNull RuntimeHints hints, @Nullable ClassLoader classLoader) {
        hints.resources().registerPattern("script/cache-*.lua");
        try {
            hints
                .reflection()
                .registerMethod(
                    findMethod(
                        RabbitCacheEvictMessageListener.class,
                        "handleMessage",
                        CacheEvictionMessage.class),
                    ExecutableMode.INVOKE);

            hints
                .reflection()
                .registerType(
                    CacheEvictionMessage.class,
                    MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                    MemberCategory.INVOKE_PUBLIC_METHODS);

            hints
                .reflection()
                .registerType(
                    TypeReference.of(
                        "wiki.chiu.micro.cache.adapter.out.key.JacksonCacheKeyFactory$KeyArgument"),
                    MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                    MemberCategory.INVOKE_DECLARED_METHODS);

            // Variable entry expiry and access-based lock expiry select different node factories.
            hints.reflection()
                .registerType(TypeReference.of("com.github.benmanes.caffeine.cache.PSWMS"),
                    MemberCategory.INVOKE_DECLARED_CONSTRUCTORS)
                .registerType(TypeReference.of("com.github.benmanes.caffeine.cache.PSAMS"),
                    MemberCategory.INVOKE_DECLARED_CONSTRUCTORS);

            // Caffeine selects this factory dynamically for both local cache configurations.
            hints
                .reflection()
                .registerType(
                    TypeReference.of("com.github.benmanes.caffeine.cache.SSMSA"),
                    typeHint -> typeHint.withField("FACTORY"));

        } catch (Exception e) {
            log.error("Failed to register runtime hints", e);
            throw new IllegalStateException("Application start failed: " + e.getMessage(), e);
        }
    }
}
