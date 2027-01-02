package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.render.material.ProgramSamplerLayout;
import org.lwjgl.opengl.GL46C;

import java.util.HashMap;
import java.util.Map;

/**
 * Binds dynamic VFX uniforms and up to 3 sampler units ({@code VfxEmissionMask0/1}, {@code VfxDissolveMap})
 * via {@link ProgramSamplerLayout#effectUnits(int, int[], int)} AFTER {@code MaterialShaderBinding},
 * {@code SphereTextureBinding}, and {@code FxMaterialBinding}.
 * <p>
 * When {@link VfxMaterialScope#current()} is {@code null} or the active program lacks {@code VfxEnabled},
 * opening and applying are fast no-ops with zero texture-unit allocations.
 */
public final class VfxMaterialBinding implements AutoCloseable {
    private static final Map<Integer, Locations> CACHE = new HashMap<>();

    private record Locations(
            int enabled,
            int unlit,
            int uvOffset,
            int emissionColor,
            int emissionMaskCount,
            int emissionMask0,
            int emissionMaskColor0,
            int emissionMask1,
            int emissionMaskColor1,
            int dissolveEnabled,
            int dissolveMap,
            int dissolveThreshold,
            int dissolveEdgeWidth,
            int dissolveEdgeColor
    ) { }

    public static void forget(int program) {
        CACHE.remove(program);
    }

    private static Locations locationsFor(int program) {
        if (program <= 0) {
            return null;
        }
        Locations cached = CACHE.get(program);
        if (cached != null) {
            return cached;
        }
        int enabled = GL46C.glGetUniformLocation(program, "VfxEnabled");
        Locations loc = new Locations(
                enabled,
                enabled >= 0 ? GL46C.glGetUniformLocation(program, "VfxUnlit") : -1,
                enabled >= 0 ? GL46C.glGetUniformLocation(program, "VfxUvOffset") : -1,
                enabled >= 0 ? GL46C.glGetUniformLocation(program, "VfxEmissionColor") : -1,
                enabled >= 0 ? GL46C.glGetUniformLocation(program, "VfxEmissionMaskCount") : -1,
                enabled >= 0 ? GL46C.glGetUniformLocation(program, "VfxEmissionMask0") : -1,
                enabled >= 0 ? GL46C.glGetUniformLocation(program, "VfxEmissionMaskColor0") : -1,
                enabled >= 0 ? GL46C.glGetUniformLocation(program, "VfxEmissionMask1") : -1,
                enabled >= 0 ? GL46C.glGetUniformLocation(program, "VfxEmissionMaskColor1") : -1,
                enabled >= 0 ? GL46C.glGetUniformLocation(program, "VfxDissolveEnabled") : -1,
                enabled >= 0 ? GL46C.glGetUniformLocation(program, "VfxDissolveMap") : -1,
                enabled >= 0 ? GL46C.glGetUniformLocation(program, "VfxDissolveThreshold") : -1,
                enabled >= 0 ? GL46C.glGetUniformLocation(program, "VfxDissolveEdgeWidth") : -1,
                enabled >= 0 ? GL46C.glGetUniformLocation(program, "VfxDissolveEdgeColor") : -1);
        if (CACHE.size() < 128) {
            CACHE.put(program, loc);
        }
        return loc;
    }

    private final VfxMaterialSnapshot snapshot;
    private final Locations loc;
    private final int unitMask0;
    private final int unitMask1;
    private final int unitDissolve;
    private final int prevTex0, prevSampler0;
    private final int prevTex1, prevSampler1;
    private final int prevTexD, prevSamplerD;
    private boolean closed;

    public VfxMaterialBinding() {
        this.snapshot = VfxMaterialScope.current();
        if (snapshot == null || snapshot.isEmpty()) {
            this.loc = null;
            this.unitMask0 = this.unitMask1 = this.unitDissolve = -1;
            this.prevTex0 = this.prevSampler0 = this.prevTex1 = this.prevSampler1 = this.prevTexD = this.prevSamplerD = 0;
            return;
        }
        int program = GL46C.glGetInteger(GL46C.GL_CURRENT_PROGRAM);
        Locations found = locationsFor(program);
        if (found == null || found.enabled < 0) {
            this.loc = null;
            this.unitMask0 = this.unitMask1 = this.unitDissolve = -1;
            this.prevTex0 = this.prevSampler0 = this.prevTex1 = this.prevSampler1 = this.prevTexD = this.prevSamplerD = 0;
            return;
        }
        this.loc = found;

        boolean needMask0 = found.emissionMask0 >= 0;
        boolean needMask1 = found.emissionMask1 >= 0;
        boolean needDissolve = found.dissolveMap >= 0 && snapshot.hasDissolve();
        int needed = (needMask0 ? 1 : 0) + (needMask1 ? 1 : 0) + (needDissolve ? 1 : 0);
        int[] own = new int[]{found.emissionMask0, found.emissionMask1, found.dissolveMap};
        int[] units = needed > 0 ? ProgramSamplerLayout.effectUnits(program, own, needed) : new int[0];

        int idx = 0;
        this.unitMask0 = needMask0 && idx < units.length ? units[idx++] : -1;
        this.unitMask1 = needMask1 && idx < units.length ? units[idx++] : -1;
        this.unitDissolve = needDissolve && idx < units.length ? units[idx++] : -1;

        int activeTex = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
        int[] saved0 = captureUnit(this.unitMask0);
        int[] saved1 = captureUnit(this.unitMask1);
        int[] savedD = captureUnit(this.unitDissolve);
        GL46C.glActiveTexture(activeTex);
        this.prevTex0 = saved0[0];
        this.prevSampler0 = saved0[1];
        this.prevTex1 = saved1[0];
        this.prevSampler1 = saved1[1];
        this.prevTexD = savedD[0];
        this.prevSamplerD = savedD[1];

        if (unitMask0 >= 0) GL46C.glUniform1i(found.emissionMask0, unitMask0);
        if (unitMask1 >= 0) GL46C.glUniform1i(found.emissionMask1, unitMask1);
        if (unitDissolve >= 0) GL46C.glUniform1i(found.dissolveMap, unitDissolve);
        GL46C.glUniform1i(found.enabled, 0);
        if (found.unlit >= 0) GL46C.glUniform1i(found.unlit, snapshot.unlit() ? 1 : 0);
        if (found.dissolveEnabled >= 0) GL46C.glUniform1i(found.dissolveEnabled, 0);
    }

    public boolean isActive() {
        return loc != null;
    }

    public void apply(int materialId) {
        if (loc == null) {
            return;
        }
        VfxMaterialSnapshot.MaterialOverride ov = snapshot.resolve(materialId);
        if (ov == null && !snapshot.unlit()) {
            GL46C.glUniform1i(loc.enabled, 0);
            if (loc.dissolveEnabled >= 0) GL46C.glUniform1i(loc.dissolveEnabled, 0);
            return;
        }

        GL46C.glUniform1i(loc.enabled, 1);
        if (loc.unlit >= 0) {
            GL46C.glUniform1i(loc.unlit, (snapshot.unlit() || (ov != null && ov.unlit())) ? 1 : 0);
        }
        if (ov == null) {
            if (loc.uvOffset >= 0) GL46C.glUniform2f(loc.uvOffset, 0.0f, 0.0f);
            if (loc.emissionColor >= 0) GL46C.glUniform3f(loc.emissionColor, 0.0f, 0.0f, 0.0f);
            if (loc.emissionMaskCount >= 0) GL46C.glUniform1i(loc.emissionMaskCount, 0);
            if (loc.dissolveEnabled >= 0) GL46C.glUniform1i(loc.dissolveEnabled, 0);
            return;
        }

        if (loc.uvOffset >= 0) {
            GL46C.glUniform2f(loc.uvOffset, ov.uvOffsetX(), ov.uvOffsetY());
        }
        if (loc.emissionColor >= 0) {
            GL46C.glUniform3f(loc.emissionColor, ov.baseEmissionR(), ov.baseEmissionG(), ov.baseEmissionB());
        }

        int maskCount = 0;
        int prevActive = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
        try {
            if (ov.mask0() != null && ov.mask0().textureId() > 0 && unitMask0 >= 0) {
                bindUnit(unitMask0, ov.mask0().textureId());
                if (loc.emissionMaskColor0 >= 0) {
                    GL46C.glUniform3f(loc.emissionMaskColor0, ov.mask0().r(), ov.mask0().g(), ov.mask0().b());
                }
                maskCount = 1;
            }
            if (ov.mask1() != null && ov.mask1().textureId() > 0 && unitMask1 >= 0) {
                bindUnit(unitMask1, ov.mask1().textureId());
                if (loc.emissionMaskColor1 >= 0) {
                    GL46C.glUniform3f(loc.emissionMaskColor1, ov.mask1().r(), ov.mask1().g(), ov.mask1().b());
                }
                maskCount = 2;
            }
            if (loc.emissionMaskCount >= 0) {
                GL46C.glUniform1i(loc.emissionMaskCount, maskCount);
            }

            boolean dissolveOn = ov.dissolveEnabled() && ov.dissolveThreshold() > 0.0f
                    && (ov.dissolveThreshold() >= 1.0f || (ov.dissolveTextureId() > 0 && unitDissolve >= 0));
            if (loc.dissolveEnabled >= 0) {
                GL46C.glUniform1i(loc.dissolveEnabled, dissolveOn ? 1 : 0);
            }
            if (dissolveOn) {
                if (ov.dissolveTextureId() > 0 && unitDissolve >= 0) {
                    bindUnit(unitDissolve, ov.dissolveTextureId());
                }
                if (loc.dissolveThreshold >= 0) GL46C.glUniform1f(loc.dissolveThreshold, ov.dissolveThreshold());
                if (loc.dissolveEdgeWidth >= 0) GL46C.glUniform1f(loc.dissolveEdgeWidth, ov.dissolveEdgeWidth());
                if (loc.dissolveEdgeColor >= 0) {
                    GL46C.glUniform3f(loc.dissolveEdgeColor, ov.dissolveEdgeR(), ov.dissolveEdgeG(), ov.dissolveEdgeB());
                }
            }
        } finally {
            GL46C.glActiveTexture(prevActive);
        }
    }

    @Override
    public void close() {
        if (closed || loc == null) {
            return;
        }
        closed = true;
        GL46C.glUniform1i(loc.enabled, 0);
        if (loc.unlit >= 0) GL46C.glUniform1i(loc.unlit, 0);
        if (loc.emissionMaskCount >= 0) GL46C.glUniform1i(loc.emissionMaskCount, 0);
        if (loc.dissolveEnabled >= 0) GL46C.glUniform1i(loc.dissolveEnabled, 0);
        if (loc.uvOffset >= 0) GL46C.glUniform2f(loc.uvOffset, 0.0f, 0.0f);

        int prevActive = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
        try {
            restoreUnit(unitMask0, prevTex0, prevSampler0);
            restoreUnit(unitMask1, prevTex1, prevSampler1);
            restoreUnit(unitDissolve, prevTexD, prevSamplerD);
        } finally {
            GL46C.glActiveTexture(prevActive);
        }
    }

    private static int[] captureUnit(int unit) {
        if (unit < 0) return new int[]{0, 0};
        GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + unit);
        return new int[]{
                GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D),
                GL46C.glGetIntegeri(GL46C.GL_SAMPLER_BINDING, unit)
        };
    }

    private static void bindUnit(int unit, int textureId) {
        GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + unit);
        GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, textureId);
        GL46C.glBindSampler(unit, 0);
    }

    private static void restoreUnit(int unit, int textureId, int samplerId) {
        if (unit < 0) return;
        GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + unit);
        GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, textureId);
        GL46C.glBindSampler(unit, samplerId);
    }
}
