package com.ronald.crm.common.config;

import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.type.TypeFactory;

/**
 * Metadata (schemas, properties, enum types/values, associations) is read far more often than it
 * changes, so it is cached outside the process in Redis: unlike the in-process Caffeine cache this
 * replaces, every app instance shares one cache and a restart does not start it cold, at the cost of a
 * network hop and of serializing values. Instance data is never cached here: it is high volume and read
 * patterns (filters/reports) are too varied for a simple key-based cache to help.
 *
 * <p>Needs a reachable Redis: run {@code docker compose up -d} locally first; see docker-compose.yml.
 *
 * <p>Each cache gets a serializer built for its own exact value type (see {@link CacheValueType}), rather
 * than one generic, polymorphic serializer shared by all of them: a cache read deserializes into plain
 * {@code Object} with no declared type of its own to fall back on, so the value's type must be resolved
 * some other way, either a type tag embedded by a generic serializer's default typing, or (as here) a type
 * fixed in advance per cache. Default typing was tried first and discarded: embedding a type tag is
 * ambiguous for a top-level {@code List}, since there is no property to hang the tag on and the list's own
 * JSON array cannot be told apart from an array written for the tag itself.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    private static final Duration TTL = Duration.ofMinutes(30);

    @Bean
    public CacheManager cacheManager(RedisConnectionFactory connectionFactory) {
        // PageImpl has no default constructor or other usable creator, so plain Jackson can serialize it
        // (see its own startup warning about that JSON shape being unstable) but never deserialize it;
        // PageImplDeserializer teaches this mapper how, for the three caches that hold a Page of results.
        JsonMapper mapper = JsonMapper.builder()
                .addModule(new SimpleModule().addDeserializer(PageImpl.class, new PageImplDeserializer()))
                .build();
        TypeFactory types = mapper.getTypeFactory();

        RedisCacheConfiguration defaults = baseConfig().serializeValuesWith(
                SerializationPair.fromSerializer(new JacksonJsonRedisSerializer<>(mapper, Object.class)));

        Map<String, RedisCacheConfiguration> perCache = Arrays.stream(CacheValueType.values())
                .collect(Collectors.toMap(
                        CacheValueType::getCacheName, spec -> valueConfig(mapper, spec.valueType(types))));

        // Spring Data Redis defers writes by default (fire-and-forget), which breaks the read-your-own-write
        // guarantee TransactionSafeCacheManager and its callers rely on (e.g. @CachePut immediately followed
        // by a read). immediateWrites(true) makes each write block until Redis has acknowledged it.
        RedisCacheWriter cacheWriter = RedisCacheWriter.create(connectionFactory,
                configurer -> configurer.immediateWrites(true));

        RedisCacheManager redisCacheManager = RedisCacheManager.builder(cacheWriter)
                .cacheDefaults(defaults)
                .withInitialCacheConfigurations(perCache)
                .build();
        // RedisCacheManager only loads its per-cache configurations (and otherwise falls back to the
        // generic, Object-typed default for every cache) once its InitializingBean callback runs. Spring
        // only invokes that callback on beans it manages directly, and this one is wrapped before it is
        // returned as the "cacheManager" bean, so it must be triggered by hand here.
        redisCacheManager.afterPropertiesSet();
        return new TransactionSafeCacheManager(redisCacheManager);
    }

    private static RedisCacheConfiguration valueConfig(JsonMapper mapper, JavaType type) {
        return baseConfig().serializeValuesWith(
                SerializationPair.fromSerializer(new JacksonJsonRedisSerializer<>(mapper, type)));
    }

    private static RedisCacheConfiguration baseConfig() {
        return RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(TTL)
                .disableCachingNullValues()
                .serializeKeysWith(SerializationPair.fromSerializer(new StringRedisSerializer()));
    }
}
