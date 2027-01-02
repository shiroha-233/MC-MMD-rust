package com.shiroha.mmdskin.render.pipeline.transparency;

import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.render.pipeline.transparency.WorldTransparencyProfiler.Stage;
import com.shiroha.mmdskin.render.gl.DepthAttachment;
import com.shiroha.mmdskin.render.port.IrisBackend;
import com.shiroha.mmdskin.render.scene.RenderScene;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Verified water resolves with MMD at native water-pass completion; other frames use loader events.
 * No terrain draw calls or renderer-private internals are intercepted. Opaque model pixels
 * remain in the entity pass; transparent fragments never seal main depth.
 * Verified Iris water programs can join the list without redirecting terrain draw calls.
 */
public final class WorldTransparencyPipeline {
    private static final IrisBackend IRIS = IrisBackend.current();
    private static final WorldTransparencyPipeline INSTANCE = new WorldTransparencyPipeline();

    /** JVM options override the live GUI configuration, when explicitly provided. */
    static boolean configuredOrOverride(String override, boolean configured) {
        return override == null ? configured : Boolean.parseBoolean(override);
    }

    private static boolean queueEnabled() {
        return configuredOrOverride(System.getProperty("mmdskin.worldTransparencyQueue"),
                ConfigManager.isToonWorldTransparencyQueueEnabled());
    }

    private static boolean debugStages() {
        return configuredOrOverride(System.getProperty("mmdskin.debugTransparencyStages"),
                ConfigManager.isDebugTransparencyStagesEnabled());
    }
    private static boolean debugModels() {
        return configuredOrOverride(System.getProperty("mmdskin.debugTransparencyModels"),
                ConfigManager.isDebugTransparencyModelsEnabled());
    }

    private void modelDecision(String decision, Object detail) {
        if (!debugModels() || debugFrame % 120 != 1 || modelLogCount++ >= 32) return;
        LogManager.getLogger().info("[MMD transparency] model={} decision={} detail={} sourceFbo={}",
                modelName, decision, detail, sourceFbo);
    }

    private static final String FULLSCREEN = """
            #version 430 core
            void main() {
                vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
            }
            """;
    record ProgramKey(int source, boolean additive) {}

    private final Map<ProgramKey, TransparencyProgram> programs = new HashMap<>();
    private final WorldTransparencyStageGate stageGate = new WorldTransparencyStageGate();
    private boolean frame, queueActive, worldScene, queued, fabulous, shaderPack;
    private boolean warnedTargetMismatch;
    private int debugFrame;
    private boolean debugModelLogged;
    private FramebufferColorTarget previousTranslucentColor, previousOpaqueColor, sourceColor;
    private java.util.function.BooleanSupplier irisColorTarget;
    private boolean opaqueDepthCaptured, fallbackDepthCaptured, preTranslucentDepthCaptured;
    private boolean sourceTargetStable;
    private int sourceDepthObjectType, sourceDepthObjectId;
    private int[] sourceDrawBuffers;
    private int modelCaptures;
    private int waterPrograms;
    private boolean waterPending;
    private boolean reportedWaterCapture;
    private int meta, nodes, capacity, resolveProgram, vao, depthTexture, depthFbo;
    private int metaBinding, nodeBinding, sourceFbo, depthFormat;
    private int[] viewport;
    private boolean overflowWarned;
    private boolean additiveOverflowWarned;
    private long lastAdditiveOverflowTimeMs;
    private long additiveOverflowCount;
    private final AsyncOverflowReadback overflowReadback = new AsyncOverflowReadback();
    private final MetadataClearStage metadataClear = new MetadataClearStage();
    private final WaterResolveStage waterResolve = new WaterResolveStage();
    private final java.util.Set<String> reportedFallbacks = new java.util.HashSet<>();
    private boolean reportedCapture;
    private boolean reportedResolve;
    private String modelName = "unknown";
    private int acceptedModels, rejectedModels, modelLogCount;
    private boolean entitiesDepthCaptured;

    private WorldTransparencyPipeline() {}

    /** The public stage must have fired in the preceding frame before we defer any draw. */
    public static void beginFrame(boolean fabulous, boolean supportedShaderMode, boolean shaderPack) {
        var minecraft = net.minecraft.client.Minecraft.getInstance();
        WorldTransparencyProfiler.beginFrame(minecraft != null && minecraft.isWindowActive());
        try (var timing = WorldTransparencyProfiler.measure(Stage.OVERFLOW_ASYNC_POLL, false)) {
            AsyncOverflowReadback.OverflowSample overflow = INSTANCE.overflowReadback.poll();
            if (overflow != null) {
                INSTANCE.reportOverflow(overflow.normalOverflow());
                INSTANCE.reportAdditiveOverflow(overflow.additiveOverflow());
            }
        }
        WorldWaterCapture.endActive();
        INSTANCE.frame = true;
        INSTANCE.debugFrame++;
        INSTANCE.debugModelLogged = false;
        INSTANCE.acceptedModels = INSTANCE.rejectedModels = INSTANCE.modelLogCount = 0;
        INSTANCE.entitiesDepthCaptured = false;
        INSTANCE.modelName = "unknown";
        INSTANCE.shaderPack = shaderPack;
        INSTANCE.sourceColor = null;
        INSTANCE.irisColorTarget = null;
        INSTANCE.sourceDrawBuffers = null;
        INSTANCE.opaqueDepthCaptured = INSTANCE.fallbackDepthCaptured = false;
        INSTANCE.preTranslucentDepthCaptured = false;
        INSTANCE.sourceTargetStable = false;
        INSTANCE.queueActive = INSTANCE.queued = INSTANCE.worldScene = false;
        INSTANCE.modelCaptures = 0;
        INSTANCE.waterPrograms = 0;
        INSTANCE.waterPending = false;
        boolean stageAvailable = INSTANCE.stageGate.beginFrame();
        if (!supportedShaderMode || !stageAvailable || fabulous || !queueEnabled() || !GL.getCapabilities().OpenGL43)
            return;
        try {
            INSTANCE.metaBinding = GL46C.glGetInteger(GL46C.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS) - 2;
            INSTANCE.nodeBinding = INSTANCE.metaBinding + 1;
            INSTANCE.initResolve();
            INSTANCE.fabulous = fabulous;
            INSTANCE.queueActive = true;
        } catch (RuntimeException e) {
            LogManager.getLogger().warn("World transparency unavailable: {}", e.getMessage());
        }
    }

    /**
     * Capture depth available at the loader entity callback, before water.
     * Buffered Iris items may still require the later pre-translucent refresh.
     */
    public static void afterEntities() {
        if (!INSTANCE.frame || !INSTANCE.shaderPack || !INSTANCE.queueActive || !INSTANCE.queued) return;
        FramebufferColorTarget color = FramebufferColorTarget.capture();
        DepthAttachment depth = DepthAttachment.inspect();
        boolean colorMatch = INSTANCE.irisColorTarget != null
                || FramebufferColorTarget.compatible(INSTANCE.sourceColor, color);
        boolean depthMatch = depth != null && depth.objectType() == INSTANCE.sourceDepthObjectType
                && depth.objectId() == INSTANCE.sourceDepthObjectId;
        boolean formatMatch = depth != null && depth.samples() == 0 && depth.format() == INSTANCE.depthFormat;
        boolean viewportMatch = depth != null && depth.contains(INSTANCE.viewport);
        if (!WorldTransparencyStagePolicy.canCaptureOpaqueDepth(
                colorMatch, depthMatch, formatMatch, viewportMatch)) {
            if (debugStages() && INSTANCE.debugFrame % 120 == 1)
                LogManager.getLogger().info("[MMD transparency] after-entities depth mismatch:"
                        + " color={} depth={} expectedDepthType={} expectedDepthId={}",
                        color, depth, INSTANCE.sourceDepthObjectType, INSTANCE.sourceDepthObjectId);
            return;
        }
        INSTANCE.entitiesDepthCaptured = INSTANCE.copyDepthSnapshot(
                GL46C.glGetInteger(GL46C.GL_DRAW_FRAMEBUFFER_BINDING), Stage.DEPTH_ENTITIES);
        INSTANCE.fallbackDepthCaptured |= INSTANCE.entitiesDepthCaptured;
        INSTANCE.tracePixel("after-entities");
        if (debugStages() && INSTANCE.debugFrame % 120 == 1)
            LogManager.getLogger().info("[MMD transparency] after-entities depth captured={}",
                    INSTANCE.entitiesDepthCaptured);
    }

    /**
     * Record the opaque depth AFTER block entities (chests, signs) but BEFORE
     * translucent water. This is still provisional if entity batches are pending;
     * copying at AFTER_PARTICLES would instead treat water as solid geometry.
     *
     * Iris can still have buffered entity draws pending at this loader stage.
     */
    public static void afterOpaqueWorld() {
        if (!INSTANCE.frame) return;
        FramebufferColorTarget opaqueColor = INSTANCE.shaderPack
                ? FramebufferColorTarget.capture() : null;
        INSTANCE.previousOpaqueColor = opaqueColor;
        if (debugStages() && INSTANCE.debugFrame % 120 == 1)
            LogManager.getLogger().info("[MMD transparency] after-block-entities color={},"
                    + " sourceColor={}, queued={}, queueActive={}", opaqueColor,
                    INSTANCE.sourceColor, INSTANCE.queued, INSTANCE.queueActive);
        INSTANCE.opaqueDepthCaptured |= INSTANCE.captureOpaqueDepth("after-block-entities");
    }

    /** After Iris's buffered entity flush, immediately before the terrain translucent layer. */
    public static void beforeWorldTranslucency() {
        if (!INSTANCE.stageGate.beforeTranslucent()) return;
        INSTANCE.preTranslucentDepthCaptured = INSTANCE.captureOpaqueDepth("before-world-translucency");
        INSTANCE.opaqueDepthCaptured |= INSTANCE.preTranslucentDepthCaptured;
    }

    private boolean captureOpaqueDepth(String stage) {
        if (!frame || !shaderPack || !queueActive || !queued) return false;
        // Inspect the framebuffer actually bound at this pre-water stage. A stable
        // Iris colortex0 flip state only verifies color storage: rebinding the old
        // entity FBO does not prove its depth has received the chest's geometry.
        // Sampling that earlier depth and calling it "post-block-entity" can erase
        // chest faces during the later alpha resolve.
        FramebufferColorTarget stageColor = FramebufferColorTarget.capture();
        DepthAttachment attachment = DepthAttachment.inspect();
        // Color callbacks may bind Minecraft's temporary main target. Its depth is
        // usable only when it is the exact entity depth storage; its COLOR is never
        // a destination for deferred alpha before Iris composite/final.
        boolean colorMatch = INSTANCE.irisColorTarget != null
                || FramebufferColorTarget.compatible(INSTANCE.sourceColor, stageColor);
        boolean depthMatch = attachment != null
                && attachment.objectType() == INSTANCE.sourceDepthObjectType
                && attachment.objectId() == INSTANCE.sourceDepthObjectId;
        boolean formatMatch = attachment != null && attachment.samples() == 0
                && attachment.format() == INSTANCE.depthFormat;
        boolean withinViewport = attachment != null && attachment.contains(INSTANCE.viewport);
        if (!WorldTransparencyStagePolicy.canCaptureOpaqueDepth(colorMatch, depthMatch,
                formatMatch, withinViewport)) {
            if (debugStages() && INSTANCE.debugFrame % 120 == 1)
                LogManager.getLogger().info("[MMD transparency] skipping unverified opaque depth:"
                        + " stageColor={}, entityColor={}, stageDepth={}, expectedDepthType={},"
                        + " expectedDepthId={}, expectedFormat={}, stage={}", stageColor, INSTANCE.sourceColor,
                        attachment, INSTANCE.sourceDepthObjectType, INSTANCE.sourceDepthObjectId,
                        INSTANCE.depthFormat, stage);
            return false; // Keep the verified earlier snapshot.
        }
        boolean captured = INSTANCE.copyDepthSnapshot(
                GL46C.glGetInteger(GL46C.GL_DRAW_FRAMEBUFFER_BINDING),
                stage.equals("before-world-translucency") ? Stage.DEPTH_PRE_TRANSLUCENT : Stage.DEPTH_OPAQUE);
        tracePixel(stage);
        if (debugStages() && INSTANCE.debugFrame % 120 == 1)
            LogManager.getLogger().info("[MMD transparency] opaque-depth captured={}, depthTexture={}, stage={}",
                    captured, INSTANCE.depthTexture, stage);
        return captured;
    }

    /**
     * Blit opaque depth into the private texture without altering any GL read/draw
     * attachments or the scissor mode. Reused both for the fallback entity-time
     * depth and the preferred post-block-entity depth.
     */
    private boolean copyDepthSnapshot(int readFbo, Stage stage) {
        try (var timing = WorldTransparencyProfiler.measure(stage, true)) {
        int oldRead = GL46C.glGetInteger(GL46C.GL_READ_FRAMEBUFFER_BINDING);
        int oldDraw = GL46C.glGetInteger(GL46C.GL_DRAW_FRAMEBUFFER_BINDING);
        boolean oldScissor = GL46C.glIsEnabled(GL46C.GL_SCISSOR_TEST);
        try {
            GL46C.glDisable(GL46C.GL_SCISSOR_TEST);
            GL46C.glBindFramebuffer(GL46C.GL_READ_FRAMEBUFFER, readFbo);
            GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, depthFbo);
            int[] v = viewport;
            return DepthAttachment.blit(v[0], v[1], v[0] + v[2], v[1] + v[3],
                    0, 0, v[2], v[3]);
        } finally {
            GL46C.glBindFramebuffer(GL46C.GL_READ_FRAMEBUFFER, oldRead);
            GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, oldDraw);
            if (oldScissor) GL46C.glEnable(GL46C.GL_SCISSOR_TEST);
            else GL46C.glDisable(GL46C.GL_SCISSOR_TEST);
        }
        }
    }

    /** Compose MMD fragments after terrain water/glass, without redirecting any chunk draw. */
    public static void afterWorldTranslucency() {
        if (!INSTANCE.stageGate.afterTranslucent()) return;
        // Remember the actual post-particle backing attachment for the next frame.
        // Iris may wrap the same texture in a different FBO for each render stage.
        FramebufferColorTarget stageColor = INSTANCE.shaderPack
                ? FramebufferColorTarget.capture() : null;
        INSTANCE.previousTranslucentColor = stageColor;
        if (debugStages() && INSTANCE.debugFrame % 120 == 1)
            LogManager.getLogger().info("[MMD transparency] after-particles color={},"
                    + " sourceColor={}, opaqueDepthCaptured={}, fallbackDepthCaptured={}",
                    stageColor, INSTANCE.sourceColor, INSTANCE.opaqueDepthCaptured,
                    INSTANCE.fallbackDepthCaptured);
        try {
            if (INSTANCE.queueActive && INSTANCE.queued) {
                boolean matchedStage = FramebufferColorTarget.compatible(INSTANCE.sourceColor, stageColor);
                boolean savedTargetMatches = INSTANCE.sourceTargetStable && INSTANCE.sourceColorUnchanged();
                if (INSTANCE.irisColorTarget == null && INSTANCE.sourceTargetStable
                        && !matchedStage && !savedTargetMatches) {
                    INSTANCE.queued = false;
                    if (!INSTANCE.warnedTargetMismatch) {
                        INSTANCE.warnedTargetMismatch = true;
                        LogManager.getLogger().warn("Saved Iris primary color attachment changed; "
                                + "skipping stale MMD transparency for this frame.");
                    }
                    return;
                }
                boolean compatible = !INSTANCE.shaderPack
                        || (INSTANCE.opaqueDepthCaptured
                            && (INSTANCE.irisColorTarget != null || matchedStage || savedTargetMatches));
                if (!compatible && !INSTANCE.warnedTargetMismatch) {
                    INSTANCE.warnedTargetMismatch = true;
                    LogManager.getLogger().warn("[MMD transparency] incomplete world stage verification: "
                            + "irisStageTarget={}, matchedStage={}, savedTargetMatches={}, opaqueDepthCaptured={}; "
                            + "using the available pre-water depth snapshot.", INSTANCE.irisColorTarget != null,
                            matchedStage, savedTargetMatches, INSTANCE.opaqueDepthCaptured);
                }
                INSTANCE.resolve(!INSTANCE.shaderPack || matchedStage);
                if (debugModels() && INSTANCE.debugFrame % 120 == 1)
                    LogManager.getLogger().info("[MMD transparency] frame: accepted={} rejected={} "
                            + "modelDraws={} entityDepth={} opaqueDepth={} preTranslucentDepth={} waterPrograms={}",
                            INSTANCE.acceptedModels, INSTANCE.rejectedModels, INSTANCE.modelCaptures,
                            INSTANCE.entitiesDepthCaptured, INSTANCE.opaqueDepthCaptured,
                            INSTANCE.preTranslucentDepthCaptured, INSTANCE.waterPrograms);
            }
        } finally {
            INSTANCE.frame = INSTANCE.queueActive = false;
        }
    }

    public static void endFrame() {
        WorldWaterCapture.endActive();
        boolean missedStage = INSTANCE.stageGate.endFrame();
        if (missedStage && INSTANCE.queueActive && INSTANCE.queued)
            LogManager.getLogger().warn("Deferred {} MMD translucent draws but no external translucent stage fired; "
                    + "disabling the queue next frame", INSTANCE.modelCaptures);
        INSTANCE.frame = INSTANCE.queueActive = INSTANCE.queued = INSTANCE.worldScene = false;
    }

    public static SceneScope modelScene(RenderScene scene) {
        return modelScene(scene, "unknown");
    }

    public static SceneScope modelScene(RenderScene scene, String name) {
        boolean old = INSTANCE.worldScene;
        String previousModel = INSTANCE.modelName;
        INSTANCE.worldScene = scene != null && scene.isWorldScene();
        INSTANCE.modelName = name;
        return new SceneScope(old, previousModel);
    }

    public record SceneScope(boolean previous, String previousModel) implements AutoCloseable {
        @Override public void close() {
            if (INSTANCE.frame && INSTANCE.worldScene && INSTANCE.queued) INSTANCE.tracePixel("model-end");
            INSTANCE.worldScene = previous;
            INSTANCE.modelName = previousModel;
        }
    }

    private void tracePixel(String stage) {
        WorldTransparencyPixelDiagnostics.trace(debugFrame, stage, modelName,
                viewport, meta, nodes, capacity, depthFbo, fallbackDepthCaptured);
    }

    /** Success means the caller may omit model-local peeling, triangle sorting and depth sealing. */
    public static boolean prepareModel() {
        if (!INSTANCE.frame || !INSTANCE.queueActive || !INSTANCE.worldScene) return false;
        // Shader packs may route entities and translucent terrain to unrelated MRTs.
        // Only use the queue with an explicitly verified single primary-color target.
        boolean stableTarget = false;
        if (INSTANCE.shaderPack) {
            FramebufferColorTarget currentColor = FramebufferColorTarget.capture();
            boolean verifiedProfile = IRIS.hasPrimaryColorOutput();
            stableTarget = IRIS.hasStablePrimaryColorOutput();
            boolean lateMatch = FramebufferColorTarget.compatible(
                    currentColor, INSTANCE.previousTranslucentColor);
            boolean opaqueMatch = FramebufferColorTarget.compatible(
                    currentColor, INSTANCE.previousOpaqueColor);
            if (debugStages() && !INSTANCE.debugModelLogged && INSTANCE.debugFrame % 120 == 1) {
                INSTANCE.debugModelLogged = true;
                LogManager.getLogger().info("[MMD transparency] model color={},"
                        + " verifiedProfile={}, previousOpaque={}, previousLate={},"
                        + " opaqueMatch={}, lateMatch={}, stablePrimary={}",
                        currentColor, verifiedProfile, INSTANCE.previousOpaqueColor,
                        INSTANCE.previousTranslucentColor, opaqueMatch, lateMatch, stableTarget);
            }
            // Prove that the public Iris binder selects this verified entity output.
            // The same binder selects the post-deferred side after colortex0 flips.
            // Public loader callbacks binding main color do not prove that main color
            // will survive the later Iris final pass.
            var target = IRIS.worldColorTarget();
            boolean irisTarget = verifiedProfile && target != null && matchesIrisColorTarget(target, currentColor);
            boolean sameSceneTarget = stableTarget && WorldTransparencyStagePolicy.canDeferShaderPack(
                    verifiedProfile, currentColor, INSTANCE.previousOpaqueColor,
                    INSTANCE.previousTranslucentColor);
            if (!sameSceneTarget && !irisTarget)
                return INSTANCE.modelFallback("unverified Iris stage colors/depth", "color=" + currentColor
                        + ", verified=" + verifiedProfile + ", stable=" + stableTarget
                        + ", opaqueMatch=" + opaqueMatch + ", lateMatch=" + lateMatch
                        + ", irisStageTarget=" + irisTarget
                        + ", verification=" + IRIS.targetDiagnostic());
            if (INSTANCE.queued && (INSTANCE.irisColorTarget != null) != irisTarget)
                return INSTANCE.modelFallback("mixed world transparency targets",
                        "queuedIrisTarget=" + (INSTANCE.irisColorTarget != null) + ", requestedIrisTarget=" + irisTarget);
            if (!INSTANCE.queued) INSTANCE.irisColorTarget = irisTarget ? target : null;
        }
        try {
            INSTANCE.program(GL46C.glGetInteger(GL46C.GL_CURRENT_PROGRAM));
            return INSTANCE.prepareStorage(stableTarget);
        } catch (RuntimeException e) {
            LogManager.getLogger().warn("Keeping immediate MMD transparency: {}", e.getMessage());
            return false;
        }
    }

    public static boolean classicDepthPrepass() {
        // Never write translucent MMD depth into the main world buffer during entity
        // submission. Block entities (chests, signs), water, and shader-pack targets
        // can be submitted later, so an early depth-only pass would occlude them.
        return false;
    }

    public static boolean worldFallback(boolean modelJoinedQueue) {
        // A globally active queue does not prove this model passed Iris compatibility
        // checks. A failed admission must never re-enable translucent depth sealing.
        return shouldUseImmediateFallback(INSTANCE.worldScene, INSTANCE.queueActive, modelJoinedQueue);
    }

    static boolean shouldUseImmediateFallback(boolean worldScene, boolean queueActive,
                                               boolean modelJoinedQueue) {
        return worldScene && (!queueActive || !modelJoinedQueue);
    }

    public static boolean worldFallback() {
        // Immediate translucent blending without main-depth sealing. This must remain
        // active for world scenes even if the external translucent stage has passed:
        // a late block-entity/custom renderer must never re-enable depth sealing.
        // queueActive describes the frame, not whether this particular model was
        // accepted. Callers already exclude sharedWorld. A rejected model must
        // never re-enable the translucent depth seal just because other models
        // can use the queue in this frame.
        return INSTANCE.worldScene;
    }

    public static Capture capture() {
        return INSTANCE.captureDraw(false);
    }

    /** Captures additive fragments into the shared world queue using negative-alpha encoding. */
    public static Capture captureAdditive() {
        return INSTANCE.captureDraw(true);
    }

    public static long additiveOverflowCount() {
        return INSTANCE.additiveOverflowCount;
    }

    /** Called after Iris uploads the native water program's state and before its terrain draws. */
    public static WorldWaterCapture beginWaterCapture() {
        if (!INSTANCE.frame || !INSTANCE.queueActive || !INSTANCE.shaderPack || !INSTANCE.queued
                || !INSTANCE.preTranslucentDepthCaptured
                || !Boolean.parseBoolean(System.getProperty("mmdskin.irisWaterCapture", "true"))
                || IRIS.isShadowPass()) return null;
        int program = GL46C.glGetInteger(GL46C.GL_CURRENT_PROGRAM);
        if (program == 0 || GL46C.glGetUniformLocation(program, "MmdWaterCapture") < 0) return null;
        int[] current = new int[4];
        GL46C.glGetIntegerv(GL46C.GL_VIEWPORT, current);
        var depth = DepthAttachment.inspect();
        var color = FramebufferColorTarget.capture();
        boolean sameDepth = depth != null && depth.objectType() == INSTANCE.sourceDepthObjectType
                && depth.objectId() == INSTANCE.sourceDepthObjectId && depth.format() == INSTANCE.depthFormat
                && depth.samples() == 0 && depth.contains(current);
        boolean sameColor = INSTANCE.irisColorTarget != null
                ? matchesIrisColorTarget(INSTANCE.irisColorTarget, color)
                : FramebufferColorTarget.compatible(INSTANCE.sourceColor, color);
        if (!sameDepth || !sameColor || !java.util.Arrays.equals(INSTANCE.viewport, current)) {
            INSTANCE.modelDecision("WATER_FALLBACK", "color=" + color + ", depth=" + depth);
            return null;
        }
        WorldWaterCapture capture;
        try {
            capture = WorldWaterCapture.begin(program, INSTANCE.meta, INSTANCE.nodes,
                    INSTANCE.metaBinding, INSTANCE.nodeBinding, INSTANCE.capacity, INSTANCE.viewport);
        } catch (RuntimeException failure) {
            if (INSTANCE.reportedFallbacks.add("water: " + failure.getMessage()))
                LogManager.getLogger().warn("[MMD transparency] keeping native water draw: {}", failure.toString());
            return null;
        }
        if (capture != null) {
            INSTANCE.waterPrograms++;
            INSTANCE.waterPending = true;
            if (!INSTANCE.reportedWaterCapture) {
                INSTANCE.reportedWaterCapture = true;
                LogManager.getLogger().info("[MMD transparency] Iris water joins shared queue: program={},"
                        + " color={}, depth={}", program, color, depth);
            }
        }
        return capture;
    }

    /** Restore native water color before later entities/particles consume or blend the scene. */
    public static void afterWaterCapture() {
        WorldWaterCapture.endActive();
        if (!INSTANCE.frame || !INSTANCE.queueActive || !INSTANCE.queued || !INSTANCE.waterPending) return;
        INSTANCE.waterPending = false;
        if (WaterResolveStage.enabled()) {
            // Water-only pixels restore native RGB; intersecting pixels compose MMD + water.
            // Empty batches and model-only pixels remain queued for the late stage.
            if (!INSTANCE.resolve(false, null, true)) {
                INSTANCE.queued = true;
                return;
            }
            try (var timing = WorldTransparencyProfiler.measure(Stage.WATER_GPU_CLEAR, true)) {
                INSTANCE.waterResolve.clearResolvedPixels(INSTANCE.meta, INSTANCE.metaBinding,
                        INSTANCE.viewport[2], INSTANCE.viewport[3]);
            }
            INSTANCE.queued = true;
            return;
        }
        int previous = GL46C.glGetInteger(GL46C.GL_SHADER_STORAGE_BUFFER_BINDING);
        int[] header = new int[3];
        try (var timing = WorldTransparencyProfiler.measure(Stage.WATER_READBACK, false)) {
            GL46C.glMemoryBarrier(GL46C.GL_SHADER_STORAGE_BARRIER_BIT | GL46C.GL_BUFFER_UPDATE_BARRIER_BIT);
            GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, INSTANCE.meta);
            GL46C.glGetBufferSubData(GL46C.GL_SHADER_STORAGE_BUFFER, 0, header);
        } finally { GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, previous); }
        int count = header[0] - header[2];
        if (count == 0) return; // Keep the late PMX path for empty/discarded water batches.
        try {
            INSTANCE.resolve(false, header[1]);
        } finally {
            INSTANCE.queueActive = false;
        }
        if (debugStages() && INSTANCE.debugFrame % 120 == 1)
            LogManager.getLogger().info("[MMD transparency] water-stage resolve: fragments={}",
                    Integer.toUnsignedLong(count));
    }

    public static boolean hasWorldQueue() {
        return INSTANCE.frame && INSTANCE.worldScene && INSTANCE.queued;
    }

    private static boolean matchesIrisColorTarget(java.util.function.BooleanSupplier target,
                                                 FramebufferColorTarget expected) {
        int draw = GL46C.glGetInteger(GL46C.GL_DRAW_FRAMEBUFFER_BINDING);
        int read = GL46C.glGetInteger(GL46C.GL_READ_FRAMEBUFFER_BINDING);
        try {
            return target.getAsBoolean() && FramebufferColorTarget.compatible(expected, FramebufferColorTarget.capture());
        } finally {
            GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, draw);
            GL46C.glBindFramebuffer(GL46C.GL_READ_FRAMEBUFFER, read);
        }
    }

    private TransparencyProgram program(int source) {
        return program(source, false);
    }

    private TransparencyProgram program(int source, boolean additive) {
        ProgramKey key = new ProgramKey(source, additive);
        TransparencyProgram cached = programs.get(key);
        if (cached != null && !cached.matches()) {
            cached.close(); programs.remove(key); cached = null;
        }
        if (cached == null) {
            // Preserve other programs' SSBO contracts instead of stealing their binding points.
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer binding = stack.mallocInt(1);
                for (int i = 0; i < GL46C.glGetProgramInterfacei(source, GL46C.GL_SHADER_STORAGE_BLOCK,
                        GL46C.GL_ACTIVE_RESOURCES); i++) {
                    GL46C.glGetProgramResourceiv(source, GL46C.GL_SHADER_STORAGE_BLOCK, i,
                            stack.ints(GL46C.GL_BUFFER_BINDING), null, binding);
                    if (binding.get(0) == metaBinding || binding.get(0) == nodeBinding)
                        throw new IllegalArgumentException("Occupied transparency SSBO binding");
                }
            }
            String captureCall = additive
                    ? "mmdStoreAdditive(MMD_COLOR); discard;"
                    : "mmdStore(MMD_COLOR); discard;";
            cached = new TransparencyProgram(source, bindings(resource("world_transparency_capture.glsl")),
                    captureCall);
            programs.put(key, cached);
        }
        return cached;
    }

    private boolean prepareStorage(boolean stableTarget) {
        int[] current = new int[4]; GL46C.glGetIntegerv(GL46C.GL_VIEWPORT, current);
        int fbo = GL46C.glGetInteger(GL46C.GL_DRAW_FRAMEBUFFER_BINDING);
        if (queued) {
            boolean sameViewport = java.util.Arrays.equals(viewport, current);
            // Different Iris FBO wrappers may share the actual colortex0 + depth attachments.
            if (shaderPack) {
                FramebufferColorTarget nextColor = FramebufferColorTarget.capture();
                DepthAttachment nextDepth = DepthAttachment.inspect();
                boolean sharedDepth = nextDepth != null
                        && nextDepth.objectType() == sourceDepthObjectType
                        && nextDepth.objectId() == sourceDepthObjectId
                        && nextDepth.format() == depthFormat && nextDepth.samples() == 0
                        && nextDepth.contains(current);
                if (!WorldTransparencyStagePolicy.canShareModelTarget(
                        sourceColor, nextColor, sharedDepth, sameViewport))
                    return modelFallback("different model attachments",
                            "fbo=" + fbo + ", sourceFbo=" + sourceFbo
                                    + ", color=" + nextColor + ", expected=" + sourceColor
                                    + ", depth=" + nextDepth + ", sharedDepth=" + sharedDepth);
            } else if (sourceFbo != fbo || !sameViewport) {
                return modelFallback("different model target", "fbo=" + fbo + ", sourceFbo=" + sourceFbo);
            }
            acceptedModels++;
            modelDecision("JOIN_SHARED_QUEUE", "fbo=" + fbo + " sourceFbo=" + sourceFbo);
            return true;
        }
        DepthAttachment depth = DepthAttachment.inspect();
        if (depth == null || depth.format() == 0 || depth.samples() != 0 || !depth.contains(current))
            return modelFallback("unsupported depth target", depth);
        long pixels = (long) current[2] * current[3];
        long maxBlock = GL46C.glGetInteger64(GL46C.GL_MAX_SHADER_STORAGE_BLOCK_SIZE);
        if (pixels * 28 + 16 > maxBlock)
            return modelFallback("fragment buffer limit", "pixels=" + pixels + ", maxBlock=" + maxBlock);
        int oldBuffer = GL46C.glGetInteger(GL46C.GL_SHADER_STORAGE_BUFFER_BINDING);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (!java.util.Arrays.equals(viewport, current) || depthFormat != depth.format() || meta == 0) {
                releaseStorage();
                viewport = current;
                depthFormat = depth.format();
                long budget = Math.max(32, Math.min(512, Integer.getInteger("mmdskin.worldTransparencyMiB", 128))) * 1024L * 1024L;
                capacity = (int) (Math.min(maxBlock, Math.min(budget, pixels * 8 * 16)) / 16);
                meta = allocate(pixels * 28 + 16);
                nodes = allocate((long) capacity * 16);
                initDepth();
            }
            GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, meta);
            try (var timing = WorldTransparencyProfiler.measure(Stage.STORAGE_CLEAR, true)) {
                if (!metadataClear.clear(meta, metaBinding, pixels * 28 + 16)) {
                    GL46C.glClearBufferData(GL46C.GL_SHADER_STORAGE_BUFFER, GL46C.GL_R32UI,
                            GL46C.GL_RED_INTEGER, GL46C.GL_UNSIGNED_INT, stack.ints(0));
                }
            }
            GL46C.glMemoryBarrier(GL46C.GL_BUFFER_UPDATE_BARRIER_BIT | GL46C.GL_SHADER_STORAGE_BARRIER_BIT);
            sourceFbo = fbo;
            if (shaderPack) {
                sourceTargetStable = stableTarget;
                sourceColor = FramebufferColorTarget.capture();
                sourceDepthObjectType = depth.objectType();
                sourceDepthObjectId = depth.objectId();
                sourceDrawBuffers = currentDrawBuffers();
                // Retain entity-time depth before water, even if Iris changes
                // framebuffer targets between the public world stages.
                fallbackDepthCaptured = copyDepthSnapshot(fbo, Stage.DEPTH_INITIAL);
                if (!fallbackDepthCaptured) return modelFallback("pre-water depth copy failed", depth);
            }
            acceptedModels++;
            modelDecision("CREATE_SHARED_QUEUE", "fbo=" + fbo + " color=" + sourceColor);
            if (shaderPack && !reportedCapture) {
                reportedCapture = true;
                LogManager.getLogger().info("[MMD transparency] model capture enabled: fbo={}, color={},"
                        + " stablePrimary={}, irisStageTarget={}, depth={}", sourceFbo, sourceColor,
                        stableTarget, irisColorTarget != null, depth);
            }
            return true;
        } finally {
            GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, oldBuffer);
        }
    }

    private boolean modelFallback(String reason, Object detail) {
        rejectedModels++;
        modelDecision("IMMEDIATE_FALLBACK:" + reason, detail);
        if (shaderPack && reportedFallbacks.add(reason))
            LogManager.getLogger().info("[MMD transparency] immediate model alpha without depth seal: {} ({})",
                    reason, detail);
        return false;
    }

    private void rejectResolve(String reason, Object detail) {
        if (reportedFallbacks.add("resolve: " + reason))
            LogManager.getLogger().warn("[MMD transparency] queued resolve skipped: {} ({})", reason, detail);
    }

    private boolean sourceColorUnchanged() {
        int oldDraw = GL46C.glGetInteger(GL46C.GL_DRAW_FRAMEBUFFER_BINDING);
        try {
            GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, sourceFbo);
            return FramebufferColorTarget.compatible(sourceColor, FramebufferColorTarget.capture());
        } finally {
            GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, oldDraw);
        }
    }

    private static int allocate(long bytes) {
        int buffer = GL46C.glGenBuffers();
        GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, buffer);
        GL46C.glBufferData(GL46C.GL_SHADER_STORAGE_BUFFER, bytes, GL46C.GL_DYNAMIC_DRAW);
        if (GL46C.glGetBufferParameteri64(GL46C.GL_SHADER_STORAGE_BUFFER, GL46C.GL_BUFFER_SIZE) != bytes) {
            GL46C.glDeleteBuffers(buffer);
            throw new IllegalStateException("World transparency buffer allocation failed");
        }
        return buffer;
    }

    private void initDepth() {
        int oldTexture = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
        int oldDraw = GL46C.glGetInteger(GL46C.GL_DRAW_FRAMEBUFFER_BINDING);
        try {
            depthTexture = GL46C.glGenTextures();
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, depthTexture);
            GL46C.glTexStorage2D(GL46C.GL_TEXTURE_2D, 1, depthFormat, viewport[2], viewport[3]);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MIN_FILTER, GL46C.GL_NEAREST);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MAG_FILTER, GL46C.GL_NEAREST);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_COMPARE_MODE, GL46C.GL_NONE);
            depthFbo = GL46C.glGenFramebuffers();
            GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, depthFbo);
            GL46C.glFramebufferTexture2D(GL46C.GL_DRAW_FRAMEBUFFER, GL46C.GL_DEPTH_ATTACHMENT,
                    GL46C.GL_TEXTURE_2D, depthTexture, 0);
            GL46C.glDrawBuffer(GL46C.GL_NONE);
            if (GL46C.glCheckFramebufferStatus(GL46C.GL_DRAW_FRAMEBUFFER) != GL46C.GL_FRAMEBUFFER_COMPLETE)
                throw new IllegalStateException("Incomplete world transparency depth target");
        } finally {
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, oldTexture);
            GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, oldDraw);
        }
    }

    private Capture captureDraw(boolean additive) {
        try (var timing = WorldTransparencyProfiler.measure(Stage.CAPTURE_STATE, false)) {
        int original = GL46C.glGetInteger(GL46C.GL_CURRENT_PROGRAM);
        TransparencyProgram shader = program(original, additive);
        Capture state = new Capture(original, metaBinding, nodeBinding);
        try {
            GL46C.glMemoryBarrier(GL46C.GL_SHADER_STORAGE_BARRIER_BIT);
            bindBuffers();
            shader.bind();
            GL46C.glUniform4i(GL46C.glGetUniformLocation(shader.program, "MmdViewport"),
                    viewport[0], viewport[1], viewport[2], viewport[3]);
            GL46C.glUniform1ui(GL46C.glGetUniformLocation(shader.program, "MmdCapacity"), capacity);
            GL46C.glDepthMask(false);
            if (GL46C.glGetBoolean(GL46C.GL_DEPTH_WRITEMASK))
                throw new IllegalStateException("depthMask(false) was not applied");
            queued = true;
            modelCaptures++;
            return state;
        } catch (RuntimeException e) { state.close(); throw e; }
        }
    }

    private void bindBuffers() {
        GL46C.glBindBufferBase(GL46C.GL_SHADER_STORAGE_BUFFER, metaBinding, meta);
        GL46C.glBindBufferBase(GL46C.GL_SHADER_STORAGE_BUFFER, nodeBinding, nodes);
    }

    /** Restores indexed ranges as well as generic binding; uniforms are copied only at draw time. */
    public static final class Capture implements AutoCloseable {
        private final int program, generic;
        private final boolean depthMask;
        private final Binding first, second;
        private Capture(int program, int firstSlot, int secondSlot) {
            this.program = program;
            generic = GL46C.glGetInteger(GL46C.GL_SHADER_STORAGE_BUFFER_BINDING);
            depthMask = GL46C.glGetBoolean(GL46C.GL_DEPTH_WRITEMASK);
            first = new Binding(firstSlot); second = new Binding(secondSlot);
        }
        @Override public void close() {
            GL46C.glMemoryBarrier(GL46C.GL_SHADER_STORAGE_BARRIER_BIT);
            GL46C.glUseProgram(program);
            GL46C.glDepthMask(depthMask);
            first.restore(); second.restore();
            GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, generic);
        }
    }

    private record Binding(int slot, int buffer, long start, long size) {
        Binding(int slot) {
            this(slot, GL46C.glGetIntegeri(GL46C.GL_SHADER_STORAGE_BUFFER_BINDING, slot),
                    GL46C.glGetInteger64i(GL46C.GL_SHADER_STORAGE_BUFFER_START, slot),
                    GL46C.glGetInteger64i(GL46C.GL_SHADER_STORAGE_BUFFER_SIZE, slot));
        }
        void restore() {
            if (buffer != 0 && size > 0) GL46C.glBindBufferRange(GL46C.GL_SHADER_STORAGE_BUFFER, slot, buffer, start, size);
            else GL46C.glBindBufferBase(GL46C.GL_SHADER_STORAGE_BUFFER, slot, buffer);
        }
    }

    private void initResolve() {
        if (resolveProgram != 0) return;
        int vs = TransparencyProgram.compile(GL46C.GL_VERTEX_SHADER, FULLSCREEN);
        int fs = 0, program = 0;
        try {
            fs = TransparencyProgram.compile(GL46C.GL_FRAGMENT_SHADER, bindings(resource("world_transparency_resolve.frag.glsl")));
            program = GL46C.glCreateProgram();
            GL46C.glAttachShader(program, vs); GL46C.glAttachShader(program, fs); GL46C.glLinkProgram(program);
            if (GL46C.glGetProgrami(program, GL46C.GL_LINK_STATUS) == 0)
                throw new IllegalStateException(GL46C.glGetProgramInfoLog(program));
            resolveProgram = program;
            vao = GL46C.glGenVertexArrays();
        } catch (RuntimeException e) {
            if (program != 0) GL46C.glDeleteProgram(program);
            throw e;
        } finally {
            GL46C.glDeleteShader(vs);
            if (fs != 0) GL46C.glDeleteShader(fs);
        }
    }

    private void resolve(boolean matchedStage) {
        resolve(matchedStage, null);
    }

    private void resolve(boolean matchedStage, Integer capturedOverflow) {
        resolve(matchedStage, capturedOverflow, false);
    }

    private boolean resolve(boolean matchedStage, Integer capturedOverflow, boolean waterStage) {
        try (var timing = WorldTransparencyProfiler.measure(waterStage ? Stage.WATER_RESOLVE : Stage.RESOLVE, true);
             ResolveState state = new ResolveState(metaBinding, nodeBinding,
                sourceFbo, sourceDrawBuffers)) {
            // A shader pack's current depthtex0 can include water, while depthtex1
            // still represents opaque block entities. The earlier snapshot must
            // survive unchanged until the post-particle composite.
            int destination = shaderPack && !matchedStage ? sourceFbo : state.drawFbo;
            int[] irisDrawBuffers = null;
            if (shaderPack && irisColorTarget != null) {
                if (!irisColorTarget.getAsBoolean()) {
                    rejectResolve("Iris target binding failed", "queued fragments cannot use temporary main color");
                    return false;
                }
                var color = FramebufferColorTarget.capture();
                var depth = DepthAttachment.inspect();
                if ((sourceTargetStable && !FramebufferColorTarget.compatible(sourceColor, color))
                        || !WorldTransparencyStagePolicy.canResolveIrisColor(sourceColor, color,
                        depth != null && depth.objectType() == sourceDepthObjectType
                                && depth.objectId() == sourceDepthObjectId && depth.format() == depthFormat
                                && depth.samples() == 0 && depth.contains(viewport))) {
                    rejectResolve("Iris target changed", "color=" + color + ", depth=" + depth);
                    return false;
                }
                destination = GL46C.glGetInteger(GL46C.GL_DRAW_FRAMEBUFFER_BINDING);
                irisDrawBuffers = currentDrawBuffers();
            }
            state.resolveFbo = destination;
            state.resolveDrawBuffers = irisDrawBuffers;
            if (debugStages() && shaderPack && debugFrame % 120 == 1)
                LogManager.getLogger().info("[MMD transparency] resolve sourceFbo={}, destination={},"
                        + " stablePrimary={}, irisStageTarget={}, opaqueDepthCaptured={}, waterPrograms={}",
                        sourceFbo, destination, sourceTargetStable, irisColorTarget != null, opaqueDepthCaptured,
                        waterPrograms);
            if (!shaderPack) {
                fallbackDepthCaptured = copyDepthSnapshot(sourceFbo, Stage.DEPTH_RESOLVE);
                if (!fallbackDepthCaptured)
                    throw new IllegalStateException("World transparency depth copy failed");
            } else if (!fallbackDepthCaptured) {
                // Later depthtex0 may already contain water. Never resample it
                // as an opaque cutoff after a shader-pack target change.
                throw new IllegalStateException("Missing shader-pack pre-water depth snapshot");
            }
            GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, destination);
            tracePixel("before-resolve");
            // Iris's other colortex material channels must remain untouched.
            if (shaderPack) GL46C.glDrawBuffer(GL46C.GL_COLOR_ATTACHMENT0);
            bindBuffers();
            GL46C.glMemoryBarrier(GL46C.GL_SHADER_STORAGE_BARRIER_BIT | GL46C.GL_BUFFER_UPDATE_BARRIER_BIT);
            GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, meta);
            // Overflow only controls a diagnostic warning; the GPU handles its weighted tail.
            if (capturedOverflow != null) reportOverflow(capturedOverflow);
            else if (AsyncOverflowReadback.enabled()) {
                try (var readback = WorldTransparencyProfiler.measure(Stage.OVERFLOW_ASYNC_ISSUE, true)) {
                    overflowReadback.issue(meta);
                }
            } else {
                try (var readback = WorldTransparencyProfiler.measure(Stage.OVERFLOW_SYNC_READBACK, false);
                     MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer overflow = stack.mallocInt(3);
                    GL46C.glGetBufferSubData(GL46C.GL_SHADER_STORAGE_BUFFER, 4, overflow);
                    reportOverflow(overflow.get(0));
                    reportAdditiveOverflow(overflow.get(2));
                }
            }
            GL46C.glActiveTexture(GL46C.GL_TEXTURE0);
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, depthTexture);
            GL46C.glBindSampler(0, 0);
            GL46C.glUseProgram(resolveProgram);
            GL46C.glUniform1i(GL46C.glGetUniformLocation(resolveProgram, "MmdWaterResolve"), waterStage ? 1 : 0);
            GL46C.glUniform1i(GL46C.glGetUniformLocation(resolveProgram, "MmdOpaqueDepth"), 0);
            GL46C.glUniform4i(GL46C.glGetUniformLocation(resolveProgram, "MmdViewport"),
                    viewport[0], viewport[1], viewport[2], viewport[3]);
            GL46C.glBindVertexArray(vao);
            GL46C.glEnablei(GL46C.GL_BLEND, 0);
            GL46C.glBlendEquationSeparatei(0, GL46C.GL_FUNC_ADD, GL46C.GL_FUNC_ADD);
            GL46C.glBlendFuncSeparatei(0, GL46C.GL_ONE, GL46C.GL_ONE_MINUS_SRC_ALPHA, GL46C.GL_ONE, GL46C.GL_ONE_MINUS_SRC_ALPHA);
            GL46C.glDisable(GL46C.GL_CULL_FACE);
            GL46C.glDisable(GL46C.GL_SCISSOR_TEST);
            // Water already applied its native alpha blend; only its RGB was deferred.
            GL46C.glColorMaski(0, true, true, true, waterPrograms == 0);
            GL46C.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            // Fabulous needs a nearest depth for its later layer merge, but main opaque depth stays intact.
            if (fabulous && destination != sourceFbo) {
                GL46C.glEnable(GL46C.GL_DEPTH_TEST); GL46C.glDepthFunc(GL46C.GL_ALWAYS); GL46C.glDepthMask(true);
            } else {
                GL46C.glDisable(GL46C.GL_DEPTH_TEST); GL46C.glDepthMask(false);
            }
            try (var draw = WorldTransparencyProfiler.measure(waterStage ? Stage.WATER_RESOLVE_DRAW : Stage.RESOLVE_DRAW, true)) {
                GL46C.glDrawArrays(GL46C.GL_TRIANGLES, 0, 3);
            }
            tracePixel("after-resolve");
            if (shaderPack && !reportedResolve) {
                reportedResolve = true;
                LogManager.getLogger().info("[MMD transparency] queued resolve completed: sourceFbo={},"
                        + " destinationFbo={}, color={}, irisStageTarget={}, opaqueDepthCaptured={}",
                        sourceFbo, destination, FramebufferColorTarget.capture(), irisColorTarget != null,
                        opaqueDepthCaptured);
            }
            return true;
        } finally { queued = false; }
    }

    private void reportOverflow(int count) {
        if (count == 0 || overflowWarned) return;
        overflowWarned = true;
        LogManager.getLogger().warn("World transparency pool exhausted; overflow uses a weighted tail. "
                + "Increase -Dmmdskin.worldTransparencyMiB (32..512) if needed.");
    }

    private void reportAdditiveOverflow(int count) {
        if (count == 0) return;
        additiveOverflowCount += Integer.toUnsignedLong(count);
        long now = System.currentTimeMillis();
        if (additiveOverflowWarned && now - lastAdditiveOverflowTimeMs < 10_000L) return;
        additiveOverflowWarned = true;
        lastAdditiveOverflowTimeMs = now;
        LogManager.getLogger().warn("World transparency pool exhausted for {} additive fragments "
                + "(dropped instead of polluting normal opacity tail; total={}). "
                + "Increase -Dmmdskin.worldTransparencyMiB (32..512) if needed.",
                Integer.toUnsignedLong(count), additiveOverflowCount);
    }

    private static final class ResolveState implements AutoCloseable {
        final int drawFbo = GL46C.glGetInteger(GL46C.GL_DRAW_FRAMEBUFFER_BINDING);
        final int readFbo = GL46C.glGetInteger(GL46C.GL_READ_FRAMEBUFFER_BINDING);
        final int vertexArray = GL46C.glGetInteger(GL46C.GL_VERTEX_ARRAY_BINDING);
        final int active = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
        final int depthFunc = GL46C.glGetInteger(GL46C.GL_DEPTH_FUNC);
        final int rgbEquation = GL46C.glGetInteger(GL46C.GL_BLEND_EQUATION_RGB);
        final int alphaEquation = GL46C.glGetInteger(GL46C.GL_BLEND_EQUATION_ALPHA);
        final int srcRgb = GL46C.glGetInteger(GL46C.GL_BLEND_SRC_RGB), dstRgb = GL46C.glGetInteger(GL46C.GL_BLEND_DST_RGB);
        final int srcAlpha = GL46C.glGetInteger(GL46C.GL_BLEND_SRC_ALPHA), dstAlpha = GL46C.glGetInteger(GL46C.GL_BLEND_DST_ALPHA);
        final boolean blend = GL46C.glIsEnabledi(GL46C.GL_BLEND, 0), depth = GL46C.glIsEnabled(GL46C.GL_DEPTH_TEST);
        final boolean cull = GL46C.glIsEnabled(GL46C.GL_CULL_FACE), scissor = GL46C.glIsEnabled(GL46C.GL_SCISSOR_TEST);
        final boolean[] color = new boolean[4];
        final int[] viewport = new int[4];
        final int sourceFbo;
        final int[] sourceDrawBuffers, originalDrawBuffers;
        final int texture, sampler;
        final Capture capture;
        int resolveFbo;
        int[] resolveDrawBuffers;
        ResolveState(int first, int second, int sourceFbo, int[] sourceDrawBuffers) {
            this.sourceFbo = sourceFbo;
            this.sourceDrawBuffers = sourceDrawBuffers;
            originalDrawBuffers = currentDrawBuffers();
            GL46C.glGetIntegerv(GL46C.GL_VIEWPORT, viewport);
            capture = new Capture(GL46C.glGetInteger(GL46C.GL_CURRENT_PROGRAM), first, second);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                var mask = stack.malloc(4); GL46C.glGetBooleani_v(GL46C.GL_COLOR_WRITEMASK, 0, mask);
                for (int i = 0; i < 4; i++) color[i] = mask.get(i) != 0;
            }
            GL46C.glActiveTexture(GL46C.GL_TEXTURE0);
            texture = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
            sampler = GL46C.glGetIntegeri(GL46C.GL_SAMPLER_BINDING, 0);
            GL46C.glActiveTexture(active);
        }
        @Override public void close() {
            if (resolveDrawBuffers != null) {
                GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, resolveFbo);
                GL46C.glDrawBuffers(resolveDrawBuffers);
            }
            // glDrawBuffer mutates FBO state; do not pollute Iris's MRT mapping
            // or the original entity FBO if the post-particle stage uses another FBO.
            if (resolveDrawBuffers == null && sourceDrawBuffers != null && sourceFbo != drawFbo) {
                GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, sourceFbo);
                GL46C.glDrawBuffers(sourceDrawBuffers);
            }
            GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL46C.glDrawBuffers(originalDrawBuffers);
            GL46C.glBindFramebuffer(GL46C.GL_READ_FRAMEBUFFER, readFbo);
            GL46C.glBindVertexArray(vertexArray);
            GL46C.glActiveTexture(GL46C.GL_TEXTURE0); GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, texture);
            GL46C.glBindSampler(0, sampler); GL46C.glActiveTexture(active);
            GL46C.glDepthFunc(depthFunc);
            GL46C.glBlendEquationSeparatei(0, rgbEquation, alphaEquation);
            GL46C.glBlendFuncSeparatei(0, srcRgb, dstRgb, srcAlpha, dstAlpha);
            GL46C.glColorMaski(0, color[0], color[1], color[2], color[3]);
            if (blend) GL46C.glEnablei(GL46C.GL_BLEND, 0); else GL46C.glDisablei(GL46C.GL_BLEND, 0);
            GL46C.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            enabled(GL46C.GL_DEPTH_TEST, depth);
            enabled(GL46C.GL_CULL_FACE, cull); enabled(GL46C.GL_SCISSOR_TEST, scissor);
            capture.close();
        }
        private static void enabled(int cap, boolean value) { if (value) GL46C.glEnable(cap); else GL46C.glDisable(cap); }
    }

    private static int[] currentDrawBuffers() {
        int count = GL46C.glGetInteger(GL46C.GL_MAX_DRAW_BUFFERS);
        int[] slots = new int[count];
        for (int i = 0; i < count; i++)
            slots[i] = GL46C.glGetInteger(GL46C.GL_DRAW_BUFFER0 + i);
        return slots;
    }

    private String bindings(String text) {
        return text.replace("MMD_META_BINDING", Integer.toString(metaBinding)).replace("MMD_NODE_BINDING", Integer.toString(nodeBinding));
    }

    private static String resource(String name) {
        try (var stream = WorldTransparencyPipeline.class.getResourceAsStream("/assets/mmdskin/shader/" + name)) {
            if (stream == null) throw new IllegalStateException("Missing shader " + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) { throw new IllegalStateException(e); }
    }

    private void releaseStorage() {
        if (meta != 0) GL46C.glDeleteBuffers(meta);
        if (nodes != 0) GL46C.glDeleteBuffers(nodes);
        if (depthTexture != 0) GL46C.glDeleteTextures(depthTexture);
        if (depthFbo != 0) GL46C.glDeleteFramebuffers(depthFbo);
        meta = nodes = depthTexture = depthFbo = 0;
    }

    public static void release() {
        endFrame();
        WorldWaterCapture.release();
        INSTANCE.overflowReadback.close();
        INSTANCE.metadataClear.close();
        INSTANCE.waterResolve.close();
        WorldTransparencyProfiler.release();
        IRIS.resetTransparencyVerification();
        INSTANCE.programs.values().forEach(TransparencyProgram::close); INSTANCE.programs.clear();
        INSTANCE.releaseStorage(); INSTANCE.viewport = null;
        INSTANCE.previousTranslucentColor = INSTANCE.previousOpaqueColor = INSTANCE.sourceColor = null;
        INSTANCE.irisColorTarget = null;
        INSTANCE.opaqueDepthCaptured = false;
        INSTANCE.reportedFallbacks.clear();
        INSTANCE.reportedCapture = false;
        INSTANCE.reportedResolve = false;
        INSTANCE.reportedWaterCapture = false;
        INSTANCE.sourceDrawBuffers = null;
        if (INSTANCE.resolveProgram != 0) GL46C.glDeleteProgram(INSTANCE.resolveProgram);
        if (INSTANCE.vao != 0) GL46C.glDeleteVertexArrays(INSTANCE.vao);
        INSTANCE.resolveProgram = INSTANCE.vao = 0;
    }
}
