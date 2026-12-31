package com.ronald.crm.instance.service;

import com.ronald.crm.instance.web.dto.InstanceResponse;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Re-reads an instance after the write that produced a response has committed. {@link InstanceService}
 * builds its response inside the write's transaction, but workflows run synchronously right after that
 * commit and may update the same instance again -- leaving the response with a stale version that the
 * client's next update would get a 409 for.
 *
 * <p>Must be called outside the write's transaction (hence not a step inside {@code InstanceService}),
 * otherwise no workflow has run yet and this is a no-op.
 *
 * <p>Never throws: the write is already committed, so reporting a failed re-read (e.g. the instance was
 * deleted in the meantime) as a failed write could make a client retry it and create a duplicate. The
 * original response is returned instead.
 */
@Component
@RequiredArgsConstructor
public class InstanceResponseRefresher {

    private static final Logger log = LoggerFactory.getLogger(InstanceResponseRefresher.class);

    private final InstanceService instanceService;

    public InstanceResponse refresh(InstanceResponse written) {
        try {
            return instanceService.get(written.schemaInternalName(), written.id());
        } catch (RuntimeException ex) {
            log.warn("Could not re-read instance after its write committed, returning the write's own response: "
                    + "schema={}, instanceId={}: {}", written.schemaInternalName(), written.id(), ex.getMessage());
            return written;
        }
    }
}
