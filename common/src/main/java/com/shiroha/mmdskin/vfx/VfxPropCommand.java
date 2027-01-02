package com.shiroha.mmdskin.vfx;

/**
 * Deterministic lifecycle commands produced by {@link VfxInstance} for prop controllers,
 * particle emitters, and pure-Java tests.
 */
public sealed interface VfxPropCommand permits
        VfxPropCommand.OpenProp,
        VfxPropCommand.SeekProp,
        VfxPropCommand.SetAlpha,
        VfxPropCommand.ReleaseProp,
        VfxPropCommand.DisposeProp,
        VfxPropCommand.CancelLateTask,
        VfxPropCommand.TriggerBurst {

    PropKey propKey();
    long generation();
    double timeSeconds();

    /** Opens/acquires the prop instance and (optionally) prepares its VMD animation layer. */
    record OpenProp(PropKey propKey, long generation, double timeSeconds, String animationFile)
            implements VfxPropCommand { }

    /** Seeks the prop's animation layer to an exact continuous frame. */
    record SeekProp(PropKey propKey, long generation, double timeSeconds, double frame)
            implements VfxPropCommand { }

    /** Updates the prop's independent global alpha envelope. */
    record SetAlpha(PropKey propKey, long generation, double timeSeconds, float alpha)
            implements VfxPropCommand { }

    /** Releases the prop instance at normal fade_out completion. */
    record ReleaseProp(PropKey propKey, long generation, double timeSeconds, String reason)
            implements VfxPropCommand { }

    /** Immediately disposes the prop instance (hook switch, world switch, reload, owner dispose). */
    record DisposeProp(PropKey propKey, long generation, double timeSeconds, String reason)
            implements VfxPropCommand { }

    /** Cancels or rejects a late-arriving async load result belonging to an invalidated generation. */
    record CancelLateTask(PropKey propKey, long generation, double timeSeconds, String reason)
            implements VfxPropCommand { }

    /** Fires a one-shot particle burst with optional age offset for valid late-ready sub-models. */
    record TriggerBurst(PropKey propKey, long generation, double timeSeconds, int count, double ageOffsetSeconds)
            implements VfxPropCommand { }
}
