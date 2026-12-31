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
import com.ronald.crm.webhook.service.WebhookDispatchService;
import com.ronald.crm.webhook.service.WebhookSender;
import com.ronald.crm.webhook.service.WebhookService;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Covers retrying and recording of webhook deliveries, on a schedule shaped like the real one (third wait
 * capped by max-delay) but in milliseconds. Not {@code @Transactional}: webhooks only fire after a real
 * commit, so everything created here is deleted explicitly.
 */
@SpringBootTest(properties = {
        "crm.webhook.retry.delay=100ms",
        "crm.webhook.retry.multiplier=4",
        "crm.webhook.retry.max-delay=300ms",
        "crm.webhook.retry.jitter=0ms"
})
class WebhookRetryIntegrationTest {

    private record Received(String deliveryId, String body, long atNanos) {
    }

    @Autowired
    private InstanceService instanceService;
    @Autowired
    private WebhookService webhookService;
    @Autowired
    private WebhookDispatchService dispatchService;
    @Autowired
    private WebhookDeliveryRepository deliveries;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private final List<Long> webhookIds = new ArrayList<>();
    private final List<Long> instanceIds = new ArrayList<>();
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private final Queue<Integer> nextStatuses = new ConcurrentLinkedQueue<>();
    private volatile int status = 200;
    private HttpServer server;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/hook", exchange -> {
            received.add(new Received(exchange.getRequestHeaders().getFirst(WebhookSender.DELIVERY_ID_HEADER),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), System.nanoTime()));
            Integer next = nextStatuses.poll();
            exchange.sendResponseHeaders(next != null ? next : status, -1);
            exchange.close();
        });
        server.createContext("/healthy", exchange -> {
            exchange.sendResponseHeaders(200, -1);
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
    void aSuccessfulDeliveryIsRecordedWithTheIdAndPayloadThatWereSent() {
        long webhookId = register(WebhookEventType.PROPERTY_VALUE_CHANGED, url("/hook"));
        long instanceId = createCustomer();
        instanceService.update("customer", instanceId, new InstanceUpdateRequest(Map.of("lastName", "Šimůnek 張"), 0L));

        WebhookDelivery delivery = awaitFinished(webhookId);
        assertOutcome(delivery, WebhookDeliveryStatus.SUCCEEDED, 1, 200);
        assertThat(delivery.getLastError()).isNull();
        assertThat(received).singleElement().satisfies(request -> {
            assertThat(request.deliveryId()).isEqualTo(delivery.getId().toString());
            assertThat(request.body()).contains("\"newValue\":\"Šimůnek 張\"").isEqualTo(delivery.getPayload());
        });
    }

    @Test
    void temporaryFailuresAreRetriedAsTheSameDeliveryUntilItSucceeds() {
        nextStatuses.addAll(List.of(503, 429, 408));
        long webhookId = register(WebhookEventType.INSTANCE_CREATED, url("/hook"));
        createCustomer();

        WebhookDelivery delivery = awaitFinished(webhookId);
        assertOutcome(delivery, WebhookDeliveryStatus.SUCCEEDED, 4, 200);
        assertThat(delivery.getLastError()).isNull();
        assertThat(received).hasSize(4)
                .allMatch(request -> request.deliveryId().equals(delivery.getId().toString()))
                .allMatch(request -> request.body().equals(delivery.getPayload()));
    }

    @Test
    void aDeliveryIsGivenUpAfterFourAttemptsWithIncreasingWaits() {
        status = 500;
        long webhookId = register(WebhookEventType.INSTANCE_CREATED, url("/hook"));
        createCustomer();

        WebhookDelivery delivery = awaitFinished(webhookId);
        assertOutcome(delivery, WebhookDeliveryStatus.FAILED, 4, 500);
        assertThat(delivery.getLastError()).isNotBlank();
        assertThat(received).hasSize(4);
        assertThat(waitBeforeAttempt(2)).isBetween(Duration.ofMillis(95), Duration.ofMillis(295));
        assertThat(waitBeforeAttempt(3)).isGreaterThanOrEqualTo(Duration.ofMillis(295));
        assertThat(waitBeforeAttempt(4)).isGreaterThanOrEqualTo(Duration.ofMillis(295));
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 400, 404, 410})
    void aRejectionIsNotRetried(int rejection) {
        status = rejection;
        long webhookId = register(WebhookEventType.INSTANCE_CREATED, url("/hook"));
        createCustomer();

        assertOutcome(awaitFinished(webhookId), WebhookDeliveryStatus.FAILED, 1, rejection);
    }

    @Test
    void anUnreachableSubscriberIsRetriedAndHasNoHttpStatus() {
        long webhookId = register(WebhookEventType.INSTANCE_CREATED, "http://127.0.0.1:1/unreachable");
        createCustomer();

        assertOutcome(awaitFinished(webhookId), WebhookDeliveryStatus.FAILED, 4, null);
    }

    @Test
    void anUnusableUrlIsNotRetried() {
        long webhookId = register(WebhookEventType.INSTANCE_CREATED, "http://localhost/{unresolved}");
        createCustomer();

        WebhookDelivery delivery = awaitFinished(webhookId);
        assertOutcome(delivery, WebhookDeliveryStatus.FAILED, 1, null);
        assertThat(delivery.getLastError()).contains("unresolved");
    }

    @Test
    void retriesStopWhenTheWebhookIsDeleted() {
        status = 500;
        long webhookId = register(WebhookEventType.INSTANCE_CREATED, url("/hook"));
        createCustomer();
        await().atMost(Duration.ofSeconds(10)).until(() -> !received.isEmpty());

        webhookService.delete(webhookId);
        webhookIds.remove(webhookId);
        int receivedAtDeletion = received.size();

        // One attempt may already be under way when the webhook is deleted; the full schedule takes 700ms.
        await().during(Duration.ofMillis(900)).atMost(Duration.ofSeconds(5))
                .until(() -> received.size() <= Math.min(receivedAtDeletion + 1, 3));
    }

    @Test
    void manyDeliveriesWaitingForARetryDoNotHoldUpAnotherSubscriber() {
        status = 500;
        long failing = register(WebhookEventType.INSTANCE_DELETED, url("/hook"));
        long healthy = register(WebhookEventType.INSTANCE_CREATED, url("/healthy"));

        // More than can be sent at once, so this only passes if waiting deliveries don't count as sending.
        for (int i = 0; i < 60; i++) {
            dispatchService.dispatch(WebhookEventType.INSTANCE_DELETED, "customer", Map.of("n", i));
        }
        createCustomer();

        assertOutcome(awaitFinished(healthy), WebhookDeliveryStatus.SUCCEEDED, 1, 200);
        assertThat(deliveriesTo(failing)).anyMatch(d -> d.getStatus() == WebhookDeliveryStatus.PENDING);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(deliveriesTo(failing)).hasSize(60)
                .allMatch(d -> d.getStatus() == WebhookDeliveryStatus.FAILED && d.getAttemptCount() == 4));
    }

    @Test
    void aRolledBackWriteLeavesNoDelivery() {
        long webhookId = register(WebhookEventType.INSTANCE_CREATED, url("/hook"));

        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            instanceService.create("customer", new InstanceCreateRequest(Map.of("firstName", "Never", "lastName", "Saved")));
            tx.setRollbackOnly();
        });

        await().during(Duration.ofMillis(300)).until(() -> deliveriesTo(webhookId).isEmpty() && received.isEmpty());
    }

    private static void assertOutcome(WebhookDelivery delivery, WebhookDeliveryStatus status, int attempts, Integer httpStatus) {
        assertThat(delivery.getStatus()).isEqualTo(status);
        assertThat(delivery.getAttemptCount()).isEqualTo(attempts);
        assertThat(delivery.getLastHttpStatus()).isEqualTo(httpStatus);
    }

    private Duration waitBeforeAttempt(int attempt) {
        return Duration.ofNanos(received.get(attempt - 1).atNanos() - received.get(attempt - 2).atNanos());
    }

    private WebhookDelivery awaitFinished(long webhookId) {
        return await().atMost(Duration.ofSeconds(15)).until(() -> deliveriesTo(webhookId),
                found -> found.size() == 1 && found.getFirst().getStatus() != WebhookDeliveryStatus.PENDING).getFirst();
    }

    private List<WebhookDelivery> deliveriesTo(long webhookId) {
        return deliveries.findAll().stream().filter(d -> d.getWebhookId() == webhookId).toList();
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

    private String url(String path) {
        return "http://localhost:" + server.getAddress().getPort() + path;
    }
}
