package com.ronald.crm.webhook.domain;

public enum WebhookDeliveryStatus {
    /** Not finished: waiting to be sent or sent again, or being sent right now (see {@link WebhookDelivery#getNextAttemptAt()}). */
    PENDING,
    /** The subscriber answered with a 2xx status. */
    SUCCEEDED,
    /** Given up on; never sent again. */
    FAILED
}
