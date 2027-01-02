package com.shiroha.mmdskin.render.vfx;

import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.bridge.runtime.NativeModelQueryPort;
import com.shiroha.mmdskin.render.port.IrisBackend;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelInstance;
import com.shiroha.mmdskin.player.vfx.PlayerVfxBinding;
import com.shiroha.mmdskin.player.vfx.PlayerVfxClientRuntime;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.pipeline.LightingHelper;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.vfx.VfxDiagnostic;
import com.shiroha.mmdskin.vfx.VfxInstance;
import com.shiroha.mmdskin.vfx.VfxLimits;
import com.shiroha.mmdskin.vfx.VfxManifest;
import com.shiroha.mmdskin.vfx.VfxPlanBinder;
import com.shiroha.mmdskin.vfx.VfxRuntimePorts;
import net.minecraft.client.player.AbstractClientPlayer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates owner dynamic surface material scopes and independent {@code attached_prop} draws.
 * <p>
 * Props are submitted ONLY AFTER the owner's main render has returned, {@link VfxOwnerScope#isSubmitted()}
 * is true, and all parent GL/EffectPack/WorldTransparency scopes have exited. Each prop is wrapped in
 * {@code try/finally} so any failure never corrupts PoseStack or stops subsequent draws.
 */
public final class VfxRenderCoordinator {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final float MIN_VISIBLE_ALPHA = 0.001f;
    private static final Vector3f ZERO_TRANSLATION = new Vector3f(0.0f, 0.0f, 0.0f);
    private static final AtomicLong BATCH_SPLIT_COUNT = new AtomicLong();
    private static final AtomicLong UNVERIFIED_TARGET_COUNT = new AtomicLong();
    private static final VfxDiagnostic.Collector DIAGNOSTICS = new VfxDiagnostic.Collector();
    private static final ThreadLocal<DeferredBodyMaterial> DEFERRED_BODY_MATERIAL = new ThreadLocal<>();

    private record DeferredBodyMaterial(long modelHandle, VfxMaterialSnapshot snapshot) { }

    private static volatile NativeModelQueryPort modelQueryPort = NativeModelQueryPort.noop();

    private VfxRenderCoordinator() {
    }

    public static void stashDeferredBodyMaterial(long modelHandle, VfxMaterialSnapshot snapshot) {
        if (modelHandle == 0L || snapshot == null || snapshot.isEmpty()) {
            DEFERRED_BODY_MATERIAL.remove();
            return;
        }
        DEFERRED_BODY_MATERIAL.set(new DeferredBodyMaterial(modelHandle, snapshot));
    }

    public static void clearDeferredBodyMaterial() {
        DEFERRED_BODY_MATERIAL.remove();
    }

    /** Consumes a stashed TaCZ first-person body material snapshot when no scope is already open. */
    public static VfxMaterialScope openDeferredBodyMaterialIfPresent(long modelHandle) {
        if (VfxMaterialScope.current() != null) {
            return null;
        }
        DeferredBodyMaterial deferred = DEFERRED_BODY_MATERIAL.get();
        if (deferred == null) {
            return null;
        }
        DEFERRED_BODY_MATERIAL.remove();
        if (deferred.modelHandle() != modelHandle) {
            return null;
        }
        return VfxMaterialScope.open(deferred.snapshot());
    }

    public static void configureModelQueryPort(NativeModelQueryPort queryPort) {
        modelQueryPort = queryPort != null ? queryPort : NativeModelQueryPort.noop();
    }

    public static void recordBatchSplit() {
        BATCH_SPLIT_COUNT.incrementAndGet();
    }

    public static long batchSplitCount() {
        return BATCH_SPLIT_COUNT.get();
    }

    public static void recordUnverifiedTarget(String channel) {
        UNVERIFIED_TARGET_COUNT.incrementAndGet();
        VfxDiagnostic diag = VfxDiagnostic.warn(
                "", channel == null ? "" : channel, "$.render." + (channel == null ? "" : channel),
                VfxDiagnostic.Code.TARGET_UNVERIFIED,
                "Render target/output slot could not be verified for " + channel,
                "skip_unverified_draw");
        if (DIAGNOSTICS.add(diag)) {
            LOGGER.warn("[MMD VFX] Unverified render target for {}; draw skipped", channel);
        }
    }

    public static long unverifiedTargetCount() {
        return UNVERIFIED_TARGET_COUNT.get();
    }

    public static PlayerVfxBinding resolveOwnerBinding(AbstractClientPlayer player, ManagedModel modelData) {
        return PlayerVfxClientRuntime.get().resolveOrBindForRender(player, modelData, modelQueryPort);
    }

    /**
     * Reads subscribed raw and effective morph weights from the owner's latest completed evaluation
     * revision in a single {@code copyVfxPose} JNI call and forwards them into
     * {@link PlayerVfxClientRuntime#updateMorphWeights}. Zero-cost no-op when no morphs are subscribed.
     */
    public static void syncOwnerMorphWeights(PlayerVfxBinding binding,
                                             BaseModelInstance ownerBase,
                                             double nowSeconds) {
        VfxPropController controller = VfxPropController.active();
        if (controller == null || binding == null || ownerBase == null || binding.plan() == null
                || binding.instance() == null || binding.instance().isDisposed()) {
            return;
        }
        Set<String> rawNames = null;
        Set<String> effNames = null;
        for (VfxPlanBinder.BoundEffect bound : binding.plan().effects().values()) {
            if (!bound.isUsable()) {
                continue;
            }
            if (bound.def().when() instanceof VfxManifest.MorphWhen mw) {
                if (mw.source() == VfxManifest.MorphSource.EFFECTIVE) {
                    if (effNames == null) effNames = new LinkedHashSet<>();
                    effNames.add(mw.morph());
                } else {
                    if (rawNames == null) rawNames = new LinkedHashSet<>();
                    rawNames.add(mw.morph());
                }
            }
        }
        if (rawNames == null && effNames == null) {
            return;
        }
        List<String> rawList = rawNames == null ? List.of() : new ArrayList<>(rawNames);
        List<String> effList = effNames == null ? List.of() : new ArrayList<>(effNames);
        VfxPoseReader.BatchPoseResult batch = controller.poseReader().readBatchPose(
                binding.modelHandle(),
                binding.managedModel(),
                ownerBase.completedEvaluationRevision(),
                binding.selectedModelFile(),
                List.of(),
                rawList,
                effList);
        if (batch.valid() && batch.morphsAvailable()) {
            PlayerVfxClientRuntime.get().updateMorphWeights(
                    binding.ownerKey(), batch.rawMorphs(), batch.effectiveMorphs(), nowSeconds);
        }
    }

    /**
     * Evaluates dynamic surface overrides for the owner body ({@code "owner"}) at {@code nowSeconds}.
     * Safe to call in third-person, first-person, and shadow passes (never advances logic or spawns props).
     */
    public static VfxMaterialSnapshot evaluateOwnerMaterialSnapshot(PlayerVfxBinding binding,
                                                                    double nowSeconds,
                                                                    boolean shadowPass) {
        if (binding == null || binding.instance() == null || binding.instance().isDisposed()
                || binding.plan() == null) {
            return VfxMaterialSnapshot.EMPTY;
        }
        VfxRuntimePorts.FrameState frameState = binding.instance().evaluate(nowSeconds);
        boolean dissolveSupported = supportsDissolve(shadowPass);
        return VfxMaterialEvaluator.evaluate(
                VfxLimits.OWNER_MODEL_ID,
                binding.plan(),
                frameState,
                nowSeconds,
                false,
                VfxManifest.PropBlend.SURFACE,
                dissolveSupported,
                rel -> VfxTextureResolver.resolve(binding.ownerKey(), binding.actorRoot(), binding.ownerModelName(), rel),
                DIAGNOSTICS);
    }

    public static boolean supportsDissolve(boolean shadowPass) {
        boolean shaderPack = IrisBackend.current().isShaderPackActive();
        boolean toonEnabled = ConfigManager.isToonRenderingEnabled();
        if (shadowPass) {
            return !shaderPack || !ConfigManager.isShadowOpaque();
        }
        return toonEnabled && (!shaderPack || !ConfigManager.isShadowOpaque());
    }

    /**
     * Renders all active/fading attached props for {@code binding}.
     * Call only when {@code ownerScope != null && ownerScope.isSubmitted()}.
     */
    public static void renderOwnerProps(PlayerVfxBinding binding,
                                        VfxOwnerScope ownerScope,
                                        int packedLight,
                                        double nowSeconds) {
        VfxPropController controller = VfxPropController.active();
        if (controller == null || binding == null || ownerScope == null || !ownerScope.isSubmitted()) {
            return;
        }
        renderOwnerProps(controller, binding, ownerScope, packedLight, nowSeconds);
    }

    static void renderOwnerProps(VfxPropController controller,
                                 PlayerVfxBinding binding,
                                 VfxOwnerScope ownerScope,
                                 int packedLight,
                                 double nowSeconds) {
        renderOwnerProps(controller, binding, ownerScope, packedLight, nowSeconds, null);
    }

    static void renderOwnerProps(VfxPropController controller, PlayerVfxBinding binding, VfxOwnerScope ownerScope,
                                 int packedLight, double nowSeconds, Matrix4f previewView) {
        if (controller == null || binding == null || ownerScope == null || !ownerScope.isSubmitted()) {
            return;
        }
        float ownerAlpha = ownerScope.ownerGlobalAlpha();
        if (ownerAlpha < MIN_VISIBLE_ALPHA) {
            return;
        }
        Matrix4f ownerRootA = ownerScope.ownerRootPoseA();
        LightingHelper.LightData ownerLight = ownerScope.ownerLightData();
        VfxInstance vfxInstance = binding.instance();
        VfxPlanBinder.BoundPlan plan = binding.plan();
        if (vfxInstance == null || vfxInstance.isDisposed() || plan == null) {
            return;
        }
        VfxPoseReader poseReader = controller.poseReader();
        VfxRuntimePorts.FrameState frameState = vfxInstance.evaluate(nowSeconds);
        Matrix4f boneGlobalB = new Matrix4f();
        Matrix4f localOffsetL = new Matrix4f();
        Matrix4f desiredPropPose = new Matrix4f();
        boolean dissolveSupported = supportsDissolve(false);
        VfxSocketFrame sockets = plan.hasPrimitives() ? new VfxSocketFrame(binding, poseReader, ownerRootA) : null;

        for (VfxPlanBinder.BoundEffect boundEffect : plan.effects().values()) {
            if (boundEffect.status() == VfxPlanBinder.BindingStatus.DISABLED) {
                continue;
            }
            if (!(boundEffect.def() instanceof VfxManifest.PropEffect propEffect)) {
                continue;
            }
            VfxRuntimePorts.EffectSnapshot snap = frameState.effect(propEffect.id());
            if (snap == null || !snap.visible()) {
                continue;
            }
            float effectiveAlpha = ownerAlpha * snap.alpha();
            if (effectiveAlpha < MIN_VISIBLE_ALPHA) {
                continue;
            }
            VfxManifest.SocketDef socket = plan.manifest().sockets().get(propEffect.socket());
            if (socket == null) {
                continue;
            }

            try {
                ManagedModel propManaged = controller.acquireReadyProp(
                        binding.ownerKey(), propEffect.id(), vfxInstance, snap.animFrame(), nowSeconds);
                if (propManaged == null || propManaged.modelInstance() == null) {
                    continue;
                }
                ModelInstance propModel = propManaged.modelInstance();
                if (propModel.getModelHandle() == 0L) {
                    continue;
                }

                // Read owner socket bone global matrix B (column-major, no transpose, no fallback).
                if (!poseReader.readGlobalBoneMatrix(
                        binding.modelHandle(),
                        binding.managedModel(),
                        binding.selectedModelFile(),
                        propEffect.id(),
                        socket.id(),
                        socket.bone(),
                        boneGlobalB)) {
                    continue;
                }

                VfxPropMath.computeLocalOffset(socket.offset(), socket.rotationDeg(), localOffsetL);
                VfxPropMath.computeDesiredPropPose(ownerRootA, boneGlobalB, localOffsetL, propEffect.scale(), desiredPropPose);
                if (!VfxPropMath.isFinite(desiredPropPose)) {
                    continue;
                }

                VfxMaterialSnapshot propSnapshot = VfxMaterialEvaluator.evaluate(
                        propEffect.id(),
                        plan,
                        frameState,
                        nowSeconds,
                        propEffect.lighting() == VfxManifest.PropLighting.UNLIT,
                        propEffect.blend(),
                        dissolveSupported && propEffect.blend() != VfxManifest.PropBlend.ADDITIVE,
                        rel -> VfxTextureResolver.resolve(binding.ownerKey(), binding.actorRoot(), binding.ownerModelName(), rel),
                        DIAGNOSTICS);
                RenderScene propScene = propEffect.blend() == VfxManifest.PropBlend.ADDITIVE
                        ? RenderScene.VFX_PROP_NO_OUTLINE
                        : RenderScene.VFX_PROP;
                if (previewView != null) {
                    propScene = propEffect.blend() == VfxManifest.PropBlend.ADDITIVE
                            ? RenderScene.VFX_PREVIEW_ADDITIVE : RenderScene.VFX_PREVIEW_PROP;
                }

                PoseStack propStack = new PoseStack();
                propStack.pushPose();
                try {
                    // MC 1.20.1 PoseStack lacks mulPose(Matrix4f); update both pose and normal matrices.
                    if (previewView != null) mulPoseMatrixAndNormal(propStack, previewView);
                    mulPoseMatrixAndNormal(propStack, desiredPropPose);
                    if (propModel instanceof BaseModelInstance propBase) {
                        propBase.setGlobalAlpha(effectiveAlpha);
                    }
                    try (VfxMaterialScope matScope = VfxMaterialScope.open(propSnapshot);
                         VfxPropRenderScope lightScope = VfxPropRenderScope.open(ownerLight)) {
                        propModel.render(null, 0.0f, 0.0f, ZERO_TRANSLATION, 0.0f,
                                propStack, packedLight, propScene);
                        if (sockets != null) sockets.addProp(propEffect.id(), propManaged, desiredPropPose, snap.generation());
                    }
                } finally {
                    propStack.popPose();
                }
            } catch (RuntimeException failure) {
                LOGGER.warn("[MMD VFX] Error rendering prop '{}' for owner {}: {}",
                        propEffect.id(), binding.ownerKey().asStableId(), failure.getMessage());
            }
        }
        if (sockets != null) {
            VfxPrimitiveRuntime.render(binding, sockets, frameState, ownerAlpha, previewView);
        }
    }

    /** MC 1.20.1 equivalent of MC 1.21's {@code PoseStack.mulPose(Matrix4f)}. */
    private static void mulPoseMatrixAndNormal(PoseStack stack, Matrix4f transform) {
        PoseStack.Pose last = stack.last();
        last.pose().mul(transform);
        Matrix3f normalMatrix = new Matrix3f(transform);
        if (Math.abs(normalMatrix.determinant()) > 1e-12f) {
            normalMatrix.invert().transpose();
            last.normal().mul(normalMatrix);
        }
    }
}
