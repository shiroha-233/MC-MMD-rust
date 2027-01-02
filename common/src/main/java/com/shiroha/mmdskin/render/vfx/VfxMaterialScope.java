package com.shiroha.mmdskin.render.vfx;

/**
 * Thread-local scope carrying the current model's immutable {@link VfxMaterialSnapshot}
 * across main, outline, skin-glow, style-depth, and shadow passes.
 */
public final class VfxMaterialScope implements AutoCloseable {
    private static final ThreadLocal<VfxMaterialSnapshot> CURRENT = new ThreadLocal<>();

    private final VfxMaterialSnapshot previous;
    private boolean closed;

    private VfxMaterialScope(VfxMaterialSnapshot previous) {
        this.previous = previous;
    }

    public static VfxMaterialScope open(VfxMaterialSnapshot snapshot) {
        VfxMaterialSnapshot prev = CURRENT.get();
        if (snapshot == null || snapshot.isEmpty()) {
            CURRENT.remove();
        } else {
            CURRENT.set(snapshot);
        }
        return new VfxMaterialScope(prev);
    }

    public static VfxMaterialSnapshot current() {
        return CURRENT.get();
    }

    public static VfxMaterialSnapshot.MaterialOverride resolve(int materialIndex) {
        VfxMaterialSnapshot snap = CURRENT.get();
        return snap == null ? null : snap.resolve(materialIndex);
    }

    public static boolean hasNonOpacityOverride() {
        VfxMaterialSnapshot snap = CURRENT.get();
        return snap != null && snap.hasNonOpacityOverride();
    }

    public static boolean hasActiveDissolve() {
        VfxMaterialSnapshot snap = CURRENT.get();
        return snap != null && snap.hasDissolve();
    }

    public static boolean isAdditiveProp() {
        VfxMaterialSnapshot snap = CURRENT.get();
        return snap != null && snap.isAdditiveProp();
    }

    public static boolean isForcedAlphaProp() {
        VfxMaterialSnapshot snap = CURRENT.get();
        return snap != null && snap.isForcedAlphaProp();
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }
}
