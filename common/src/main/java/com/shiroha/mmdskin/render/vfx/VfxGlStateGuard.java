package com.shiroha.mmdskin.render.vfx;

import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Objects;

/**
 * RAII GL state guard capturing and restoring full rendering state in {@code try/finally},
 * guaranteeing zero leakage into subsequent vanilla item or player draws even on mid-draw exceptions.
 * <p>
 * Covers read/draw FBO, draw buffers, viewport, program, VAO/EBO/VBO, active texture/2D/sampler
 * bindings, generic &amp; indexed SSBO ranges (GL 4.3+), indexed blend equations/factors, color masks,
 * depth test/func/mask, cull face/mode, and scissor test/box.
 */
public final class VfxGlStateGuard implements AutoCloseable {
    public static final int DEFAULT_TEXTURE_UNITS = 4;
    public static final int DEFAULT_SSBO_SLOTS = 8;
    public static final int DEFAULT_BLEND_SLOTS = 4;

    private final GlOps ops;
    private final Snapshot saved;
    private boolean closed;

    /** Minimal OpenGL operations seam so E4 state restoration can be unit tested headlessly. */
    public interface GlOps {
        Snapshot capture(int textureUnits, int ssboSlots, int blendSlots);
        void restore(Snapshot snapshot);
    }

    public record SsboRange(int buffer, long offset, long size) { }

    public record BlendSlot(boolean enabled, int eqRgb, int eqAlpha,
                            int srcRgb, int dstRgb, int srcAlpha, int dstAlpha,
                            boolean maskR, boolean maskG, boolean maskB, boolean maskA) { }

    public record Snapshot(
            int drawFbo,
            int readFbo,
            int[] drawBuffers,
            int[] viewport,
            int program,
            int vao,
            int arrayBuffer,
            int elementArrayBuffer,
            int activeTexture,
            int[] texture2d,
            int[] samplers,
            int ssboGeneric,
            SsboRange[] ssboRanges,
            BlendSlot[] blendSlots,
            boolean depthTest,
            int depthFunc,
            boolean depthMask,
            boolean cullFace,
            int cullMode,
            boolean scissorTest,
            int[] scissorBox
    ) { }

    private static final GlOps REAL_GL = new GlOps() {
        @Override
        public Snapshot capture(int textureUnits, int ssboSlots, int blendSlots) {
            int drawFbo = GL46C.glGetInteger(GL46C.GL_DRAW_FRAMEBUFFER_BINDING);
            int readFbo = GL46C.glGetInteger(GL46C.GL_READ_FRAMEBUFFER_BINDING);
            int maxDrawBuffers = Math.max(1, Math.min(8, GL46C.glGetInteger(GL46C.GL_MAX_DRAW_BUFFERS)));
            int[] drawBuffers = new int[maxDrawBuffers];
            for (int i = 0; i < maxDrawBuffers; i++) {
                drawBuffers[i] = GL46C.glGetInteger(GL46C.GL_DRAW_BUFFER0 + i);
            }
            int[] viewport = new int[4];
            int[] scissorBox = new int[4];
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer vp = stack.mallocInt(4);
                GL46C.glGetIntegerv(GL46C.GL_VIEWPORT, vp);
                vp.get(viewport);
                IntBuffer sc = stack.mallocInt(4);
                GL46C.glGetIntegerv(GL46C.GL_SCISSOR_BOX, sc);
                sc.get(scissorBox);
            }
            int program = GL46C.glGetInteger(GL46C.GL_CURRENT_PROGRAM);
            int vao = GL46C.glGetInteger(GL46C.GL_VERTEX_ARRAY_BINDING);
            int arrayBuffer = GL46C.glGetInteger(GL46C.GL_ARRAY_BUFFER_BINDING);
            int elementArrayBuffer = GL46C.glGetInteger(GL46C.GL_ELEMENT_ARRAY_BUFFER_BINDING);

            int activeTexture = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
            int maxUnits = Math.max(1, Math.min(textureUnits, GL46C.glGetInteger(GL46C.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS)));
            int[] texture2d = new int[maxUnits];
            int[] samplers = new int[maxUnits];
            for (int u = 0; u < maxUnits; u++) {
                GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + u);
                texture2d[u] = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
                samplers[u] = GL46C.glGetIntegeri(GL46C.GL_SAMPLER_BINDING, u);
            }
            GL46C.glActiveTexture(activeTexture);

            boolean gl43 = GL.getCapabilities().OpenGL43;
            int ssboGeneric = gl43 ? GL46C.glGetInteger(GL46C.GL_SHADER_STORAGE_BUFFER_BINDING) : 0;
            SsboRange[] ssboRanges = new SsboRange[gl43 ? Math.max(0, Math.min(ssboSlots,
                    GL46C.glGetInteger(GL46C.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS))) : 0];
            for (int i = 0; i < ssboRanges.length; i++) {
                int buf = GL46C.glGetIntegeri(GL46C.GL_SHADER_STORAGE_BUFFER_BINDING, i);
                long offset = GL46C.glGetInteger64i(GL46C.GL_SHADER_STORAGE_BUFFER_START, i);
                long size = GL46C.glGetInteger64i(GL46C.GL_SHADER_STORAGE_BUFFER_SIZE, i);
                ssboRanges[i] = new SsboRange(buf, offset, size);
            }

            int slots = Math.max(1, Math.min(blendSlots, maxDrawBuffers));
            BlendSlot[] blends = new BlendSlot[slots];
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer mask = stack.malloc(4);
                for (int i = 0; i < slots; i++) {
                    boolean enabled = GL46C.glIsEnabledi(GL46C.GL_BLEND, i);
                    int eqRgb = GL46C.glGetIntegeri(GL46C.GL_BLEND_EQUATION_RGB, i);
                    int eqAlpha = GL46C.glGetIntegeri(GL46C.GL_BLEND_EQUATION_ALPHA, i);
                    int srcRgb = GL46C.glGetIntegeri(GL46C.GL_BLEND_SRC_RGB, i);
                    int dstRgb = GL46C.glGetIntegeri(GL46C.GL_BLEND_DST_RGB, i);
                    int srcAlpha = GL46C.glGetIntegeri(GL46C.GL_BLEND_SRC_ALPHA, i);
                    int dstAlpha = GL46C.glGetIntegeri(GL46C.GL_BLEND_DST_ALPHA, i);
                    mask.clear();
                    GL46C.glGetBooleani_v(GL46C.GL_COLOR_WRITEMASK, i, mask);
                    blends[i] = new BlendSlot(enabled, eqRgb, eqAlpha, srcRgb, dstRgb, srcAlpha, dstAlpha,
                            mask.get(0) != 0, mask.get(1) != 0, mask.get(2) != 0, mask.get(3) != 0);
                }
            }

            boolean depthTest = GL46C.glIsEnabled(GL46C.GL_DEPTH_TEST);
            int depthFunc = GL46C.glGetInteger(GL46C.GL_DEPTH_FUNC);
            boolean depthMask = GL46C.glGetBoolean(GL46C.GL_DEPTH_WRITEMASK);
            boolean cullFace = GL46C.glIsEnabled(GL46C.GL_CULL_FACE);
            int cullMode = GL46C.glGetInteger(GL46C.GL_CULL_FACE_MODE);
            boolean scissorTest = GL46C.glIsEnabled(GL46C.GL_SCISSOR_TEST);
            return new Snapshot(drawFbo, readFbo, drawBuffers, viewport, program, vao, arrayBuffer,
                    elementArrayBuffer, activeTexture, texture2d, samplers, ssboGeneric, ssboRanges, blends,
                    depthTest, depthFunc, depthMask, cullFace, cullMode, scissorTest, scissorBox);
        }

        @Override
        public void restore(Snapshot s) {
            GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, s.drawFbo);
            GL46C.glBindFramebuffer(GL46C.GL_READ_FRAMEBUFFER, s.readFbo);
            if (s.drawFbo != 0 && s.drawBuffers.length > 0) {
                if (s.drawBuffers.length == 1) {
                    GL46C.glDrawBuffer(s.drawBuffers[0]);
                } else {
                    GL46C.glDrawBuffers(s.drawBuffers);
                }
            }
            GL46C.glViewport(s.viewport[0], s.viewport[1], s.viewport[2], s.viewport[3]);
            GL46C.glUseProgram(s.program);
            GL46C.glBindVertexArray(s.vao);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, s.arrayBuffer);
            GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, s.elementArrayBuffer);

            for (int u = 0; u < s.texture2d.length; u++) {
                GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + u);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, s.texture2d[u]);
                GL46C.glBindSampler(u, s.samplers[u]);
            }
            GL46C.glActiveTexture(s.activeTexture);

            if (GL.getCapabilities().OpenGL43) {
                for (int i = 0; i < s.ssboRanges.length; i++) {
                    SsboRange r = s.ssboRanges[i];
                    if (r.buffer() != 0 && r.size() > 0) {
                        GL46C.glBindBufferRange(GL46C.GL_SHADER_STORAGE_BUFFER, i, r.buffer(), r.offset(), r.size());
                    } else {
                        GL46C.glBindBufferBase(GL46C.GL_SHADER_STORAGE_BUFFER, i, r.buffer());
                    }
                }
                GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, s.ssboGeneric);
            }

            for (int i = 0; i < s.blendSlots.length; i++) {
                BlendSlot b = s.blendSlots[i];
                if (b.enabled()) GL46C.glEnablei(GL46C.GL_BLEND, i);
                else GL46C.glDisablei(GL46C.GL_BLEND, i);
                GL46C.glBlendEquationSeparatei(i, b.eqRgb(), b.eqAlpha());
                GL46C.glBlendFuncSeparatei(i, b.srcRgb(), b.dstRgb(), b.srcAlpha(), b.dstAlpha());
                GL46C.glColorMaski(i, b.maskR(), b.maskG(), b.maskB(), b.maskA());
            }

            if (s.depthTest) RenderSystem.enableDepthTest();
            else RenderSystem.disableDepthTest();
            RenderSystem.depthFunc(s.depthFunc);
            RenderSystem.depthMask(s.depthMask);

            if (s.cullFace) RenderSystem.enableCull();
            else RenderSystem.disableCull();
            GL46C.glCullFace(s.cullMode);

            if (s.scissorTest) GL46C.glEnable(GL46C.GL_SCISSOR_TEST);
            else GL46C.glDisable(GL46C.GL_SCISSOR_TEST);
            GL46C.glScissor(s.scissorBox[0], s.scissorBox[1], s.scissorBox[2], s.scissorBox[3]);
        }
    };

    private VfxGlStateGuard(GlOps ops, Snapshot saved) {
        this.ops = ops;
        this.saved = saved;
    }

    public static VfxGlStateGuard push() {
        return push(DEFAULT_TEXTURE_UNITS, DEFAULT_SSBO_SLOTS, DEFAULT_BLEND_SLOTS);
    }

    public static VfxGlStateGuard push(int textureUnits, int ssboSlots, int blendSlots) {
        return pushWith(REAL_GL, textureUnits, ssboSlots, blendSlots);
    }

    public static VfxGlStateGuard pushWith(GlOps ops, int textureUnits, int ssboSlots, int blendSlots) {
        Objects.requireNonNull(ops, "ops");
        return new VfxGlStateGuard(ops, ops.capture(textureUnits, ssboSlots, blendSlots));
    }

    public Snapshot savedSnapshot() {
        return saved;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        ops.restore(saved);
    }
}
