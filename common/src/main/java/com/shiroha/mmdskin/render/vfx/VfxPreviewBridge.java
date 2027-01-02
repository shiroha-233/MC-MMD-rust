package com.shiroha.mmdskin.render.vfx;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.bridge.runtime.NativeRuntimeBridgeHolder;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.model.runtime.ModelSubjectKind;
import com.shiroha.mmdskin.player.render.PaperDollRenderScope;
import com.shiroha.mmdskin.player.vfx.PlayerVfxBinding;
import com.shiroha.mmdskin.player.vfx.PlayerVfxClientRuntime;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.pipeline.LightingHelper;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.vfx.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL46C;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** A private repository subject, event stream and clock. No preview input reaches the player adapter. */
public final class VfxPreviewBridge implements AutoCloseable {
    private static final int FULL_BRIGHT = 0xF000F0;
    private final UUID id = UUID.randomUUID();
    private final ModelRequestKey key;
    private final Map<String, Float> weights = new LinkedHashMap<>();
    private ManagedModel actor;
    private VfxModelCatalog catalog = VfxModelCatalog.empty();
    private PlayerVfxBinding binding;
    private CompletableFuture<VfxManifest.LoadResult> reloading;
    private VfxManifest.LoadResult.Valid current;
    private List<String> errors = List.of();
    private String manifest = "";
    private long previous, swings, hookCounter, generation;
    private String hook;
    private boolean paused, closed, sprint;
    private double time, lastAttack = -10;

    public VfxPreviewBridge(String modelName, String pmxVariant) {
        key = new ModelRequestKey(ModelSubjectKind.OTHER, "vfx-preview/" + id, modelName, pmxVariant);
    }

    public String status() {
        if (closed) return "Closed";
        if (actor == null || reloading != null) return "Loading…";
        if (binding == null) return errors.isEmpty() ? "—" : "VFX ×";
        return String.format(Locale.ROOT, "%s   %.2f s   %s", manifest, time, paused ? "Ⅱ" : "▶");
    }

    public List<String> morphNames() { return catalog.morphs(); }

    public List<String> diagnostics() {
        List<String> lines = new ArrayList<>(errors);
        if (binding != null) {
            append(lines, binding.plan().diagnostics());
            var frame = binding.instance().evaluate(time);
            for (var b : binding.plan().effects().values()) {
                var e = frame.effect(b.def().id());
                lines.add(b.def().id() + " · " + b.status() + (e == null ? "" : " · " + e.phase()));
            }
        }
        for (int i = 0; i < catalog.bones().size(); i++) lines.add("B[" + i + "] " + catalog.bones().get(i));
        for (int i = 0; i < catalog.materials().size(); i++) lines.add("M[" + i + "] " + catalog.materials().get(i));
        return lines;
    }

    private static void append(List<String> lines, List<VfxDiagnostic> issues) {
        for (var issue : issues) lines.add(issue.code() + " " + issue.effectId() + " " + issue.fieldPath() + " " + issue.reason());
    }

    public void cast() { hook = "preview-" + ++hookCounter; update(false); }
    public void reel() { hook = null; update(false); }
    public void bite() {
        if (hook == null) cast();
        update(true);
        update(false);
    }
    public void attack() { lastAttack = time; swings++; update(false); }
    public void setSprint(boolean enabled) { sprint = enabled; update(false); }
    public void setPaused(boolean value) { paused = value; previous = System.nanoTime(); }

    public void setMorph(String name, float weight) {
        int index = catalog.morphs().indexOf(name);
        if (actor == null || index < 0 || !Float.isFinite(weight)) return;
        float value = Math.max(0, Math.min(1, weight));
        weights.put(name, value);
        NativeRuntimeBridgeHolder.get().setMorphWeight(actor.modelInstance().getModelHandle(), index, value);
        update(false);
    }

    private void update(boolean biting) {
        if (binding == null) return;
        binding.instance().updateState(new VfxStateSnapshot(!sprint, sprint, false, false, hook, biting,
                swings, 0, weights, weights), time, false);
    }

    public void reset() {
        if (current != null) install(current, false);
        else rewind();
    }

    private void rewind() {
        time = 0;
        lastAttack = -10;
        swings = 0;
        hook = null;
        sprint = false;
        weights.clear();
        previous = System.nanoTime();
        if (actor != null) NativeRuntimeBridgeHolder.get().resetAllMorphs(actor.modelInstance().getModelHandle());
        update(false);
    }

    public void reload() {
        if (closed || actor == null || reloading != null || actor.resolvedActorRoot() == null) return;
        var root = actor.resolvedActorRoot();
        String file = actor.resolvedModelInfo().getModelFileName();
        reloading = CompletableFuture.supplyAsync(() -> VfxManifestLoader.loadForModel(root, file));
    }

    private void install(VfxManifest.LoadResult result, boolean manual) {
        var messages = new ArrayList<String>();
        if (!(result instanceof VfxManifest.LoadResult.Valid valid)) {
            if (result instanceof VfxManifest.LoadResult.Rejected rejected) append(messages, rejected.diagnostics());
            else if (manual) messages.add("vfx.json —");
            errors = messages;
            return;
        }
        var plan = VfxPlanBinder.bindPrepared(valid, catalog, actor.resolvedActorRoot());
        if (manual && binding != null && (plan.effects().values().stream()
                .anyMatch(e -> e.status() == VfxPlanBinder.BindingStatus.DISABLED)
                || plan.diagnostics().stream().anyMatch(d -> d.severity() == VfxDiagnostic.Severity.ERROR))) {
            append(messages, plan.diagnostics());
            errors = messages;
            return;
        }
        var owner = new OwnerKey(-1, id, ++generation);
        var controller = VfxPropController.active();
        if (controller == null) return;
        var model = actor;
        var state = new VfxInstance(owner, plan, command -> controller.onOwnerCommands(
                owner, model.resolvedActorRoot(), key.modelName(), List.of(command)));
        var next = new PlayerVfxBinding(owner, state, plan, model.resolvedActorRoot(), key.modelName(),
                valid.manifest().modelFile(), model.modelInstance().getModelHandle(), model);
        releaseBinding();
        binding = next;
        current = valid;
        manifest = valid.manifest().manifestFile();
        errors = List.of();
        rewind();
    }

    private void releaseBinding() {
        if (binding == null) return;
        binding.instance().dispose(time, "preview");
        var controller = VfxPropController.active();
        if (controller != null) {
            controller.onOwnerDisposed(binding.ownerKey());
            controller.poseReader().evict(binding.modelHandle(), binding.managedModel());
        }
        binding = null;
    }

    private boolean prepare() {
        if (closed) return false;
        ManagedModel candidate = ClientRenderRuntime.get().modelRepository().acquire(key);
        if (candidate != actor) {
            if (reloading != null) reloading.cancel(false);
            reloading = null;
            releaseBinding();
            current = null;
            errors = List.of();
            actor = candidate;
            catalog = VfxModelCatalog.empty();
            if (actor != null) {
                var api = NativeRuntimeBridgeHolder.get();
                long handle = actor.modelInstance().getModelHandle();
                api.setAutoBlinkEnabled(handle, false);
                api.setEyeTrackingEnabled(handle, false);
                catalog = PlayerVfxClientRuntime.buildModelCatalog(handle, api);
                install(actor.vfxManifestResult(), false);
            }
        }
        if (actor == null) return false;
        if (reloading != null && reloading.isDone()) {
            try {
                install(reloading.join(), true);
            } catch (CompletionException failure) {
                errors = List.of(failure.toString());
            } finally {
                reloading = null;
            }
        }
        long now = System.nanoTime();
        if (!paused && previous != 0) time += Math.max(0, now - previous) * 1e-9;
        previous = now;
        update(false);
        return true;
    }

    public void render(GuiGraphics graphics, int x, int y, int width, int height, float yaw, float pitch, float zoom) {
        if (width < 2 || height < 2 || !prepare() || !(actor.modelInstance() instanceof BaseModelInstance base)) return;
        graphics.flush();
        graphics.enableScissor(x, y, x + width, y + height);
        PaperDollRenderScope.enter();
        var light = Minecraft.getInstance().gameRenderer.lightTexture();
        try (var guard = VfxGlStateGuard.push()) {
            try {
                Lighting.setupForEntityInInventory();
                RenderSystem.enableDepthTest();
                RenderSystem.depthMask(true);
                RenderSystem.depthFunc(GL46C.GL_LEQUAL);
                GL46C.glClearBufferfv(GL46C.GL_DEPTH, 0, new float[]{1});
                RenderSystem.enableBlend();
                RenderSystem.defaultBlendFunc();
                RenderSystem.setShaderColor(1, 1, 1, 1);
                RenderSystem.setShader(GameRenderer::getRendertypeEntityTranslucentShader);
                light.turnOnLightLayer();
                PoseStack stack = new PoseStack();
                stack.translate(x + width * .5, y + height - 8, 150);
                float scale = Math.max(1, (height - 18) * .5f) * zoom * .09f / Math.max(.001f, base.getModelScale());
                stack.scale(scale, scale, -scale);
                stack.mulPose(new Quaternionf().rotateZ((float) Math.PI).rotateY((float) Math.toRadians(180 + yaw))
                        .rotateX((float) Math.toRadians(pitch)));
                Matrix4f preview = new Matrix4f(stack.last().pose());
                // Drive a short swing in model space so a stationary test PMX can exercise a two-point trail.
                float angle = (float) (65 * Math.sin(Math.PI * Math.min(1, (time - lastAttack) / .3)));
                var material = VfxRenderCoordinator.evaluateOwnerMaterialSnapshot(binding, time, false);
                try (var scope = material.isEmpty() ? null : VfxMaterialScope.open(material)) {
                    base.render(null, angle, 0, new Vector3f(), 0, stack, FULL_BRIGHT, RenderScene.VFX_PREVIEW);
                }
                if (binding != null) {
                    PoseStack root = new PoseStack();
                    base.applyModelRootTransform(root, angle, 0, new Vector3f());
                    try (var scope = VfxOwnerScope.open(1)) {
                        scope.markSubmitted(root.last().pose(), new LightingHelper.LightData(15, 15, 0, 1));
                        VfxRenderCoordinator.renderOwnerProps(VfxPropController.active(), binding, scope, FULL_BRIGHT, time, preview);
                    }
                }
            } finally {
                light.turnOffLightLayer();
                Lighting.setupFor3DItems();
                RenderSystem.setShaderColor(1, 1, 1, 1);
            }
        } finally {
            PaperDollRenderScope.exit();
            graphics.disableScissor();
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (reloading != null) reloading.cancel(false);
        try {
            releaseBinding();
        } finally {
            ClientRenderRuntime.get().modelRepository().reloadSubject(key);
            actor = null;
            current = null;
        }
    }
}
