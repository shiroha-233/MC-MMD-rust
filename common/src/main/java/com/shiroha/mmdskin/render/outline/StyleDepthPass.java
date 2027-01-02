package com.shiroha.mmdskin.render.outline;

import com.shiroha.mmdskin.render.effectpack.EffectPackRuntime;
import com.shiroha.mmdskin.render.gl.DepthAttachment;
import com.shiroha.mmdskin.render.shader.ToonShaderBase;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.opengl.GL46C;

/**
 * 为 StylePack 屏幕空间深度边缘光捕获“宿主场景 + 当前角色实心深度”的只读深度缓冲。
 * 当 MC/Iris 宿主深度附件不可用、开启 MSAA 或显存预算不足时安全返回 EMPTY，由着色器自动回退 Fresnel。
 */
public final class StyleDepthPass {
    public record Capture(int texture, int viewportX, int viewportY, int viewportWidth, int viewportHeight) {
        public static final Capture EMPTY = new Capture(0, 0, 0, 0, 0);
        public boolean valid() { return texture > 0 && viewportWidth > 0 && viewportHeight > 0; }
    }

    public static final class Scope implements AutoCloseable {
        private final Capture previous;
        private final Capture previousHair;
        private Scope(Capture previous, Capture previousHair) {
            this.previous = previous;
            this.previousHair = previousHair;
        }
        @Override public void close() {
            activeCapture = previous;
            activeHairCapture = previousHair;
        }
    }

    private static final long MAX_DEPTH_PIXELS = 32L * 1024 * 1024;
    private static int framebuffer, depthTexture, width, height, depthFormat;
    private static int hairFramebuffer, hairDepthTexture, hairWidth, hairHeight, hairDepthFormat;
    private static int validatedReadFbo, validatedWidth, validatedHeight, validatedFormat;
    private static int validatedTargetFbo, validatedTargetWidth, validatedTargetHeight, validatedTargetFormat;
    private static boolean warned;
    private static Capture activeCapture = Capture.EMPTY;
    private static Capture activeHairCapture = Capture.EMPTY;

    private StyleDepthPass() { }

    public static Capture currentCapture() {
        return activeCapture;
    }

    public static Capture currentHairCapture() {
        return activeHairCapture;
    }

    public static Scope open(ToonShaderBase shader, Runnable depthDraw) {
        return open(shader, depthDraw, null);
    }

    public static Scope open(ToonShaderBase shader, Runnable fullDepthDraw, Runnable hairDepthDraw) {
        Capture previous = activeCapture;
        Capture previousHair = activeHairCapture;
        EffectPackRuntime runtime = EffectPackRuntime.active();
        if (runtime != null && runtime.enabled()) {
            boolean needFull = fullDepthDraw != null && runtime.needsStyleFullDepth();
            boolean needHair = hairDepthDraw != null && runtime.needsStyleHairDepth();
            if (needFull && needHair) {
                Capture[] both = captureBoth(shader, fullDepthDraw, hairDepthDraw);
                activeCapture = both[0];
                activeHairCapture = both[1];
            } else {
                activeCapture = needFull ? capture(shader, fullDepthDraw) : Capture.EMPTY;
                activeHairCapture = needHair ? captureHair(shader, hairDepthDraw) : Capture.EMPTY;
            }
        } else {
            activeCapture = Capture.EMPTY;
            activeHairCapture = Capture.EMPTY;
        }
        return new Scope(previous, previousHair);
    }

    /** 将本轮已捕获的实心角色深度直接复用到 SkinGlowPass，避免重复绘制整模深度。 */
    static boolean blitCapturedDepthTo(int targetFbo, int targetWidth, int targetHeight, int targetFormat) {
        if (!activeCapture.valid() || framebuffer == 0 || targetFbo == 0
                || width != targetWidth || height != targetHeight || depthFormat != targetFormat) {
            return false;
        }
        GL46C.glBindFramebuffer(GL46C.GL_READ_FRAMEBUFFER, framebuffer);
        GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, targetFbo);
        if (validatedTargetFbo == targetFbo && validatedTargetWidth == targetWidth
                && validatedTargetHeight == targetHeight && validatedTargetFormat == targetFormat) {
            DepthAttachment.blitUnchecked(0, 0, width, height, 0, 0, targetWidth, targetHeight);
            return true;
        }
        if (!DepthAttachment.blit(0, 0, width, height, 0, 0, targetWidth, targetHeight)) {
            return false;
        }
        validatedTargetFbo = targetFbo;
        validatedTargetWidth = targetWidth;
        validatedTargetHeight = targetHeight;
        validatedTargetFormat = targetFormat;
        return true;
    }

    private static boolean blitFromHost(int readFbo, int sx0, int sy0, int w, int h, int format) {
        if (validatedReadFbo == readFbo && validatedWidth == w
                && validatedHeight == h && validatedFormat == format) {
            DepthAttachment.blitUnchecked(sx0, sy0, sx0 + w, sy0 + h, 0, 0, w, h);
            return true;
        }
        if (!DepthAttachment.blit(sx0, sy0, sx0 + w, sy0 + h, 0, 0, w, h)) {
            return false;
        }
        validatedReadFbo = readFbo;
        validatedWidth = w;
        validatedHeight = h;
        validatedFormat = format;
        return true;
    }

    private static Capture[] captureBoth(ToonShaderBase shader, Runnable fullDepthDraw, Runnable hairDepthDraw) {
        Capture full = Capture.EMPTY;
        Capture hair = Capture.EMPTY;
        if (shader == null || shader.getMainProgram() <= 0) return new Capture[]{full, hair};
        try (OutlineGlState state = new OutlineGlState()) {
            int w = state.viewport[2], h = state.viewport[3];
            if (w <= 0 || h <= 0 || (long) w * h > MAX_DEPTH_PIXELS) return new Capture[]{full, hair};
            int maxTex = GL46C.glGetInteger(GL46C.GL_MAX_TEXTURE_SIZE);
            if (w > maxTex || h > maxTex) return new Capture[]{full, hair};
            DepthAttachment attachment = DepthAttachment.inspect();
            int hairFormat = attachment != null && attachment.format() != 0 ? attachment.format() : GL46C.GL_DEPTH_COMPONENT24;
            boolean canFull = attachment != null && attachment.format() != 0 && attachment.samples() == 0
                    && attachment.contains(state.viewport)
                    && !GL46C.glIsEnabled(GL46C.GL_STENCIL_TEST)
                    && !GL46C.glIsEnabled(GL46C.GL_COLOR_LOGIC_OP);
            try {
                GL46C.glDisable(GL46C.GL_SCISSOR_TEST);
                GL46C.glViewport(0, 0, w, h);
                GL46C.glColorMaski(0, false, false, false, false);
                GL46C.glEnable(GL46C.GL_DEPTH_TEST);
                GL46C.glDepthFunc(GL46C.GL_LEQUAL);
                GL46C.glDepthMask(true);
                shader.setSkinGlowCapture(1);

                if (canFull) {
                    allocate(w, h, attachment.format());
                    GL46C.glBindFramebuffer(GL46C.GL_READ_FRAMEBUFFER, state.drawFbo);
                    GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, framebuffer);
                    int[] v = state.viewport;
                    if (blitFromHost(state.drawFbo, v[0], v[1], w, h, attachment.format())) {
                        fullDepthDraw.run();
                        full = new Capture(depthTexture, v[0], v[1], w, h);
                    }
                }

                allocateHair(w, h, hairFormat);
                GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, hairFramebuffer);
                GL46C.glClearDepth(1.0);
                GL46C.glClear(GL46C.GL_DEPTH_BUFFER_BIT);
                hairDepthDraw.run();
                hair = new Capture(hairDepthTexture, state.viewport[0], state.viewport[1], w, h);
            } catch (RuntimeException e) {
                if (!warned) {
                    warned = true;
                    LogManager.getLogger().warn("StylePack 深度缓冲捕获不可用，自动回退: {}", e.getMessage());
                }
            } finally {
                shader.setSkinGlowCapture(0);
            }
        }
        return new Capture[]{full, hair};
    }

    public static Capture capture(ToonShaderBase shader, Runnable depthDraw) {
        if (shader == null || shader.getMainProgram() <= 0 || depthDraw == null) return Capture.EMPTY;
        try (OutlineGlState state = new OutlineGlState()) {
            DepthAttachment attachment = DepthAttachment.inspect();
            if (attachment == null || attachment.format() == 0 || attachment.samples() != 0
                    || !attachment.contains(state.viewport)
                    || GL46C.glIsEnabled(GL46C.GL_STENCIL_TEST)
                    || GL46C.glIsEnabled(GL46C.GL_COLOR_LOGIC_OP)) {
                return Capture.EMPTY;
            }
            int w = state.viewport[2], h = state.viewport[3];
            if (w <= 0 || h <= 0 || (long) w * h > MAX_DEPTH_PIXELS) return Capture.EMPTY;
            int maxTex = GL46C.glGetInteger(GL46C.GL_MAX_TEXTURE_SIZE);
            if (w > maxTex || h > maxTex) return Capture.EMPTY;

            try {
                allocate(w, h, attachment.format());
                GL46C.glDisable(GL46C.GL_SCISSOR_TEST);
                GL46C.glBindFramebuffer(GL46C.GL_READ_FRAMEBUFFER, state.drawFbo);
                GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, framebuffer);
                int[] v = state.viewport;
                if (!blitFromHost(state.drawFbo, v[0], v[1], w, h, attachment.format())) {
                    return Capture.EMPTY;
                }

                GL46C.glViewport(0, 0, w, h);
                GL46C.glColorMaski(0, false, false, false, false);
                GL46C.glEnable(GL46C.GL_DEPTH_TEST);
                GL46C.glDepthFunc(GL46C.GL_LEQUAL);
                GL46C.glDepthMask(true);
                shader.setSkinGlowCapture(1);
                depthDraw.run();
                return new Capture(depthTexture, v[0], v[1], w, h);
            } catch (RuntimeException e) {
                if (!warned) {
                    warned = true;
                    LogManager.getLogger().warn("StylePack 屏幕空间深度缓冲捕获不可用，自动回退 Fresnel 边缘光: {}", e.getMessage());
                }
                return Capture.EMPTY;
            } finally {
                shader.setSkinGlowCapture(0);
            }
        }
    }

    private static void allocate(int requestedWidth, int requestedHeight, int format) {
        if (framebuffer != 0 && width == requestedWidth && height == requestedHeight && depthFormat == format) {
            return;
        }
        release();
        width = requestedWidth;
        height = requestedHeight;
        depthFormat = format;
        int unpackBuffer = GL46C.glGetInteger(GL46C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        GL46C.glBindBuffer(GL46C.GL_PIXEL_UNPACK_BUFFER, 0);
        try {
            framebuffer = GL46C.glGenFramebuffers();
            depthTexture = GL46C.glGenTextures();
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, depthTexture);
            boolean stencil = format == GL46C.GL_DEPTH24_STENCIL8 || format == GL46C.GL_DEPTH32F_STENCIL8;
            int type = format == GL46C.GL_DEPTH24_STENCIL8 ? GL46C.GL_UNSIGNED_INT_24_8
                    : format == GL46C.GL_DEPTH32F_STENCIL8 ? GL46C.GL_FLOAT_32_UNSIGNED_INT_24_8_REV
                    : GL46C.GL_FLOAT;
            GL46C.glTexImage2D(GL46C.GL_TEXTURE_2D, 0, format, width, height, 0,
                    stencil ? GL46C.GL_DEPTH_STENCIL : GL46C.GL_DEPTH_COMPONENT, type, 0L);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MIN_FILTER, GL46C.GL_NEAREST);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MAG_FILTER, GL46C.GL_NEAREST);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_WRAP_S, GL46C.GL_CLAMP_TO_EDGE);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_WRAP_T, GL46C.GL_CLAMP_TO_EDGE);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_COMPARE_MODE, GL46C.GL_NONE);
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, 0);

            // glReadBuffer also needs to address our depth-only FBO.
            GL46C.glBindFramebuffer(GL46C.GL_FRAMEBUFFER, framebuffer);
            GL46C.glFramebufferTexture2D(GL46C.GL_DRAW_FRAMEBUFFER,
                    stencil ? GL46C.GL_DEPTH_STENCIL_ATTACHMENT : GL46C.GL_DEPTH_ATTACHMENT,
                    GL46C.GL_TEXTURE_2D, depthTexture, 0);
            GL46C.glDrawBuffer(GL46C.GL_NONE);
            GL46C.glReadBuffer(GL46C.GL_NONE);
            if (GL46C.glCheckFramebufferStatus(GL46C.GL_DRAW_FRAMEBUFFER) != GL46C.GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("StyleDepthPass FBO 不完整");
            }
        } finally {
            GL46C.glBindBuffer(GL46C.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
        }
    }

    public static Capture captureHair(ToonShaderBase shader, Runnable hairDepthDraw) {
        if (shader == null || shader.getMainProgram() <= 0 || hairDepthDraw == null) return Capture.EMPTY;
        try (OutlineGlState state = new OutlineGlState()) {
            int w = state.viewport[2], h = state.viewport[3];
            if (w <= 0 || h <= 0 || (long) w * h > MAX_DEPTH_PIXELS) return Capture.EMPTY;
            int maxTex = GL46C.glGetInteger(GL46C.GL_MAX_TEXTURE_SIZE);
            if (w > maxTex || h > maxTex) return Capture.EMPTY;
            DepthAttachment attachment = DepthAttachment.inspect();
            int format = attachment != null && attachment.format() != 0 ? attachment.format() : GL46C.GL_DEPTH_COMPONENT24;
            try {
                allocateHair(w, h, format);
                GL46C.glDisable(GL46C.GL_SCISSOR_TEST);
                GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, hairFramebuffer);
                GL46C.glViewport(0, 0, w, h);
                GL46C.glColorMaski(0, false, false, false, false);
                GL46C.glEnable(GL46C.GL_DEPTH_TEST);
                GL46C.glDepthFunc(GL46C.GL_LEQUAL);
                GL46C.glDepthMask(true);
                GL46C.glClearDepth(1.0);
                GL46C.glClear(GL46C.GL_DEPTH_BUFFER_BIT);
                shader.setSkinGlowCapture(1);
                hairDepthDraw.run();
                return new Capture(hairDepthTexture, state.viewport[0], state.viewport[1], w, h);
            } catch (RuntimeException e) {
                if (!warned) {
                    warned = true;
                    LogManager.getLogger().warn("StylePack 发片深度缓冲捕获不可用，自动跳过透发与刘海投影: {}", e.getMessage());
                }
                return Capture.EMPTY;
            } finally {
                shader.setSkinGlowCapture(0);
            }
        }
    }

    private static void allocateHair(int requestedWidth, int requestedHeight, int format) {
        if (hairFramebuffer != 0 && hairWidth == requestedWidth && hairHeight == requestedHeight && hairDepthFormat == format) {
            return;
        }
        releaseHair();
        hairWidth = requestedWidth;
        hairHeight = requestedHeight;
        hairDepthFormat = format;
        int unpackBuffer = GL46C.glGetInteger(GL46C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        GL46C.glBindBuffer(GL46C.GL_PIXEL_UNPACK_BUFFER, 0);
        try {
            hairFramebuffer = GL46C.glGenFramebuffers();
            hairDepthTexture = GL46C.glGenTextures();
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, hairDepthTexture);
            boolean stencil = format == GL46C.GL_DEPTH24_STENCIL8 || format == GL46C.GL_DEPTH32F_STENCIL8;
            int type = format == GL46C.GL_DEPTH24_STENCIL8 ? GL46C.GL_UNSIGNED_INT_24_8
                    : format == GL46C.GL_DEPTH32F_STENCIL8 ? GL46C.GL_FLOAT_32_UNSIGNED_INT_24_8_REV
                    : GL46C.GL_FLOAT;
            GL46C.glTexImage2D(GL46C.GL_TEXTURE_2D, 0, format, hairWidth, hairHeight, 0,
                    stencil ? GL46C.GL_DEPTH_STENCIL : GL46C.GL_DEPTH_COMPONENT, type, 0L);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MIN_FILTER, GL46C.GL_NEAREST);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MAG_FILTER, GL46C.GL_NEAREST);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_WRAP_S, GL46C.GL_CLAMP_TO_EDGE);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_WRAP_T, GL46C.GL_CLAMP_TO_EDGE);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_COMPARE_MODE, GL46C.GL_NONE);
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, 0);

            GL46C.glBindFramebuffer(GL46C.GL_FRAMEBUFFER, hairFramebuffer);
            GL46C.glFramebufferTexture2D(GL46C.GL_DRAW_FRAMEBUFFER,
                    stencil ? GL46C.GL_DEPTH_STENCIL_ATTACHMENT : GL46C.GL_DEPTH_ATTACHMENT,
                    GL46C.GL_TEXTURE_2D, hairDepthTexture, 0);
            GL46C.glDrawBuffer(GL46C.GL_NONE);
            GL46C.glReadBuffer(GL46C.GL_NONE);
            if (GL46C.glCheckFramebufferStatus(GL46C.GL_DRAW_FRAMEBUFFER) != GL46C.GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("StyleDepthPass hair FBO 不完整");
            }
        } finally {
            GL46C.glBindBuffer(GL46C.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
        }
    }

    private static void releaseHair() {
        activeHairCapture = Capture.EMPTY;
        if (hairFramebuffer != 0) GL46C.glDeleteFramebuffers(hairFramebuffer);
        if (hairDepthTexture != 0) GL46C.glDeleteTextures(hairDepthTexture);
        hairFramebuffer = hairDepthTexture = 0;
        hairWidth = hairHeight = hairDepthFormat = 0;
    }

    public static void release() {
        activeCapture = Capture.EMPTY;
        if (framebuffer != 0) GL46C.glDeleteFramebuffers(framebuffer);
        if (depthTexture != 0) GL46C.glDeleteTextures(depthTexture);
        framebuffer = depthTexture = 0;
        width = height = depthFormat = 0;
        validatedReadFbo = validatedWidth = validatedHeight = validatedFormat = 0;
        validatedTargetFbo = validatedTargetWidth = validatedTargetHeight = validatedTargetFormat = 0;
        releaseHair();
    }
}
