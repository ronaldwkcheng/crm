package com.ronald.crm.webhook.service;

import java.lang.reflect.Method;
import org.springframework.resilience.retry.MethodRetryPredicate;

/** Limits {@link WebhookSender}'s retries to failures that may go away on their own. */
class TemporaryWebhookFailurePredicate implements MethodRetryPredicate {

    @Override
    public boolean shouldRetry(Method method, Throwable failure) {
        return failure instanceof WebhookSendException sendFailure && sendFailure.isTemporary();
    }
}
