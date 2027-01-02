package com.shiroha.mmdskin.vfx;

import java.util.Objects;

/** Monotonically sequenced one-shot event pulse emitted by the client tick adapter. */
public record VfxEventPulse(
        long seq,
        VfxManifest.EventSignal event,
        double timeSeconds,
        String hookIdentity
) {
    public VfxEventPulse {
        Objects.requireNonNull(event, "event");
        if (!Double.isFinite(timeSeconds)) {
            throw new IllegalArgumentException("timeSeconds must be finite");
        }
    }
}
