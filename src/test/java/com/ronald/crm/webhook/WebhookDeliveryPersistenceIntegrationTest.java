package com.ronald.crm.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.ronald.crm.instance.service.InstanceService;
import com.ronald.crm.instance.web.dto.InstanceCreateRequest;
import com.ronald.crm.instance.web.dto.InstanceUpdateRequest;
import com.ronald.crm.webhook.domain.WebhookDelivery;
import com.ronald.crm.webhook.domain.WebhookDeliveryStatus;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.repository.WebhookDeliveryRepository;
import com.ronald.crm.webhook.service.WebhookDeliveryQueue;
import com.ronald.crm.webhook.service.WebhookDeliveryQueue.ClaimedDelivery;
import com.ronald.crm.webhook.service.WebhookDeliveryWorker;
import com.ronald.crm.webhook.service.WebhookService;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Covers what is stored about a delivery and how it is claimed. Not {@code @Transactional}: deliveries
 * are only stored and sent around a real commit, so everything created here is deleted explicitly.
 */
@SpringBootTest
class WebhookDeliveryPersistenceIntegrationTest {

    private record Received(String deliveryId, String body) {
    }

    @Autowired
    private InstanceService instanceService;
    @Autowired
    private WebhookService webhookService;
    @Autowired
    private WebhookDeliveryQueue queue;
    @Autowired
    private WebhookDeliveryWorker worker;
    @Autowired
    private WebhookDeliveryRepository deliveries;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private final List<Long> webhookIds = new ArrayList<>();
    private final List<Long> instanceIds = new ArrayList<>();
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private volatile int responseStatus = 200;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/hook", exchange -> {
            received.add(new Received(exchange.getRequestHeaders().getFirst(WebhookDeliveryWorker.DELIVERY_ID_HEADER),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            if (responseStatus == 302) {
                exchange.getResponseHeaders().add("Location", "/elsewhere");
            }
            if (responseStatus == 429) {
                exchange.getResponseHeaders().add("Retry-After", "301");
            }
            exchange.sendResponseHeaders(responseStatus, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void cleanUp() {
        webhookIds.forEach(webhookService::delete);
        webhookIds.forEach(id -> assertThat(deliveriesTo(id)).isEmpty());
        instanceIds.forEach(id -> instanceService.delete("customer", id, false));
        server.stop(0);
    }

    @Test
    void aSuccessfulDeliveryIsRecordedAndCarriesItsIdAndUtf8Payload() {
        long webhookId = register(WebhookEventType.PROPERTY_VALUE_CHANGED, hookUrl());
        long instanceId = createCustomer();
        instanceService.update("customer", instanceId, new InstanceUpdateRequest(Map.of("lastName", "Šimůnek 張"), 0L));

        WebhookDelivery delivery = awaitFinished(webhookId);
        assertThat(delivery.getStatus()).isEqualTo(WebhookDeliveryStatus.SUCCEEDED);
        assertThat(delivery.getAttemptCount()).isEqualTo(1);
        assertThat(delivery.getLastHttpStatus()).isEqualTo(200);
        assertThat(delivery.getLastError()).isNull();
        assertThat(received).singleElement().satisfies(request -> {
            assertThat(request.deliveryId()).isEqualTo(delivery.getId().toString());
            assertThat(request.body()).contains("\"newValue\":\"Šimůnek 張\"").isEqualTo(delivery.getPayload());
        });
    }

    @Test
    void aRejectionIsRecordedAsFailedWithoutARetry() {
        responseStatus = 400;
        assertFailedWithStatus(400);
    }

    @Test
    void aRedirectIsRecordedAsFailedBecauseItIsNotFollowed() {
        responseStatus = 302;
        assertFailedWithStatus(302);
    }

    @Test
    void anUnreachableSubscriberIsRetriedAndHasNoStatus() {
        long webhookId = register(WebhookEventType.INSTANCE_CREATED, "http://127.0.0.1:1/unreachable");
        createCustomer();

        WebhookDelivery delivery = awaitFailedAttempt(webhookId, 1);
        assertThat(delivery.getStatus()).isEqualTo(WebhookDeliveryStatus.PENDING);
        assertThat(delivery.getNextAttemptAt()).isAfter(Instant.now());
        assertThat(delivery.getLastHttpStatus()).isNull();
    }

    @Test
    void anUnusableUrlIsRecordedAsFailedWithoutARetry() {
        long webhookId = register(WebhookEventType.INSTANCE_CREATED, "http://localhost/{unresolved}");
        createCustomer();

        WebhookDelivery delivery = awaitFinished(webhookId);
        assertThat(delivery.getStatus()).isEqualTo(WebhookDeliveryStatus.FAILED);
        assertThat(delivery.getLastHttpStatus()).isNull();
        assertThat(delivery.getLastError()).contains("unresolved");
    }

    @Test
    void aTemporaryFailureIsRetriedUnderTheSameIdUntilItSucceeds() {
        responseStatus = 503;
        long webhookId = register(WebhookEventType.INSTANCE_CREATED, hookUrl());
        createCustomer();

        WebhookDelivery delivery = awaitFailedAttempt(webhookId, 1);
        assertThat(delivery.getStatus()).isEqualTo(WebhookDeliveryStatus.PENDING);
        assertThat(delivery.getLastHttpStatus()).isEqualTo(503);
        assertThat(queue.findDueIds(Integer.MAX_VALUE)).doesNotContain(delivery.getId());

        sendNow(delivery);
        delivery = awaitFailedAttempt(webhookId, 2);
        responseStatus = 200;
        sendNow(delivery);

        delivery = awaitFinished(webhookId);
        assertThat(delivery.getStatus()).isEqualTo(WebhookDeliveryStatus.SUCCEEDED);
        assertThat(delivery.getAttemptCount()).isEqualTo(3);
        assertThat(delivery.getLastError()).isNull();
        assertThat(received).hasSize(3).containsOnly(new Received(delivery.getId().toString(), delivery.getPayload()));
    }

    @Test
    void aDeliveryIsGivenUpAfterItsLastRetryFails() {
        responseStatus = 500;
        long webhookId = register(WebhookEventType.INSTANCE_DELETED, hookUrl());
        // The configured schedule has 3 retries, so attempt 4 is the last one.
        sendNow(store(webhookId, Instant.now(), 0));
        sendNow(awaitFailedAttempt(webhookId, 1));
        sendNow(awaitFailedAttempt(webhookId, 2));
        sendNow(awaitFailedAttempt(webhookId, 3));

        WebhookDelivery delivery = awaitFinished(webhookId);
        assertThat(delivery.getStatus()).isEqualTo(WebhookDeliveryStatus.FAILED);
        assertThat(delivery.getAttemptCount()).isEqualTo(4);
        assertThat(received).hasSize(4);
    }

    @Test
    void theSubscribersRetryAfterIsRespected() {
        responseStatus = 429;
        long webhookId = register(WebhookEventType.INSTANCE_CREATED, hookUrl());
        Instant before = Instant.now();
        createCustomer();

        assertThat(awaitFailedAttempt(webhookId, 1).getNextAttemptAt()).isAfterOrEqualTo(before.plusSeconds(300));
    }

    @Test
    void aRolledBackWriteLeavesNoDelivery() {
        long webhookId = register(WebhookEventType.INSTANCE_CREATED, hookUrl());

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            instanceService.create("customer", new InstanceCreateRequest(Map.of("firstName", "Never", "lastName", "Saved")));
            status.setRollbackOnly();
        });

        assertThat(deliveriesTo(webhookId)).isEmpty();
    }

    @Test
    void aDeliveryWhoseSenderDisappearedIsSentAgainOnceItsClaimExpires() {
        long webhookId = register(WebhookEventType.INSTANCE_DELETED, hookUrl());
        WebhookDelivery abandoned = store(webhookId, Instant.now().plusSeconds(60), 1);

        assertThat(queue.findDueIds(Integer.MAX_VALUE)).doesNotContain(abandoned.getId());
        worker.submit(List.of(abandoned.getId()));
        await().during(Duration.ofMillis(300)).untilAsserted(() -> assertThat(received).isEmpty());

        abandoned.setNextAttemptAt(Instant.now().minusSeconds(1));
        deliveries.save(abandoned);
        assertThat(queue.findDueIds(Integer.MAX_VALUE)).contains(abandoned.getId());
        worker.submit(List.of(abandoned.getId()));

        WebhookDelivery delivery = awaitFinished(webhookId);
        assertThat(delivery.getStatus()).isEqualTo(WebhookDeliveryStatus.SUCCEEDED);
        assertThat(delivery.getAttemptCount()).isEqualTo(2);
    }

    @Test
    void onlyOneOfSeveralConcurrentClaimsSucceeds() throws Exception {
        long webhookId = register(WebhookEventType.INSTANCE_DELETED, hookUrl());
        Long id = store(webhookId, Instant.now().minusSeconds(1), 0).getId();

        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            List<Callable<Boolean>> claims = java.util.Collections.nCopies(8, () -> {
                try {
                    return queue.claim(id).isPresent();
                } catch (org.springframework.dao.ConcurrencyFailureException lostRace) {
                    return false;
                }
            });
            int won = 0;
            for (var claim : threads.invokeAll(claims)) {
                won += claim.get() ? 1 : 0;
            }
            assertThat(won).isEqualTo(1);
        }
    }

    @Test
    void anAttemptThatLostItsClaimCannotOverwriteTheLaterOne() {
        long webhookId = register(WebhookEventType.INSTANCE_DELETED, hookUrl());
        WebhookDelivery stored = store(webhookId, Instant.now().minusSeconds(1), 1);
        ClaimedDelivery current = queue.claim(stored.getId()).orElseThrow();
        ClaimedDelivery expired = new ClaimedDelivery(current.id(), current.attempt() - 1, current.webhookId(),
                current.url(), current.eventType(), current.payload());

        assertThat(queue.recordFailure(expired, null, "too late", null)).isFalse();
        assertThat(queue.recordSuccess(current, 200)).isTrue();
        assertThat(awaitFinished(webhookId).getStatus()).isEqualTo(WebhookDeliveryStatus.SUCCEEDED);
    }

    @Test
    void aDeliveryWhoseWebhookIsGoneIsDiscarded() {
        long webhookId = register(WebhookEventType.INSTANCE_DELETED, hookUrl());
        webhookService.delete(webhookIds.removeLast());
        Long orphan = store(webhookId, Instant.now().minusSeconds(1), 0).getId();

        Optional<ClaimedDelivery> claimed = queue.claim(orphan);

        assertThat(claimed).isEmpty();
        assertThat(deliveries.existsById(orphan)).isFalse();
    }

    private void assertFailedWithStatus(int status) {
        long webhookId = register(WebhookEventType.INSTANCE_CREATED, hookUrl());
        createCustomer();

        WebhookDelivery delivery = awaitFinished(webhookId);
        assertThat(delivery.getStatus()).isEqualTo(WebhookDeliveryStatus.FAILED);
        assertThat(delivery.getLastHttpStatus()).isEqualTo(status);
        assertThat(delivery.getLastError()).isNotBlank();
    }

    /** Makes a delivery due and sends it, standing in for time passing and the poll. */
    private void sendNow(WebhookDelivery delivery) {
        delivery.setNextAttemptAt(Instant.now().minusSeconds(1));
        deliveries.save(delivery);
        worker.submit(List.of(delivery.getId()));
    }

    /**
     * Waits for the attempt's outcome, not just its claim, which already counts the attempt. A claimed
     * delivery is recognizable by being due exactly one 60-second lease after its last update.
     */
    private WebhookDelivery awaitFailedAttempt(long webhookId, int attempt) {
        return await().atMost(Duration.ofSeconds(10)).until(() -> deliveriesTo(webhookId),
                found -> found.size() == 1 && found.getFirst().getAttemptCount() == attempt
                        && found.getFirst().getLastError() != null
                        && Duration.between(found.getFirst().getLastUpdatedDate(), found.getFirst().getNextAttemptAt())
                                .compareTo(Duration.ofSeconds(60)) != 0).getFirst();
    }

    private WebhookDelivery awaitFinished(long webhookId) {
        return await().atMost(Duration.ofSeconds(10)).until(() -> deliveriesTo(webhookId),
                found -> found.size() == 1 && found.getFirst().getStatus() != WebhookDeliveryStatus.PENDING).getFirst();
    }

    private List<WebhookDelivery> deliveriesTo(long webhookId) {
        return deliveries.findAll().stream().filter(d -> d.getWebhookId() == webhookId).toList();
    }

    private WebhookDelivery store(long webhookId, Instant nextAttemptAt, int attemptCount) {
        WebhookDelivery delivery = new WebhookDelivery();
        delivery.setWebhookId(webhookId);
        delivery.setEventType(WebhookEventType.INSTANCE_DELETED);
        delivery.setPayload("{}");
        delivery.setNextAttemptAt(nextAttemptAt);
        delivery.setAttemptCount(attemptCount);
        return deliveries.save(delivery);
    }

    private long register(WebhookEventType eventType, String url) {
        long id = webhookService.create(new WebhookCreateRequest(eventType, url, "customer")).id();
        webhookIds.add(id);
        return id;
    }

    private long createCustomer() {
        long id = instanceService.create("customer", new InstanceCreateRequest(Map.of("firstName", "Ada", "lastName", "Lovelace"))).id();
        instanceIds.add(id);
        return id;
    }

    private String hookUrl() {
        return "http://localhost:" + server.getAddress().getPort() + "/hook";
    }
}
