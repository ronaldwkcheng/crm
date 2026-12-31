package com.ronald.crm.instance.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ronald.crm.common.exception.NotFoundException;
import com.ronald.crm.instance.web.dto.InstanceResponse;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class InstanceResponseRefresherTest {

    private final InstanceService instanceService = mock(InstanceService.class);
    private final InstanceResponseRefresher refresher = new InstanceResponseRefresher(instanceService);
    private final InstanceResponse written = new InstanceResponse(7L, "customer", Instant.EPOCH, Instant.EPOCH, 0L, Map.of());

    @Test
    void returnsTheCurrentStateOfTheWrittenInstance() {
        InstanceResponse current = new InstanceResponse(7L, "customer", Instant.EPOCH, Instant.EPOCH, 1L, Map.of("flag", "x"));
        when(instanceService.get("customer", 7L)).thenReturn(current);

        assertThat(refresher.refresh(written)).isSameAs(current);
    }

    @Test
    void fallsBackToTheWriteResponseWhenTheInstanceIsAlreadyGone() {
        when(instanceService.get("customer", 7L)).thenThrow(new NotFoundException("gone"));

        assertThat(refresher.refresh(written)).isSameAs(written);
    }
}
