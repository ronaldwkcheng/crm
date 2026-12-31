package com.ronald.crm.webhook.domain;

public enum WebhookDeliveryStatus {
    /**
     * Not finished: being sent, or waiting for a retry. One that stays like this for longer than the whole
     * retry schedule was lost because the app stopped.
     */
    PENDING,
    /** The subscriber answered with a 2xx status. */
    SUCCEEDED,
    /** Given up on: rejected, or still failing after the last retry. */
    FAILED
}
