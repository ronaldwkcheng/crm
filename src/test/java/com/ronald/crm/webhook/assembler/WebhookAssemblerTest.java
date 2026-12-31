package com.ronald.crm.webhook.assembler;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WebhookAssemblerTest {

    private final WebhookAssembler assembler = new WebhookAssembler();

    @Test
    void nullInputMapsToNull() {
        assertThat(assembler.toEntity(null)).isNull();
        assertThat(assembler.toResponse(null)).isNull();
    }
}
