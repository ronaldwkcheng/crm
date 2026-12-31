package com.ronald.crm.instance.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class WorkflowChainContextTest {

    @Test
    void isEmptyOutsideAWorkflowAndRestoredAfterNestedRuns() {
        assertThat(WorkflowChainContext.current()).isEmpty();
        WorkflowChainContext.runWith(List.of(1L), () -> {
            WorkflowChainContext.runWith(List.of(1L, 2L), () -> assertThat(WorkflowChainContext.current()).containsExactly(1L, 2L));
            assertThat(WorkflowChainContext.current()).containsExactly(1L);
        });
        assertThat(WorkflowChainContext.current()).isEmpty();
    }

    @Test
    void isClearedWhenTheActionThrows() {
        assertThatThrownBy(() -> WorkflowChainContext.runWith(List.of(1L), () -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class).hasMessage("boom");
        assertThat(WorkflowChainContext.current()).isEmpty();
    }

    @Test
    void reachesAnotherThreadOnlyWhenHandedOverExplicitly() {
        WorkflowChainContext.runWith(List.of(1L), () -> {
            assertThat(CompletableFuture.supplyAsync(WorkflowChainContext::current).join()).isEmpty();

            List<Long> captured = WorkflowChainContext.current();
            CompletableFuture.runAsync(() -> WorkflowChainContext.runWith(captured,
                    () -> assertThat(WorkflowChainContext.current()).containsExactly(1L))).join();
        });
    }
}
