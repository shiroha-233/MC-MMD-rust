package com.shiroha.mmdskin.ui.vfx;

import com.shiroha.mmdskin.render.vfx.VfxPreviewBridge;
import com.shiroha.mmdskin.ui.chrome.TranslucentTrayChrome;
import com.shiroha.mmdskin.ui.vfx.VfxModelSettingsLayout.UiRect;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Locale;

/** Native interactive preview screen backed by an isolated {@link VfxPreviewBridge}. */
public final class VfxPreviewScreen extends Screen {
    private final Screen parentScreen;
    private final String modelName;
    private final String pmxVariant;
    private final VfxPreviewSession session;
    private VfxPreviewLayout layout;
    private double scrollOffset;
    private boolean indexMode;
    private int activeMorph = -1;
    private boolean rotating;
    private double lastMouseX = -1, lastMouseY = -1;
    private String transientStatus = "";

    public VfxPreviewScreen(String modelName, String pmxVariant, Screen parentScreen) {
        this(modelName, pmxVariant, parentScreen, null);
    }

    public VfxPreviewScreen(String modelName, String pmxVariant, Screen parentScreen,
                            VfxPreviewBridgePort injectedBridge) {
        super(Component.translatable("gui.mmdskin.vfx.preview.title"));
        this.modelName = modelName == null ? "" : modelName;
        this.pmxVariant = pmxVariant == null ? "" : pmxVariant;
        this.parentScreen = parentScreen;
        this.session = new VfxPreviewSession(this.modelName, this.pmxVariant,
                () -> injectedBridge != null ? injectedBridge : new BridgeAdapter(this.modelName, this.pmxVariant));
        this.layout = VfxPreviewLayout.create(320, 240, 0, session.morphNames().size(), false);
    }

    /** Delegates the UI port to the runtime-owned VfxPreviewBridge without coupling runtime internals. */
    private static final class BridgeAdapter implements VfxPreviewBridgePort {
        private final VfxPreviewBridge delegate;

        BridgeAdapter(String modelName, String pmxVariant) {
            this.delegate = new VfxPreviewBridge(modelName, pmxVariant);
        }

        @Override public String status() { return delegate.status(); }
        @Override public List<String> diagnostics() { return delegate.diagnostics(); }
        @Override public List<String> morphNames() { return delegate.morphNames(); }
        @Override public void render(GuiGraphics graphics, int x, int y, int width, int height,
                                     float yaw, float pitch, float zoom) {
            delegate.render(graphics, x, y, width, height, yaw, pitch, zoom);
        }
        @Override public void cast() { delegate.cast(); }
        @Override public void bite() { delegate.bite(); }
        @Override public void reel() { delegate.reel(); }
        @Override public void attack() { delegate.attack(); }
        @Override public void setSprint(boolean enabled) { delegate.setSprint(enabled); }
        @Override public void setMorph(String name, float weight) { delegate.setMorph(name, weight); }
        @Override public void setPaused(boolean paused) { delegate.setPaused(paused); }
        @Override public void reset() { delegate.reset(); }
        @Override public void reload() { delegate.reload(); }
        @Override public void close() { delegate.close(); }
    }

    public VfxPreviewSession session() { return session; }

    @Override
    protected void init() {
        super.init();
        layout = VfxPreviewLayout.create(width, height, scrollOffset,
                indexMode ? diagnosticLines().size() : session.morphNames().size(), indexMode);
        scrollOffset = layout.scrollOffset;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        TranslucentTrayChrome.drawOverlay(graphics, width, height);
        session.ensureBridge();
        lastMouseX = mouseX;
        lastMouseY = mouseY;
        List<String> morphNames = session.morphNames();
        int lineCount = indexMode ? diagnosticLines().size() : morphNames.size();
        layout = VfxPreviewLayout.create(width, height, scrollOffset, lineCount, indexMode);
        scrollOffset = layout.scrollOffset;
        TranslucentTrayChrome.drawPanel(graphics, layout.previewBox.x, layout.previewBox.y,
                layout.previewBox.w, layout.previewBox.h);
        graphics.drawString(font, this.title.getString() + "  " + modelName,
                layout.previewBox.x + 4, layout.previewBox.y - 11, TranslucentTrayChrome.TITLE_TEXT, false);
        session.render(graphics, layout.previewBox.x + 2, layout.previewBox.y + 2,
                layout.previewBox.w - 4, layout.previewBox.h - 4);
        String status = transientStatus.isEmpty() ? session.status() : transientStatus;
        graphics.drawString(font, font.plainSubstrByWidth(status, layout.previewBox.w - 8),
                layout.previewBox.x + 4, layout.previewBox.bottom() + 4, TranslucentTrayChrome.BODY_TEXT, false);
        TranslucentTrayChrome.drawPanel(graphics, layout.panel.x, layout.panel.y, layout.panel.w, layout.panel.h);
        drawButton(graphics, layout.controlsTab, text("controls_tab").getString(), !indexMode, true);
        drawButton(graphics, layout.indexTab, text("index_tab", lineCount).getString(), indexMode, true);
        graphics.enableScissor(layout.controlsViewport.x, layout.controlsViewport.y,
                layout.controlsViewport.right(), layout.controlsViewport.bottom());
        try {
            if (indexMode) drawIndexLines(graphics); else drawControls(graphics, morphNames);
        } finally {
            graphics.disableScissor();
        }
        drawButton(graphics, layout.closeButton, Component.translatable("gui.back").getString(), false, true);
    }

    private void drawControls(GuiGraphics graphics, List<String> morphNames) {
        drawButton(graphics, layout.castButton, text("cast").getString(), false, true);
        drawButton(graphics, layout.biteButton, text("bite").getString(), false, true);
        drawButton(graphics, layout.reelButton, text("reel").getString(), false, true);
        drawButton(graphics, layout.attackButton, text("attack").getString(), false, true);
        drawButton(graphics, layout.pauseButton,
                text(session.isPaused() ? "resume" : "pause").getString(), session.isPaused(), true);
        drawButton(graphics, layout.resetButton, text("reset").getString(), false, true);
        drawButton(graphics, layout.reloadButton, text("reload").getString(), false, true);
        drawButton(graphics, layout.sprintButton,
                text("sprint", onOff(session.isSprint()).getString()).getString(), session.isSprint(), true);
        for (int i = 0; i < layout.morphSliders.length && i < morphNames.size(); i++) {
            UiRect rect = layout.morphSliders[i];
            String name = morphNames.get(i);
            float weight = session.morphWeight(name);
            drawSlider(graphics, rect, font.plainSubstrByWidth(name, Math.max(20, rect.w - 44)),
                    String.format(Locale.ROOT, "%.2f", weight), weight);
        }
        if (morphNames.isEmpty()) {
            graphics.drawString(font, text("no_morphs").getString(),
                    layout.controlsViewport.x + 4, layout.controlsViewport.y + 100, TranslucentTrayChrome.MUTED_TEXT, false);
        }
    }

    private void drawIndexLines(GuiGraphics graphics) {
        List<String> lines = diagnosticLines();
        int y = layout.controlsViewport.y - (int) Math.round(scrollOffset);
        for (String line : lines) {
            if (y + 10 >= layout.controlsViewport.y && y <= layout.controlsViewport.bottom()) {
                graphics.drawString(font, font.plainSubstrByWidth(line, layout.controlsViewport.w - 6),
                        layout.controlsViewport.x + 3, y, TranslucentTrayChrome.BODY_TEXT, false);
            }
            y += 11;
        }
    }

    private List<String> diagnosticLines() {
        List<String> lines = session.diagnostics();
        return lines.isEmpty() ? List.of(text("no_diagnostics").getString()) : lines;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            if (layout.closeButton.contains(mouseX, mouseY)) { onClose(); return true; }
            if (layout.controlsTab.contains(mouseX, mouseY) || layout.indexTab.contains(mouseX, mouseY)) {
                indexMode = layout.indexTab.contains(mouseX, mouseY);
                scrollOffset = 0;
                activeMorph = -1;
                return true;
            }
            if (!indexMode) {
                if (layout.controlsHit(layout.castButton, mouseX, mouseY)) { session.cast(); return true; }
                if (layout.controlsHit(layout.biteButton, mouseX, mouseY)) { session.bite(); return true; }
                if (layout.controlsHit(layout.reelButton, mouseX, mouseY)) { session.reel(); return true; }
                if (layout.controlsHit(layout.attackButton, mouseX, mouseY)) { session.attack(); return true; }
                if (layout.controlsHit(layout.pauseButton, mouseX, mouseY)) { session.togglePaused(); return true; }
                if (layout.controlsHit(layout.resetButton, mouseX, mouseY)) {
                    session.reset(); transientStatus = ""; return true;
                }
                if (layout.controlsHit(layout.reloadButton, mouseX, mouseY)) {
                    session.reload(); transientStatus = text("reloading").getString(); return true;
                }
                if (layout.controlsHit(layout.sprintButton, mouseX, mouseY)) { session.toggleSprint(); return true; }
                for (int i = 0; i < layout.morphSliders.length; i++) {
                    UiRect rect = layout.morphSliders[i];
                    if (layout.controlsHit(rect, mouseX, mouseY)) {
                        activeMorph = i;
                        updateMorphFromMouse(i, mouseX);
                        return true;
                    }
                }
            }
            if (layout.previewBox.contains(mouseX, mouseY)) {
                rotating = true;
                lastMouseX = mouseX;
                lastMouseY = mouseY;
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0) { activeMorph = -1; rotating = false; }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (button == 0 && rotating) {
            session.rotateBy(mouseX - lastMouseX, mouseY - lastMouseY);
            lastMouseX = mouseX;
            lastMouseY = mouseY;
            return true;
        }
        if (button == 0 && activeMorph >= 0 && activeMorph < layout.morphSliders.length) {
            if (layout.controlsViewport.contains(mouseX, mouseY)) updateMorphFromMouse(activeMorph, mouseX);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (layout.previewBox.contains(mouseX, mouseY)) { session.zoomBy(delta); return true; }
        if (layout.panel.contains(mouseX, mouseY)) {
            scrollOffset = layout.scrollBy(delta);
            activeMorph = -1;
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) { onClose(); return true; }
        if (!indexMode && keyCode >= GLFW.GLFW_KEY_F1 && keyCode <= GLFW.GLFW_KEY_F4) {
            switch (keyCode) {
                case GLFW.GLFW_KEY_F1 -> session.cast();
                case GLFW.GLFW_KEY_F2 -> session.bite();
                case GLFW.GLFW_KEY_F3 -> session.reel();
                case GLFW.GLFW_KEY_F4 -> session.attack();
            }
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        closePreview();
        if (parentScreen != null) Minecraft.getInstance().setScreen(parentScreen); else super.onClose();
    }

    @Override
    public void removed() { closePreview(); super.removed(); }

    private void closePreview() { if (session != null) session.close(); }

    @Override
    public boolean isPauseScreen() { return false; }

    private void updateMorphFromMouse(int index, double mouseX) {
        List<String> names = session.morphNames();
        if (index < 0 || index >= names.size()) return;
        UiRect rect = layout.morphSliders[index];
        float t = (float) ((mouseX - rect.x) / Math.max(1.0, rect.w));
        session.setMorphWeight(names.get(index), Math.max(0.0f, Math.min(1.0f, t)));
    }

    private void drawButton(GuiGraphics graphics, UiRect rect, String label, boolean active, boolean enabled) {
        boolean hovered = lastMouseX >= rect.x && lastMouseX < rect.right()
                && lastMouseY >= rect.y && lastMouseY < rect.bottom() && !rotating;
        if (active) graphics.fill(rect.x, rect.y, rect.right(), rect.bottom(), TranslucentTrayChrome.CARD_SELECTED);
        TranslucentTrayChrome.drawButton(graphics, font, rect.x, rect.y, rect.w, rect.h,
                font.plainSubstrByWidth(label, Math.max(4, rect.w - 4)), hovered || active, enabled);
    }

    private void drawSlider(GuiGraphics graphics, UiRect rect, String name, String value, float normalized) {
        graphics.fill(rect.x, rect.y, rect.right(), rect.bottom(), TranslucentTrayChrome.BUTTON_BACKGROUND);
        graphics.fill(rect.x, rect.bottom() - 3, rect.right(), rect.bottom(), 0x33FFFFFF);
        graphics.fill(rect.x, rect.bottom() - 3,
                rect.x + Math.round(rect.w * Math.max(0.0f, Math.min(1.0f, normalized))),
                rect.bottom(), TranslucentTrayChrome.ACCENT);
        graphics.drawString(font, name, rect.x + 3, rect.y + 1, TranslucentTrayChrome.BODY_TEXT, false);
        graphics.drawString(font, value, rect.right() - font.width(value) - 3, rect.y + 1,
                TranslucentTrayChrome.SUBTITLE_TEXT, false);
    }

    private Component onOff(boolean value) {
        return Component.translatable(value ? "gui.mmdskin.vfx.on" : "gui.mmdskin.vfx.off");
    }

    private static Component text(String key, Object... args) {
        return Component.translatable("gui.mmdskin.vfx.preview." + key, args);
    }
}
