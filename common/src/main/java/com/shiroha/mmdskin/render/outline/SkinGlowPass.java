package com.shiroha.mmdskin.render.outline;

import com.shiroha.mmdskin.render.gl.DepthAttachment;
import com.shiroha.mmdskin.render.shader.ShaderCompiler;
import com.shiroha.mmdskin.render.shader.ToonShaderBase;
import com.shiroha.mmdskin.util.AssetsUtil;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.opengl.GL46C;

public final class SkinGlowPass {
    private static final String VERTEX = """
            #version 330 core
            out vec2 uv;
            void main() {
                uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
            }
            """;
    private static final int TARGET_COUNT = 8;
    private static final int EXTRA_TEXTURE_UNITS = 5;
    private static final int[] framebuffers = new int[TARGET_COUNT];
    private static final int[] colors = new int[TARGET_COUNT];
    private static int depth, width, height, depthFormat;
    private static int validatedReadFbo, validatedWidth, validatedHeight, validatedFormat;
    private static int blurProgram, compositeProgram, fullscreenVao;
    private static int blurSourceLoc = -1, blurDirectionLoc = -1;
    private static int compGlowNearLoc = -1, compGlowMidLoc = -1, compGlowWideLoc = -1;
    private static int compSceneDepthLoc = -1, compVisibleEmissionLoc = -1;
    private static int compSceneColorLoc = -1, compOutputEncodingLoc = -1;
    private static boolean warned;

    private SkinGlowPass() {}

    public static void draw(ToonShaderBase shader, Runnable depthDraw, Runnable emissionDraw) {
        try (OutlineGlState state = new OutlineGlState()) {
            if (!org.lwjgl.opengl.GL.getCapabilities().OpenGL40) return;
            int slot = shader.getOutlineColorSlot();
            DepthAttachment attachment = DepthAttachment.inspect();
            if (slot < 0 || slot >= state.drawBuffers.length || state.drawBuffers[slot] == GL46C.GL_NONE
                    || attachment == null || attachment.format() == 0 || attachment.samples() != 0
                    || !attachment.contains(state.viewport) || GL46C.glIsEnabled(GL46C.GL_STENCIL_TEST)
                    || GL46C.glIsEnabled(GL46C.GL_COLOR_LOGIC_OP)) return;
            int requestedWidth = state.viewport[2], requestedHeight = state.viewport[3];
            if (requestedWidth <= 0 || requestedHeight <= 0
                    || (long) requestedWidth * requestedHeight * 24 > 256L * 1024 * 1024) return;
            var targetMask = org.lwjgl.BufferUtils.createByteBuffer(4);
            GL46C.glGetBooleani_v(GL46C.GL_COLOR_WRITEMASK, slot, targetMask);
            int[] savedTextures = new int[EXTRA_TEXTURE_UNITS];
            int[] savedSamplers = new int[EXTRA_TEXTURE_UNITS];
            for (int i = 0; i < EXTRA_TEXTURE_UNITS; i++) {
                GL46C.glActiveTexture(GL46C.GL_TEXTURE1 + i);
                savedTextures[i] = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
                savedSamplers[i] = GL46C.glGetIntegeri(GL46C.GL_SAMPLER_BINDING, 1 + i);
            }
            GL46C.glActiveTexture(GL46C.GL_TEXTURE0);
            try {
                initialize();
                allocate(requestedWidth, requestedHeight, attachment.format());
                GL46C.glDisable(GL46C.GL_SCISSOR_TEST);
                int[] viewport = state.viewport;
                boolean reusedStyleDepth = StyleDepthPass.blitCapturedDepthTo(framebuffers[0], width, height, depthFormat);
                if (!reusedStyleDepth) {
                    GL46C.glBindFramebuffer(GL46C.GL_READ_FRAMEBUFFER, state.drawFbo);
                    GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, framebuffers[0]);
                    if (validatedReadFbo == state.drawFbo && validatedWidth == width
                            && validatedHeight == height && validatedFormat == depthFormat) {
                        DepthAttachment.blitUnchecked(viewport[0], viewport[1], viewport[0] + width,
                                viewport[1] + height, 0, 0, width, height);
                    } else {
                        if (!DepthAttachment.blit(viewport[0], viewport[1], viewport[0] + width,
                                viewport[1] + height, 0, 0, width, height)) return;
                        validatedReadFbo = state.drawFbo;
                        validatedWidth = width;
                        validatedHeight = height;
                        validatedFormat = depthFormat;
                    }
                }

                boolean framebufferSrgb = GL46C.glIsEnabled(GL46C.GL_FRAMEBUFFER_SRGB);
                int drawFboReadBuffer = GL46C.glGetInteger(GL46C.GL_READ_BUFFER);
                GL46C.glBindFramebuffer(GL46C.GL_READ_FRAMEBUFFER, state.drawFbo);
                GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, framebuffers[7]);
                GL46C.glColorMaski(0, true, true, true, true);
                GL46C.glDisable(GL46C.GL_FRAMEBUFFER_SRGB);
                try {
                    GL46C.glReadBuffer(state.drawBuffers[slot]);
                    GL46C.glBlitFramebuffer(viewport[0], viewport[1], viewport[0] + width, viewport[1] + height,
                            0, 0, width, height, GL46C.GL_COLOR_BUFFER_BIT, GL46C.GL_NEAREST);
                } finally {
                    GL46C.glReadBuffer(drawFboReadBuffer);
                    if (framebufferSrgb) GL46C.glEnable(GL46C.GL_FRAMEBUFFER_SRGB);
                }

                GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, framebuffers[0]);
                GL46C.glViewport(0, 0, width, height);
                GL46C.glColorMaski(0, true, true, true, true);
                GL46C.glClearBufferfv(GL46C.GL_COLOR, 0, new float[]{0, 0, 0, 0});
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, state.texture0);
                GL46C.glBindSampler(0, 0);
                GL46C.glDisablei(GL46C.GL_BLEND, 0);
                GL46C.glEnable(GL46C.GL_DEPTH_TEST);
                GL46C.glDepthFunc(GL46C.GL_LEQUAL);
                if (!reusedStyleDepth) {
                    GL46C.glDepthMask(true);
                    GL46C.glColorMaski(0, false, false, false, false);
                    shader.setSkinGlowCapture(1);
                    depthDraw.run();
                }
                GL46C.glDepthMask(false);
                GL46C.glColorMaski(0, true, true, true, true);
                shader.setSkinGlowCapture(2);
                emissionDraw.run();
                shader.setSkinGlowCapture(0);

                GL46C.glDisable(GL46C.GL_DEPTH_TEST);
                GL46C.glDisable(GL46C.GL_CULL_FACE);
                GL46C.glBindVertexArray(fullscreenVao);
                GL46C.glUseProgram(blurProgram);
                GL46C.glUniform1i(blurSourceLoc, 0);
                GL46C.glViewport(0, 0, halfWidth(), halfHeight());
                blur(colors[0], framebuffers[1], 1.0f / halfWidth(), 0);
                blur(colors[1], framebuffers[2], 0, 1.0f / halfHeight());

                GL46C.glViewport(0, 0, quarterWidth(), quarterHeight());
                blur(colors[2], framebuffers[3], 1.0f / quarterWidth(), 0);
                blur(colors[3], framebuffers[4], 0, 1.0f / quarterHeight());

                GL46C.glViewport(0, 0, eighthWidth(), eighthHeight());
                blur(colors[4], framebuffers[5], 1.0f / eighthWidth(), 0);
                blur(colors[5], framebuffers[6], 0, 1.0f / eighthHeight());

                state.restoreTarget();
                GL46C.glDrawBuffer(state.drawBuffers[slot]);
                GL46C.glColorMaski(0, targetMask.get(0) != 0, targetMask.get(1) != 0,
                        targetMask.get(2) != 0, false);
                GL46C.glDisablei(GL46C.GL_BLEND, 0);
                GL46C.glUseProgram(compositeProgram);
                bindTextureUnit(0, colors[2], compGlowNearLoc);
                bindTextureUnit(1, depth, compSceneDepthLoc);
                bindTextureUnit(2, colors[0], compVisibleEmissionLoc);
                bindTextureUnit(3, colors[7], compSceneColorLoc);
                bindTextureUnit(4, colors[4], compGlowMidLoc);
                bindTextureUnit(5, colors[6], compGlowWideLoc);
                GL46C.glUniform1i(compOutputEncodingLoc, shader.getColorOutputEncoding());
                GL46C.glDrawArrays(GL46C.GL_TRIANGLES, 0, 3);
            } catch (RuntimeException exception) {
                if (!warned) {
                    warned = true;
                    LogManager.getLogger().warn("皮肤柔光扩散失败: {}", exception.getMessage());
                }
            } finally {
                for (int i = EXTRA_TEXTURE_UNITS - 1; i >= 0; i--) {
                    GL46C.glActiveTexture(GL46C.GL_TEXTURE1 + i);
                    GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, savedTextures[i]);
                    GL46C.glBindSampler(1 + i, savedSamplers[i]);
                }
                GL46C.glActiveTexture(GL46C.GL_TEXTURE0);
                GL46C.glUseProgram(state.program);
                shader.setSkinGlowCapture(0);
            }
        }
    }

    private static void bindTextureUnit(int unit, int texture, int uniformLocation) {
        GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + unit);
        GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, texture);
        GL46C.glBindSampler(unit, 0);
        if (uniformLocation >= 0) GL46C.glUniform1i(uniformLocation, unit);
    }

    private static void initialize() {
        if (blurProgram == 0) {
            blurProgram = ShaderCompiler.compileRenderProgram(VERTEX,
                    AssetsUtil.getAssetsAsString("shader/skin_glow_blur.frag.glsl"), "皮肤柔光模糊");
            if (blurProgram != 0) {
                blurSourceLoc = GL46C.glGetUniformLocation(blurProgram, "Source");
                blurDirectionLoc = GL46C.glGetUniformLocation(blurProgram, "Direction");
            }
        }
        if (compositeProgram == 0) {
            compositeProgram = ShaderCompiler.compileRenderProgram(VERTEX,
                    AssetsUtil.getAssetsAsString("shader/skin_glow_composite.frag.glsl"), "皮肤柔光合成");
            if (compositeProgram != 0) {
                compGlowNearLoc = GL46C.glGetUniformLocation(compositeProgram, "GlowNear");
                compGlowMidLoc = GL46C.glGetUniformLocation(compositeProgram, "GlowMid");
                compGlowWideLoc = GL46C.glGetUniformLocation(compositeProgram, "GlowWide");
                compSceneDepthLoc = GL46C.glGetUniformLocation(compositeProgram, "SceneDepth");
                compVisibleEmissionLoc = GL46C.glGetUniformLocation(compositeProgram, "VisibleEmission");
                compSceneColorLoc = GL46C.glGetUniformLocation(compositeProgram, "SceneColor");
                compOutputEncodingLoc = GL46C.glGetUniformLocation(compositeProgram, "OutputEncoding");
            }
        }
        if (blurProgram == 0 || compositeProgram == 0) throw new IllegalStateException("皮肤柔光着色器编译失败");
        if (fullscreenVao == 0) fullscreenVao = GL46C.glGenVertexArrays();
    }

    private static void blur(int source, int target, float horizontal, float vertical) {
        GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, target);
        GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, source);
        GL46C.glUniform2f(blurDirectionLoc, horizontal, vertical);
        GL46C.glDrawArrays(GL46C.GL_TRIANGLES, 0, 3);
    }

    private static int halfWidth() { return Math.max(1, (width + 1) / 2); }
    private static int halfHeight() { return Math.max(1, (height + 1) / 2); }
    private static int quarterWidth() { return Math.max(1, (halfWidth() + 1) / 2); }
    private static int quarterHeight() { return Math.max(1, (halfHeight() + 1) / 2); }
    private static int eighthWidth() { return Math.max(1, (quarterWidth() + 1) / 2); }
    private static int eighthHeight() { return Math.max(1, (quarterHeight() + 1) / 2); }

    private static int targetWidth(int target) {
        return switch (target) {
            case 1, 2 -> halfWidth();
            case 3, 4 -> quarterWidth();
            case 5, 6 -> eighthWidth();
            default -> width;
        };
    }

    private static int targetHeight(int target) {
        return switch (target) {
            case 1, 2 -> halfHeight();
            case 3, 4 -> quarterHeight();
            case 5, 6 -> eighthHeight();
            default -> height;
        };
    }

    private static void allocate(int requestedWidth, int requestedHeight, int format) {
        if (framebuffers[0] != 0 && width == requestedWidth && height == requestedHeight && depthFormat == format) return;
        releaseAttachments();
        width = requestedWidth;
        height = requestedHeight;
        depthFormat = format;
        int unpackBuffer = GL46C.glGetInteger(GL46C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        GL46C.glBindBuffer(GL46C.GL_PIXEL_UNPACK_BUFFER, 0);
        try {
            for (int target = 0; target < TARGET_COUNT; target++) {
                framebuffers[target] = GL46C.glGenFramebuffers();
                colors[target] = GL46C.glGenTextures();
                GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, framebuffers[target]);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, colors[target]);
                GL46C.glTexImage2D(GL46C.GL_TEXTURE_2D, 0, GL46C.GL_RGBA16F,
                        targetWidth(target), targetHeight(target),
                        0, GL46C.GL_RGBA, GL46C.GL_FLOAT, 0L);
                textureParameters(target == 7 ? GL46C.GL_NEAREST : GL46C.GL_LINEAR);
                GL46C.glFramebufferTexture2D(GL46C.GL_DRAW_FRAMEBUFFER, GL46C.GL_COLOR_ATTACHMENT0,
                        GL46C.GL_TEXTURE_2D, colors[target], 0);
                if (target == 0) {
                    depth = GL46C.glGenTextures();
                    GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, depth);
                    boolean stencil = format == GL46C.GL_DEPTH24_STENCIL8 || format == GL46C.GL_DEPTH32F_STENCIL8;
                    int type = format == GL46C.GL_DEPTH24_STENCIL8 ? GL46C.GL_UNSIGNED_INT_24_8
                            : format == GL46C.GL_DEPTH32F_STENCIL8 ? GL46C.GL_FLOAT_32_UNSIGNED_INT_24_8_REV : GL46C.GL_FLOAT;
                    GL46C.glTexImage2D(GL46C.GL_TEXTURE_2D, 0, format, width, height, 0,
                            stencil ? GL46C.GL_DEPTH_STENCIL : GL46C.GL_DEPTH_COMPONENT, type, 0L);
                    textureParameters(GL46C.GL_NEAREST);
                    GL46C.glFramebufferTexture2D(GL46C.GL_DRAW_FRAMEBUFFER,
                            stencil ? GL46C.GL_DEPTH_STENCIL_ATTACHMENT : GL46C.GL_DEPTH_ATTACHMENT,
                            GL46C.GL_TEXTURE_2D, depth, 0);
                }
                GL46C.glDrawBuffer(GL46C.GL_COLOR_ATTACHMENT0);
                if (GL46C.glCheckFramebufferStatus(GL46C.GL_DRAW_FRAMEBUFFER) != GL46C.GL_FRAMEBUFFER_COMPLETE)
                    throw new IllegalStateException("皮肤柔光 FBO 不完整");
            }
        } finally {
            GL46C.glBindBuffer(GL46C.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
        }
    }

    private static void textureParameters(int filter) {
        GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MIN_FILTER, filter);
        GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MAG_FILTER, filter);
        GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_WRAP_S, GL46C.GL_CLAMP_TO_EDGE);
        GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_WRAP_T, GL46C.GL_CLAMP_TO_EDGE);
    }

    private static void releaseAttachments() {
        for (int target = 0; target < TARGET_COUNT; target++) {
            if (framebuffers[target] != 0) GL46C.glDeleteFramebuffers(framebuffers[target]);
            if (colors[target] != 0) GL46C.glDeleteTextures(colors[target]);
            framebuffers[target] = colors[target] = 0;
        }
        if (depth != 0) GL46C.glDeleteTextures(depth);
        depth = 0;
        width = height = depthFormat = 0;
        validatedReadFbo = validatedWidth = validatedHeight = validatedFormat = 0;
    }

    public static void release() {
        releaseAttachments();
        if (blurProgram != 0) GL46C.glDeleteProgram(blurProgram);
        if (compositeProgram != 0) GL46C.glDeleteProgram(compositeProgram);
        if (fullscreenVao != 0) GL46C.glDeleteVertexArrays(fullscreenVao);
        blurProgram = compositeProgram = fullscreenVao = 0;
        blurSourceLoc = blurDirectionLoc = -1;
        compGlowNearLoc = compGlowMidLoc = compGlowWideLoc = -1;
        compSceneDepthLoc = compVisibleEmissionLoc = compSceneColorLoc = compOutputEncodingLoc = -1;
    }
}
