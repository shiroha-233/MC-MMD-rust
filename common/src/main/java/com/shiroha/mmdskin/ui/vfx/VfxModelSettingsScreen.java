package com.shiroha.mmdskin.ui.vfx;

import com.google.gson.Gson;
import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.bridge.runtime.NativeModelQueryPort;
import com.shiroha.mmdskin.bridge.runtime.NativeRuntimeBridgeHolder;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.config.VfxSettings;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.ui.chrome.TranslucentTrayChrome;
import com.shiroha.mmdskin.ui.vfx.VfxModelSettingsLayout.UiRect;
import com.shiroha.mmdskin.vfx.VfxFeatureGate;
import com.shiroha.mmdskin.vfx.VfxModelCatalog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Model-level VFX switch, user budget controls and manifest/asset/binding diagnostics. */
public final class VfxModelSettingsScreen extends Screen {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final Gson GSON = new Gson();
    private final Screen parentScreen;
    private final String modelName;
    private final String pmxVariant;
    private VfxModelSettingsLayout layout = VfxModelSettingsLayout.create(320, 240, 0, 1);
    private VfxModelDiagnostics diagnostics;
    private List<String> diagnosticLines = new ArrayList<>();
    private double scrollOffset;
    private double mouseX, mouseY;
    private boolean draggingScrollbar;
    private double scrollbarGrabOffset;
    private SliderDrag activeSlider = SliderDrag.NONE;

    private enum SliderDrag { NONE, PARTICLES, TRAILS }

    public VfxModelSettingsScreen(String modelName, Screen parentScreen) {
        this(modelName, ModelConfigManager.peekConfig(modelName).mainPmxFile, parentScreen);
    }

    public VfxModelSettingsScreen(String modelName, String pmxVariant, Screen parentScreen) {
        super(Component.translatable("gui.mmdskin.vfx.model_title"));
        this.modelName = modelName == null ? "" : modelName;
        this.pmxVariant = pmxVariant == null ? "" : pmxVariant;
        this.parentScreen = parentScreen;
    }

    @Override
    protected void init() {
        super.init();
        activeSlider = SliderDrag.NONE;
        draggingScrollbar = false;
        reloadDiagnostics();
    }

    public VfxModelDiagnostics diagnostics() { return diagnostics; }

    public void reloadDiagnostics() {
        Path packageRoot = null;
        String selectedPmx = pmxVariant;
        try {
            ModelCatalogEntry entry = ModelCatalogEntry.resolveModelFile(modelName, pmxVariant);
            if (entry != null) {
                packageRoot = Path.of(entry.getFolderPath());
                if (selectedPmx.isEmpty()) selectedPmx = entry.getModelFileName();
            } else {
                packageRoot = PathConstants.getModelDir(modelName).toPath();
            }
        } catch (RuntimeException failure) {
            LOGGER.warn("[VFX] Failed to resolve model folder for {}: {}", modelName, failure.getMessage());
        }
        VfxModelCatalog catalog = VfxModelCatalog.empty();
        boolean catalogAvailable = false;
        try {
            ManagedModel loaded = findLoadedModel();
            if (loaded != null && loaded.modelInstance() != null) {
                long handle = loaded.modelInstance().getModelHandle();
                if (handle != 0L) {
                    catalog = readCatalog(handle, NativeRuntimeBridgeHolder.get());
                    catalogAvailable = !catalog.bones().isEmpty();
                    if (loaded.resolvedActorRoot() != null) packageRoot = loaded.resolvedActorRoot();
                    if (loaded.resolvedModelInfo() != null && loaded.resolvedModelInfo().getModelFileName() != null) {
                        selectedPmx = loaded.resolvedModelInfo().getModelFileName();
                    }
                }
            }
        } catch (RuntimeException failure) {
            LOGGER.debug("[VFX] Live catalog unavailable for {}: {}", modelName, failure.getMessage());
        }
        VfxSettings settings = VfxSettings.global();
        VfxModelDiagnostics.UserPolicy policy = VfxModelDiagnostics.UserPolicy.of(
                settings.isLocalEnabled(), settings.isRemoteEnabled(),
                settings.particleLimitPerOwner(), settings.trailLimitPerOwner());
        diagnostics = VfxDiagnosticsInspector.inspect(
                packageRoot, modelName, selectedPmx, catalog, catalogAvailable, policy,
                settings.isEnabledFor(modelName, true), settings.isEnabledFor(modelName, false),
                VfxFeatureGate.PHASE_2);
        diagnosticLines = buildDiagnosticLines(diagnostics);
        scrollOffset = Math.min(scrollOffset, layout.maxScroll);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        layout = VfxModelSettingsLayout.create(width, height, scrollOffset, diagnosticLines.size());
        scrollOffset = layout.scrollOffset;
        TranslucentTrayChrome.drawOverlay(graphics, width, height);
        TranslucentTrayChrome.drawPanel(graphics, layout.panel.x, layout.panel.y, layout.panel.w, layout.panel.h);
        graphics.drawString(font, this.title.getString(), layout.header.x, layout.header.y,
                TranslucentTrayChrome.TITLE_TEXT, false);
        graphics.drawString(font, font.plainSubstrByWidth(modelName, layout.header.w - 4), layout.header.x,
                layout.header.y + 10, TranslucentTrayChrome.SUBTITLE_TEXT, false);
        graphics.enableScissor(layout.viewport.x, layout.viewport.y, layout.viewport.right(), layout.viewport.bottom());
        try {
            drawControls(graphics);
            drawDiagnostics(graphics);
        } finally {
            graphics.disableScissor();
        }
        if (layout.maxScroll > 0) {
            graphics.fill(layout.scrollTrack.x, layout.scrollTrack.y, layout.scrollTrack.right(), layout.scrollTrack.bottom(),
                    TranslucentTrayChrome.SCROLL_TRACK);
            graphics.fill(layout.scrollThumb.x, layout.scrollThumb.y, layout.scrollThumb.right(), layout.scrollThumb.bottom(),
                    TranslucentTrayChrome.SCROLL_THUMB);
        }
        drawButton(graphics, layout.backButton, Component.translatable("gui.back").getString(), false);
        drawButton(graphics, layout.doneButton, Component.translatable("gui.done").getString(), false);
    }

    private void drawControls(GuiGraphics graphics) {
        VfxSettings settings = VfxSettings.global();
        Boolean override = settings.modelOverride(modelName);
        String modeLabel = override == null
                ? text("inherit", onOff(settings.isEnabled()).getString()).getString()
                : text("explicit", onOff(override)).getString();
        drawButton(graphics, layout.modelOverrideButton,
                text("model_switch", modeLabel).getString(), override != null);
        drawButton(graphics, layout.globalToggle,
                text("global", onOff(settings.isEnabled()).getString()).getString(), settings.isEnabled());
        drawButton(graphics, layout.localToggle,
                text("local", onOff(settings.isLocalEnabled()).getString()).getString(), settings.isLocalEnabled());
        drawButton(graphics, layout.remoteToggle,
                text("remote", onOff(settings.isRemoteEnabled()).getString()).getString(), settings.isRemoteEnabled());
        drawStepSlider(graphics, layout.particleMinus, layout.particleSlider, layout.particlePlus,
                text("particle_limit", settings.particleLimitPerOwner()).getString(),
                settings.particleLimitPerOwner() / 256.0f);
        drawStepSlider(graphics, layout.trailMinus, layout.trailSlider, layout.trailPlus,
                text("trail_limit", settings.trailLimitPerOwner()).getString(),
                settings.trailLimitPerOwner() / 4.0f);
        drawButton(graphics, layout.openPreviewButton, text("open_preview").getString(), true);
        drawButton(graphics, layout.refreshButton, text("refresh").getString(), false);
    }

    private void drawDiagnostics(GuiGraphics graphics) {
        if (diagnostics == null) return;
        int topOffset = layout.viewport.y - (int) Math.round(scrollOffset) + VfxModelSettingsLayout.controlsHeight();
        String header = text("summary_header", onOff(diagnostics.modelEnabledForLocal()).getString(),
                onOff(diagnostics.modelEnabledForRemote()).getString()).getString();
        graphics.drawString(font, font.plainSubstrByWidth(header, layout.viewport.w - 8),
                layout.viewport.x + 2, topOffset, TranslucentTrayChrome.ACCENT_STRIP_ACTIVE, false);
        int y = topOffset + 11;
        for (String line : diagnosticLines) {
            if (y + 10 >= layout.viewport.y && y < layout.viewport.bottom()) {
                graphics.drawString(font, font.plainSubstrByWidth(line, layout.viewport.w - 8),
                        layout.viewport.x + 2, y, TranslucentTrayChrome.BODY_TEXT, false);
            }
            y += VfxModelSettingsLayout.CARD_LINE;
        }
    }

    private static List<String> buildDiagnosticLines(VfxModelDiagnostics d) {
        List<String> lines = new ArrayList<>();
        if (d == null) return lines;
        lines.add("Status: " + d.status() + "  manifest=" + (d.manifestFile().isEmpty() ? "-" : d.manifestFile())
                + (d.specificManifest() ? " (specific)" : ""));
        lines.add("PMX: " + (d.selectedPmxFile().isEmpty() ? "-" : d.selectedPmxFile())
                + "  Root: " + (d.packageRoot().isEmpty() ? "-" : d.packageRoot()));
        lines.add(String.format(Locale.ROOT, "Catalog: %s  bones=%d  materials=%d  morphs=%d  budgets=P:%d T:%d",
                d.catalogAvailable() ? "live" : "unavailable", d.boneCount(), d.materialCount(), d.morphCount(),
                d.particleLimit(), d.trailLimit()));
        lines.add("== Sockets (" + d.sockets().size() + ") ==");
        for (VfxModelDiagnostics.SocketEntry socket : d.sockets()) {
            lines.add(String.format(Locale.ROOT, "  [%s] %s bone=%s idx=%d %s",
                    socket.id(), socket.model(), socket.bone(), socket.boneIndex(), socket.status()));
        }
        lines.add("== Effects (" + d.effects().size() + ") ==");
        for (VfxModelDiagnostics.EffectEntry effect : d.effects()) {
            String target = effect.materialIndex() != null
                    ? String.format(" mat=%s#%d", effect.materialName() != null ? effect.materialName() : "", effect.materialIndex())
                    : effect.morphIndex() >= 0 ? " morphIdx=" + effect.morphIndex() : "";
            lines.add(String.format("  %s [%s] %s/%s %s%s",
                    effect.id(), effect.typeName(), effect.bindingStatus(), effect.effectiveStatus(), effect.whenSummary(), target));
            if (!effect.detail().isEmpty()) lines.add("      -> " + effect.detail());
        }
        lines.add("== Assets (" + d.assets().size() + ") ==");
        for (VfxModelDiagnostics.AssetEntry asset : d.assets()) {
            lines.add(String.format(Locale.ROOT, "  %s %s: %s [%s] (%d B)",
                    asset.ownerId(), asset.role(), asset.relativePath(), asset.status(), asset.sizeBytes()));
            if (!asset.message().isEmpty()) lines.add("      -> " + asset.message());
        }
        lines.add("== Diagnostics (" + d.diagnostics().size() + ", suppressed=" + d.suppressedDiagnosticCount() + ") ==");
        for (VfxModelDiagnostics.DiagnosticEntry entry : d.diagnostics()) {
            var diag = entry.diagnostic();
            lines.add("  " + diag.severity() + " " + diag.code() + " " + diag.effectId() + " " + diag.fieldPath()
                    + (entry.count() > 1 ? " x" + entry.count() : ""));
            lines.add("      " + diag.reason() + " | " + diag.degradationAction());
        }
        return List.copyOf(lines);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            if (layout.backButton.contains(mouseX, mouseY)) { onClose(); return true; }
            if (layout.doneButton.contains(mouseX, mouseY)) { saveAndClose(); return true; }
            if (layout.contentHit(layout.modelOverrideButton, mouseX, mouseY)) {
                cycleModelOverride(); reloadDiagnostics(); return true;
            }
            if (layout.contentHit(layout.globalToggle, mouseX, mouseY)) {
                VfxSettings.updateGlobal(s -> s.setEnabled(!s.isEnabled())); reloadDiagnostics(); return true;
            }
            if (layout.contentHit(layout.localToggle, mouseX, mouseY)) {
                VfxSettings.updateGlobal(s -> s.setLocalEnabled(!s.isLocalEnabled())); reloadDiagnostics(); return true;
            }
            if (layout.contentHit(layout.remoteToggle, mouseX, mouseY)) {
                VfxSettings.updateGlobal(s -> s.setRemoteEnabled(!s.isRemoteEnabled())); reloadDiagnostics(); return true;
            }
            if (layout.contentHit(layout.particleMinus, mouseX, mouseY)) {
                VfxSettings.updateGlobal(s -> s.setParticleLimit(s.particleLimitPerOwner() - 16)); reloadDiagnostics(); return true;
            }
            if (layout.contentHit(layout.particlePlus, mouseX, mouseY)) {
                VfxSettings.updateGlobal(s -> s.setParticleLimit(s.particleLimitPerOwner() + 16)); reloadDiagnostics(); return true;
            }
            if (layout.contentHit(layout.trailMinus, mouseX, mouseY)) {
                VfxSettings.updateGlobal(s -> s.setTrailLimit(s.trailLimitPerOwner() - 1)); reloadDiagnostics(); return true;
            }
            if (layout.contentHit(layout.trailPlus, mouseX, mouseY)) {
                VfxSettings.updateGlobal(s -> s.setTrailLimit(s.trailLimitPerOwner() + 1)); reloadDiagnostics(); return true;
            }
            if (layout.contentHit(layout.particleSlider, mouseX, mouseY)) {
                activeSlider = SliderDrag.PARTICLES; updateSlider(activeSlider, mouseX); return true;
            }
            if (layout.contentHit(layout.trailSlider, mouseX, mouseY)) {
                activeSlider = SliderDrag.TRAILS; updateSlider(activeSlider, mouseX); return true;
            }
            if (layout.contentHit(layout.openPreviewButton, mouseX, mouseY)) {
                VfxSettings.global().save();
                Minecraft.getInstance().setScreen(new VfxPreviewScreen(modelName, pmxVariant, this));
                return true;
            }
            if (layout.contentHit(layout.refreshButton, mouseX, mouseY)) { reloadDiagnostics(); return true; }
            if (layout.scrollTrack.contains(mouseX, mouseY)) {
                draggingScrollbar = true;
                scrollbarGrabOffset = layout.scrollThumb.contains(mouseX, mouseY)
                        ? mouseY - layout.scrollThumb.y : layout.scrollThumb.h / 2.0;
                scrollOffset = layout.scrollToThumb(mouseY - scrollbarGrabOffset);
                activeSlider = SliderDrag.NONE;
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0) {
            if (activeSlider != SliderDrag.NONE) VfxSettings.global().save();
            activeSlider = SliderDrag.NONE;
            draggingScrollbar = false;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (button == 0 && draggingScrollbar) { scrollOffset = layout.scrollToThumb(mouseY - scrollbarGrabOffset); return true; }
        if (button == 0 && activeSlider != SliderDrag.NONE) { updateSlider(activeSlider, mouseX); return true; }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (layout.panel.contains(mouseX, mouseY)) {
            activeSlider = SliderDrag.NONE;
            draggingScrollbar = false;
            scrollOffset = layout.scrollBy(delta);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) { onClose(); return true; }
        if (keyCode == GLFW.GLFW_KEY_PAGE_UP) scrollOffset = Math.max(0, scrollOffset - layout.viewport.h);
        else if (keyCode == GLFW.GLFW_KEY_PAGE_DOWN) scrollOffset = Math.min(layout.maxScroll, scrollOffset + layout.viewport.h);
        else if (keyCode == GLFW.GLFW_KEY_HOME) scrollOffset = 0;
        else if (keyCode == GLFW.GLFW_KEY_END) scrollOffset = layout.maxScroll;
        else return super.keyPressed(keyCode, scanCode, modifiers);
        return true;
    }

    @Override public void onClose() { saveAndClose(); }
    @Override public boolean isPauseScreen() { return false; }

    private void saveAndClose() {
        VfxSettings.global().save();
        String error = VfxSettings.global().lastSaveError();
        if (!error.isEmpty()) LOGGER.warn("[VFX] Settings save error: {}", error);
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen == this) {
            if (parentScreen != null) minecraft.setScreen(parentScreen); else super.onClose();
        }
    }

    private void cycleModelOverride() {
        Boolean current = VfxSettings.global().modelOverride(modelName);
        if (current == null) VfxSettings.global().setModelEnabled(modelName, true).save();
        else if (current) VfxSettings.global().setModelEnabled(modelName, false).save();
        else VfxSettings.global().clearModelOverride(modelName).save();
    }

    private void updateSlider(SliderDrag slider, double x) {
        float t = (float) ((x - layout.particleSlider.x) / Math.max(1.0, layout.particleSlider.w));
        t = Math.max(0.0f, Math.min(1.0f, t));
        if (slider == SliderDrag.PARTICLES) VfxSettings.global().setParticleLimit(Math.round(t * 256.0f));
        else if (slider == SliderDrag.TRAILS) VfxSettings.global().setTrailLimit(Math.round(t * 4.0f));
        reloadDiagnostics();
    }

    private ManagedModel findLoadedModel() {
        try {
            for (ManagedModel model : ClientRenderRuntime.get().modelDiagnostics().loadedModels()) {
                if (!model.requestKey().isVfxProp() && modelName.equals(model.modelName())
                        && model.modelInstance() != null && model.modelInstance().getModelHandle() != 0L) {
                    return model;
                }
            }
        } catch (RuntimeException ignored) { }
        return null;
    }

    static VfxModelCatalog readCatalog(long modelHandle, NativeModelQueryPort query) {
        if (modelHandle == 0L || query == null) return VfxModelCatalog.empty();
        List<String> bones = parseNames(query.getBoneNames(modelHandle));
        List<String> materials = new ArrayList<>();
        for (int i = 0, n = Math.max(0, query.getMaterialCount(modelHandle)); i < n; i++) {
            String name = query.getMaterialName(modelHandle, i);
            materials.add(name != null ? name : "");
        }
        List<String> morphs = new ArrayList<>();
        for (int i = 0, n = Math.max(0, query.getMorphCount(modelHandle)); i < n; i++) {
            String name = query.getMorphName(modelHandle, i);
            morphs.add(name != null ? name : "");
        }
        return new VfxModelCatalog(bones, materials, morphs);
    }

    private static List<String> parseNames(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            String[] values = GSON.fromJson(json, String[].class);
            if (values == null) return List.of();
            List<String> result = new ArrayList<>(values.length);
            for (String value : values) result.add(value != null ? value : "");
            return result;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private void drawButton(GuiGraphics graphics, UiRect rect, String label, boolean active) {
        boolean hovered = rect.contains(mouseX, mouseY);
        if (active) graphics.fill(rect.x, rect.y, rect.right(), rect.bottom(), TranslucentTrayChrome.CARD_SELECTED);
        TranslucentTrayChrome.drawButton(graphics, font, rect.x, rect.y, rect.w, rect.h,
                font.plainSubstrByWidth(label, Math.max(4, rect.w - 4)), hovered || active, true);
    }

    private void drawStepSlider(GuiGraphics graphics, UiRect minus, UiRect slider, UiRect plus,
                                String label, float normalized) {
        drawButton(graphics, minus, "-", false);
        drawButton(graphics, plus, "+", false);
        graphics.fill(slider.x, slider.y, slider.right(), slider.bottom(), TranslucentTrayChrome.BUTTON_BACKGROUND);
        graphics.fill(slider.x, slider.bottom() - 3,
                slider.x + Math.round(slider.w * normalized), slider.bottom(), TranslucentTrayChrome.ACCENT);
        graphics.drawCenteredString(font, font.plainSubstrByWidth(label, slider.w - 6), slider.centerX(), slider.y + 3,
                TranslucentTrayChrome.TITLE_TEXT);
    }

    private Component onOff(boolean value) {
        return Component.translatable(value ? "gui.mmdskin.vfx.on" : "gui.mmdskin.vfx.off");
    }

    private static Component text(String key, Object... args) {
        return Component.translatable("gui.mmdskin.vfx.settings." + key, args);
    }
}
