package com.ronald.crm.webhook.service;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Decides whether and when a failed webhook delivery is sent again. Only failures that may go away on
 * their own are retried: no response at all, 408, 429 and 5xx. Any other status means the subscriber
 * understood the request and rejected it, so sending the same thing again would not help.
 */
@Component
public class WebhookRetryPolicy {

    /** Spreads out retries that failed together, so a recovering subscriber isn't hit by all of them at once. */
    private static final double MAX_JITTER = 0.2;

    private final List<Duration> delays;

    /** @param delays wait before each retry; their number is the number of retries after the first attempt */
    public WebhookRetryPolicy(@Value("${crm.webhook.retry-delays:30s,2m,10m,1h,6h}") List<Duration> delays) {
        this.delays = List.copyOf(delays);
    }

    /**
     * @param attempt    number of the attempt that just failed, starting at 1
     * @param httpStatus null when there was no response
     * @param retryAfter the response's {@code Retry-After} header, if any
     * @return when to send again, or empty to give up
     */
    public Optional<Instant> nextAttemptAt(int attempt, Integer httpStatus, String retryAfter, Instant now) {
        if (attempt > delays.size() || !isRetryable(httpStatus)) {
            return Optional.empty();
        }
        Duration delay = delays.get(attempt - 1);
        long jitterMillis = (long) (delay.toMillis() * MAX_JITTER * ThreadLocalRandom.current().nextDouble());
        Instant scheduled = now.plus(delay).plusMillis(jitterMillis);
        return Optional.of(requestedBySubscriber(httpStatus, retryAfter, now)
                .filter(requested -> requested.isAfter(scheduled))
                .orElse(scheduled));
    }

    private static boolean isRetryable(Integer httpStatus) {
        return httpStatus == null || httpStatus == 408 || httpStatus == 429 || httpStatus >= 500;
    }

    /** Capped at the longest configured delay, so a subscriber can't postpone a delivery indefinitely. */
    private Optional<Instant> requestedBySubscriber(Integer httpStatus, String retryAfter, Instant now) {
        if (retryAfter == null || httpStatus == null || (httpStatus != 429 && httpStatus != 503)) {
            return Optional.empty();
        }
        Instant latest = now.plus(delays.stream().max(Duration::compareTo).orElseThrow());
        return parseRetryAfter(retryAfter.trim(), now, latest).map(requested -> requested.isAfter(latest) ? latest : requested);
    }

    /** Either a number of seconds or an HTTP date; anything else is ignored. */
    private static Optional<Instant> parseRetryAfter(String value, Instant now, Instant latest) {
        try {
            if (value.matches("\\d+")) {
                // More digits than this is beyond any cap, and could overflow.
                return Optional.of(value.length() > 9 ? latest : now.plusSeconds(Long.parseLong(value)));
            }
            return Optional.of(ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
        } catch (DateTimeParseException ex) {
            return Optional.empty();
        }
    }
}
