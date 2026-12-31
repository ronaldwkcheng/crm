package com.ronald.crm.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.ronald.crm.webhook.domain.WebhookDelivery;
import com.ronald.crm.webhook.domain.WebhookDeliveryStatus;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.repository.WebhookDeliveryRepository;
import com.ronald.crm.webhook.service.WebhookService;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * The scheduled poll sends a due delivery nobody triggered, e.g. one left over from before a restart.
 * Uses its own in-memory database, since polling the shared one would send other tests' deliveries.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:webhook-polling",
        "crm.webhook.polling-enabled=true",
        "crm.webhook.poll-interval=PT0.2S"
})
class WebhookDeliveryPollingIntegrationTest {

    @Autowired
    private WebhookService webhookService;

    @Autowired
    private WebhookDeliveryRepository deliveries;

    @Test
    void aLeftOverDeliveryIsSentByThePoll() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/hook", exchange -> {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            WebhookDelivery delivery = new WebhookDelivery();
            delivery.setWebhookId(webhookService.create(new WebhookCreateRequest(WebhookEventType.INSTANCE_CREATED,
                    "http://localhost:" + server.getAddress().getPort() + "/hook", null)).id());
            delivery.setEventType(WebhookEventType.INSTANCE_CREATED);
            delivery.setPayload("{}");
            delivery.setNextAttemptAt(Instant.now());
            Long id = deliveries.save(delivery).getId();

            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(deliveries.findById(id).orElseThrow())
                    .returns(WebhookDeliveryStatus.SUCCEEDED, WebhookDelivery::getStatus)
                    .returns(204, WebhookDelivery::getLastHttpStatus));
        } finally {
            server.stop(0);
        }
    }
}
