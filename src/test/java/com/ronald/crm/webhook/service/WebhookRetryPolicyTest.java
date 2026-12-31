package com.ronald.crm.webhook.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class WebhookRetryPolicyTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private final WebhookRetryPolicy policy = new WebhookRetryPolicy(List.of(Duration.ofSeconds(100), Duration.ofSeconds(1000)));

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {408, 429, 500, 502, 503, 504})
    void temporaryFailuresAreRetried(Integer status) {
        assertThat(policy.nextAttemptAt(1, status, null, NOW)).isPresent();
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 400, 401, 403, 404, 410, 422})
    void rejectionsAreNotRetried(Integer status) {
        assertThat(policy.nextAttemptAt(1, status, null, NOW)).isEmpty();
    }

    @Test
    void eachRetryUsesItsOwnDelayPlusUpToTwentyPercentAndThenGivesUp() {
        for (int i = 0; i < 200; i++) {
            assertThat(policy.nextAttemptAt(1, 500, null, NOW).orElseThrow()).isBetween(NOW.plusSeconds(100), NOW.plusSeconds(120));
            assertThat(policy.nextAttemptAt(2, 500, null, NOW).orElseThrow()).isBetween(NOW.plusSeconds(1000), NOW.plusSeconds(1200));
        }
        assertThat(policy.nextAttemptAt(3, 500, null, NOW)).isEmpty();
    }

    @Test
    void retryAfterPostponesTheRetryOnlyFor429And503() {
        assertThat(policy.nextAttemptAt(1, 429, "500", NOW)).contains(NOW.plusSeconds(500));
        assertThat(policy.nextAttemptAt(1, 503, "Thu, 01 Jan 2026 00:08:20 GMT", NOW)).contains(NOW.plusSeconds(500));
        assertThat(policy.nextAttemptAt(1, 500, "500", NOW).orElseThrow()).isBefore(NOW.plusSeconds(500));
    }

    @Test
    void retryAfterNeverShortensTheDelayNorExceedsTheLongestOne() {
        assertThat(policy.nextAttemptAt(1, 429, "1", NOW).orElseThrow()).isAfterOrEqualTo(NOW.plusSeconds(100));
        assertThat(policy.nextAttemptAt(1, 429, "999999", NOW)).contains(NOW.plusSeconds(1000));
        assertThat(policy.nextAttemptAt(1, 429, "99999999999999999999999", NOW)).contains(NOW.plusSeconds(1000));
    }

    @Test
    void anUnreadableRetryAfterIsIgnored() {
        assertThat(policy.nextAttemptAt(1, 429, "soon", NOW).orElseThrow()).isBetween(NOW.plusSeconds(100), NOW.plusSeconds(120));
    }
}
