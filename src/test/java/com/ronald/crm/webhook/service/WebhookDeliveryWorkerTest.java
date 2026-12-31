package com.ronald.crm.webhook.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class WebhookDeliveryWorkerTest {

    private final WebhookDeliveryQueue queue = mock(WebhookDeliveryQueue.class);
    private final WebhookRetryPolicy retryPolicy = new WebhookRetryPolicy(List.of());

    @Test
    void thePollAttemptsEveryDueDelivery() {
        when(queue.findDueIds(anyInt())).thenReturn(List.of(1L, 2L));
        when(queue.claim(1L)).thenReturn(Optional.empty());
        when(queue.claim(2L)).thenReturn(Optional.empty());

        new WebhookDeliveryWorker(queue, retryPolicy, mock(RestClient.class), Runnable::run).pollDueDeliveries();

        verify(queue).claim(1L);
        verify(queue).claim(2L);
    }

    @Test
    void aFullExecutorLeavesDeliveriesUnclaimedForTheNextPoll() {
        WebhookDeliveryWorker worker = new WebhookDeliveryWorker(queue, retryPolicy, mock(RestClient.class), task -> {
            throw new RejectedExecutionException("full");
        });

        assertThatCode(() -> worker.submit(List.of(1L))).doesNotThrowAnyException();
        verify(queue, never()).claim(1L);
    }
}
