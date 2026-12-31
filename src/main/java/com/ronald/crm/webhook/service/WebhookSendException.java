package com.ronald.crm.webhook.service;

import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** One failed attempt to send a webhook delivery. */
class WebhookSendException extends RuntimeException {

    private final Integer httpStatus;
    private final boolean temporary;

    private WebhookSendException(Integer httpStatus, boolean temporary, String message, Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
        this.temporary = temporary;
    }

    static WebhookSendException ofStatus(int httpStatus, String message, Throwable cause) {
        return new WebhookSendException(httpStatus, httpStatus == 408 || httpStatus == 429 || httpStatus >= 500, message, cause);
    }

    static WebhookSendException of(RuntimeException cause) {
        if (cause instanceof RestClientResponseException response) {
            return ofStatus(response.getStatusCode().value(), response.getMessage(), response);
        }
        // Any other client exception is an I/O problem (timeout, connection refused). Everything else means
        // no request could even be made, e.g. for an unusable URL.
        return new WebhookSendException(null, cause instanceof RestClientException, cause.toString(), cause);
    }

    /** Null when there was no response. */
    Integer httpStatus() {
        return httpStatus;
    }

    /** Whether the same request may succeed later: no response, 408, 429 or 5xx. */
    boolean isTemporary() {
        return temporary;
    }
}
