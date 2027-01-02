/* 职责：以原生 GuiGraphics 渲染模型设置界面。 */
package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.config.ModelAnimConfig;
import com.shiroha.mmdskin.config.ModelConfigData;
import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.player.animation.AnimationStateManager.IdlePosePreview;
import com.shiroha.mmdskin.ui.chrome.TranslucentTrayChrome;
import com.shiroha.mmdskin.ui.selector.ModelSettingsLayout.UiRect;
import com.shiroha.mmdskin.ui.selector.application.ModelSettingsApplicationService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/** 文件职责：提供模型设置原生界面。 */
public class ModelSettingsScreen extends Screen implements IdlePosePreview {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final ModelSettingsApplicationService SERVICE = ModelSelectorServices.modelSettings();

    private final String modelName;
    private final Screen parentScreen;

    private ModelConfigData config;
    private List<ModelSettingsApplicationService.QuickSlotBinding> quickSlotBindings = List.of();
    private final List<String> pmxFiles;
    private boolean pendingClose;
    private boolean pendingOpenAnimConfig;
    private boolean allMotionSlotsMapped;
    private boolean pendingOpenVfxSettings;
    private boolean pendingOpenVfxPreview;
    private HoverTarget hoveredTarget = HoverTarget.NONE;
    private ModelSettingsLayout layout = ModelSettingsLayout.create(320, 240, 0);
    private ActiveSlider activeSlider = ActiveSlider.NONE;
    private HeldPmxTransformControl activeTransform;
    private double hoverMouseX, hoverMouseY;
    private double scrollOffset;
    private boolean draggingScrollbar;
    private double scrollbarGrabOffset;

    private enum ActiveSlider {
        NONE,
        EYE,
        SCALE,
        HELD_BLOCK,
        FACE_OUTLINE,
        EYE_LIT
    }

    private enum HoverTarget {
        NONE,
        EYE_TOGGLE,
        TAIL_IDLE_LIFT,
        TAIL_MOVEMENT_BOOST,
        EYE_SLIDER,
        SCALE_SLIDER,
        HELD_BLOCK_SLIDER,
        MAIN_PMX_PREV,
        MAIN_PMX_NEXT,
        HELD_PMX_PREV,
        HELD_PMX_NEXT,
        SLOT_0,
        SLOT_1,
        SLOT_2,
        SLOT_3,
        SAVE,
        RESET,
        ANIM,
        DONE
    }

    public ModelSettingsScreen(String modelName, Screen parentScreen) {
        super(Component.translatable("gui.mmdskin.model_settings.title"));
        this.modelName = modelName;
        this.parentScreen = parentScreen;
        this.config = SERVICE.loadEditableConfig(modelName);
        this.pmxFiles = List.copyOf(SERVICE.listPmxFiles(modelName));
        reloadQuickSlotBindings();
    }

    @Override
    protected void init() {
        super.init();
        activeSlider = ActiveSlider.NONE;
        activeTransform = null;
        draggingScrollbar = false;
        String modelDir = PathConstants.getModelDir(modelName).getAbsolutePath();
        allMotionSlotsMapped = ModelAnimConfig.getMapping(modelDir).keySet()
                .containsAll(List.of("idle", "walk", "sprint", "sprintStop", "sneak"));
        updateLayout();
    }

    @Override
    public String previewIdleAnimationKey(String name) {
        return previewMotionAnimationKey(name, "idle");
    }

    @Override
    public String previewMotionAnimationKey(String name, String base) {
        return modelName.equals(name) ? config.motionAnimationKey(base) : null;
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        Minecraft minecraft = Minecraft.getInstance();
        try {
            updateLayout();
            updateHoverState(mouseX, mouseY);
            renderFallback(guiGraphics);
            flushPendingActions(minecraft);
        } catch (Throwable throwable) {
            closeAfterFailure(throwable);
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (!layout.panel.contains(mouseX, mouseY)) {
            return super.mouseClicked(mouseX, mouseY, button);
        }

        if (layout.scrollTrack.contains(mouseX, mouseY)) {
            draggingScrollbar = true;
            scrollbarGrabOffset = layout.scrollThumb.contains(mouseX, mouseY)
                    ? mouseY - layout.scrollThumb.y : layout.scrollThumb.h / 2.0;
            setScrollOffset(layout.scrollToThumb(mouseY - scrollbarGrabOffset));
            return true;
        }

        if (layout.contentHit(layout.heldPmxPhysicsToggle, mouseX, mouseY)) {
            config.heldPmxPhysicsEnabled = !config.heldPmxPhysicsEnabled;
            return true;
        }
        if (layout.contentHit(layout.heldPmxBoneButton,mouseX,mouseY)) {
            minecraft.setScreen(new HeldPmxSelectionScreen(this,
                    Component.translatable("gui.mmdskin.model_settings.prop_bone_title"),
                    Component.translatable("gui.mmdskin.model_settings.prop_bone_hint"),
                    Component.translatable("gui.mmdskin.model_settings.prop_bone_default"),
                    SERVICE.listBoneNames(modelName),config.heldPmxBone,true,
                    value -> config.heldPmxBone=ModelConfigData.normalizeBoneName(value)));
            return true;
        }
        if (layout.contentHit(layout.heldPmxMotionButton,mouseX,mouseY)) {
            minecraft.setScreen(new HeldPmxSelectionScreen(this,
                    Component.translatable("gui.mmdskin.model_settings.prop_motion_title"),
                    Component.translatable("gui.mmdskin.model_settings.prop_motion_hint"),
                    Component.translatable("gui.mmdskin.model_settings.prop_motion_disabled"),
                    SERVICE.listPropMotions(modelName,config.heldPmxFile),config.heldPmxStageMotion,false,
                    value -> config.heldPmxStageMotion=value));
            return true;
        }
        if (layout.contentHit(layout.heldPmxTimelineButton,mouseX,mouseY)) {
            if (!config.heldPmxFile.isEmpty() && !config.heldPmxStageMotion.isEmpty()) {
                minecraft.setScreen(new PropTimelineScreen(this,modelName,config));
            }
            return true;
        }
        if (layout.contentHit(layout.eyeToggle, mouseX, mouseY)) {
            config.eyeTrackingEnabled = !config.eyeTrackingEnabled;
            return true;
        }
        if (layout.contentHit(layout.tailIdleToggle, mouseX, mouseY)) {
            config.tailIdleLiftEnabled = !config.tailIdleLiftEnabled;
            return true;
        }
        if (layout.contentHit(layout.tailMovementToggle, mouseX, mouseY)) {
            config.tailMovementBoostEnabled = !config.tailMovementBoostEnabled;
            return true;
        }
        if (allMotionSlotsMapped && layout.contentHit(layout.idleMappingButton, mouseX, mouseY)) {
            pendingOpenAnimConfig = true;
            return true;
        }
        for (int i = 0; i < layout.idleStyleButtons.length; i++) {
            if (layout.contentHit(layout.idleStyleButtons[i], mouseX, mouseY)) {
                config.idlePoseStyle = ModelConfigData.IDLE_POSE_STYLES.get(i);
                return true;
            }
        }
        if (layout.contentHit(layout.eyeSlider, mouseX, mouseY)) {
            activeSlider = ActiveSlider.EYE;
            updateSliderValue(activeSlider, mouseX);
            return true;
        }
        if (layout.contentHit(layout.scaleSlider, mouseX, mouseY)) {
            activeSlider = ActiveSlider.SCALE;
            updateSliderValue(activeSlider, mouseX);
            return true;
        }
        if (layout.contentHit(layout.heldBlockSlider, mouseX, mouseY)) {
            activeSlider = ActiveSlider.HELD_BLOCK;
            updateSliderValue(activeSlider, mouseX);
            return true;
        }
        if (layout.contentHit(layout.styleStockingBtn, mouseX, mouseY)) {
            config.stockingPreset = cycleOption(config.stockingPreset,
                    "auto", "sheer_black_20d", "medium_black_40d", "opaque_80d", "sheer_white", "off");
            return true;
        }
        if (layout.contentHit(layout.styleHairOutlineBtn, mouseX, mouseY)) {
            config.hairOutlineMode = cycleOption(config.hairOutlineMode,
                    "auto", "warm_skin", "cool_slate", "dark_indigo", "albedo_match", "off");
            return true;
        }
        if (layout.contentHit(layout.styleBangsBtn, mouseX, mouseY)) {
            config.bangsShadowMode = cycleOption(config.bangsShadowMode, "auto", "on", "off");
            return true;
        }
        if (layout.contentHit(layout.styleThroughHairBtn, mouseX, mouseY)) {
            config.throughHairMode = cycleOption(config.throughHairMode, "auto", "on", "off");
            return true;
        }
        if (layout.contentHit(layout.styleFaceOutlineSlider, mouseX, mouseY)) {
            activeSlider = ActiveSlider.FACE_OUTLINE;
            updateSliderValue(activeSlider, mouseX);
            return true;
        }
        if (layout.contentHit(layout.styleEyeLitSlider, mouseX, mouseY)) {
            activeSlider = ActiveSlider.EYE_LIT;
            updateSliderValue(activeSlider, mouseX);
            return true;
        }

        if (layout.contentHit(layout.mainPmxPrev, mouseX, mouseY)) {
            cyclePmx(false, -1);
            return true;
        }
        if (layout.contentHit(layout.mainPmxNext, mouseX, mouseY)
                || layout.contentHit(layout.mainPmxValue, mouseX, mouseY)) {
            cyclePmx(false, 1);
            return true;
        }
        if (layout.contentHit(layout.heldPmxPrev, mouseX, mouseY)) {
            cyclePmx(true, -1);
            return true;
        }
        if (layout.contentHit(layout.heldPmxValue, mouseX, mouseY)) {
            minecraft.setScreen(new HeldPmxSelectionScreen(this,
                    Component.translatable("gui.mmdskin.model_settings.held_pmx"),
                    Component.translatable("gui.mmdskin.model_settings.prop_asset_hint"),
                    Component.translatable("gui.mmdskin.model_settings.pmx_disabled"),
                    SERVICE.listHeldPmxFiles(modelName), config.heldPmxFile, false, this::selectHeldPmx));
            return true;
        }
        if (layout.contentHit(layout.heldPmxNext, mouseX, mouseY)) {
            cyclePmx(true, 1);
            return true;
        }

        for (HeldPmxTransformControl control : HeldPmxTransformControl.values()) {
            int i = control.ordinal();
            if (layout.contentHit(layout.heldPmxTransformMinus[i], mouseX, mouseY)) {
                control.set(config, control.get(config) - control.step);
                return true;
            }
            if (layout.contentHit(layout.heldPmxTransformPlus[i], mouseX, mouseY)) {
                control.set(config, control.get(config) + control.step);
                return true;
            }
            if (layout.contentHit(layout.heldPmxTransformSliders[i], mouseX, mouseY)) {
                activeTransform = control;
                updateTransformValue(mouseX);
                return true;
            }
        }
        if (layout.contentHit(layout.heldPmxTransformReset, mouseX, mouseY)) {
            HeldPmxTransformControl.reset(config);
            return true;
        }

        for (int i = 0; i < layout.quickSlotButtons.length; i++) {
            UiRect slotButton = layout.quickSlotButtons[i];
            if (slotButton != null && layout.contentHit(slotButton, mouseX, mouseY)) {
                SERVICE.toggleQuickSlot(modelName, i);
                reloadQuickSlotBindings();
                return true;
            }
        }
        if (layout.contentHit(layout.vfxOverrideButton, mouseX, mouseY)) {
            com.shiroha.mmdskin.config.VfxSettings vfxSettings = com.shiroha.mmdskin.config.VfxSettings.global();
            Boolean current = vfxSettings.modelOverride(modelName);
            if (current == null) vfxSettings.setModelEnabled(modelName, true);
            else if (current) vfxSettings.setModelEnabled(modelName, false);
            else vfxSettings.clearModelOverride(modelName);
            vfxSettings.save();
            return true;
        }
        if (layout.contentHit(layout.vfxSettingsButton, mouseX, mouseY)) {
            pendingOpenVfxSettings = true;
            return true;
        }
        if (layout.contentHit(layout.vfxPreviewButton, mouseX, mouseY)) {
            pendingOpenVfxPreview = true;
            return true;
        }

        if (layout.saveButton.contains(mouseX, mouseY)) {
            saveAndClose();
            return true;
        }
        if (layout.resetButton.contains(mouseX, mouseY)) {
            config = SERVICE.resetToDefaults();
            return true;
        }
        if (layout.animButton.contains(mouseX, mouseY)) {
            pendingOpenAnimConfig = true;
            return true;
        }
        if (layout.doneButton.contains(mouseX, mouseY)) {
            pendingClose = true;
            return true;
        }
        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0) {
            activeSlider = ActiveSlider.NONE;
            activeTransform = null;
            draggingScrollbar = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (button == 0 && draggingScrollbar) {
            setScrollOffset(layout.scrollToThumb(mouseY - scrollbarGrabOffset));
            return true;
        }
        if (button == 0 && activeTransform != null) {
            if (mouseY >= layout.viewport.y && mouseY < layout.viewport.bottom()) {
                updateTransformValue(mouseX);
            }
            return true;
        }
        if (button == 0 && activeSlider != ActiveSlider.NONE) {
            if (mouseY >= layout.viewport.y && mouseY < layout.viewport.bottom()) {
                updateSliderValue(activeSlider, mouseX);
            }
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (layout.panel.contains(mouseX, mouseY)) {
            draggingScrollbar = false;
            setScrollOffset(layout.scrollBy(delta));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            this.onClose();
            return true;
        }
        switch (keyCode) {
            case GLFW.GLFW_KEY_PAGE_UP -> setScrollOffset(scrollOffset - layout.viewport.h);
            case GLFW.GLFW_KEY_PAGE_DOWN -> setScrollOffset(scrollOffset + layout.viewport.h);
            case GLFW.GLFW_KEY_HOME -> setScrollOffset(0);
            case GLFW.GLFW_KEY_END -> setScrollOffset(layout.maxScroll);
            default -> { return super.keyPressed(keyCode, scanCode, modifiers); }
        }
        draggingScrollbar = false;
        return true;
    }

    @Override
    public void onClose() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen == this) {
            minecraft.setScreen(parentScreen);
            return;
        }
        super.onClose();
    }

    @Override
    public void removed() {
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void updateLayout() {
        layout = ModelSettingsLayout.create(this.width, this.height, scrollOffset);
        scrollOffset = layout.scrollOffset;
    }

    private void setScrollOffset(double value) {
        scrollOffset = value;
        activeSlider = ActiveSlider.NONE;
        activeTransform = null;
        updateLayout();
        hoveredTarget = HoverTarget.NONE;
    }

    private void updateHoverState(int mouseX, int mouseY) {
        hoverMouseX = mouseX;
        hoverMouseY = mouseY;
        hoveredTarget = HoverTarget.NONE;
        if (layout.contentHit(layout.eyeToggle, mouseX, mouseY)) {
            hoveredTarget = HoverTarget.EYE_TOGGLE;
            return;
        }
        if (layout.contentHit(layout.tailIdleToggle, mouseX, mouseY)) {
            hoveredTarget = HoverTarget.TAIL_IDLE_LIFT;
            return;
        }
        if (layout.contentHit(layout.tailMovementToggle, mouseX, mouseY)) {
            hoveredTarget = HoverTarget.TAIL_MOVEMENT_BOOST;
            return;
        }
        if (layout.contentHit(layout.eyeSlider, mouseX, mouseY)) {
            hoveredTarget = HoverTarget.EYE_SLIDER;
            return;
        }
        if (layout.contentHit(layout.scaleSlider, mouseX, mouseY)) {
            hoveredTarget = HoverTarget.SCALE_SLIDER;
            return;
        }
        if (layout.contentHit(layout.heldBlockSlider, mouseX, mouseY)) {
            hoveredTarget = HoverTarget.HELD_BLOCK_SLIDER;
            return;
        }
        if (layout.contentHit(layout.mainPmxPrev, mouseX, mouseY)) {
            hoveredTarget = HoverTarget.MAIN_PMX_PREV;
            return;
        }
        if (layout.contentHit(layout.mainPmxNext, mouseX, mouseY)
                || layout.contentHit(layout.mainPmxValue, mouseX, mouseY)) {
            hoveredTarget = HoverTarget.MAIN_PMX_NEXT;
            return;
        }
        if (layout.contentHit(layout.heldPmxPrev, mouseX, mouseY)) {
            hoveredTarget = HoverTarget.HELD_PMX_PREV;
            return;
        }
        if (layout.contentHit(layout.heldPmxNext, mouseX, mouseY)
                || layout.contentHit(layout.heldPmxValue, mouseX, mouseY)) {
            hoveredTarget = HoverTarget.HELD_PMX_NEXT;
            return;
        }
        for (int i = 0; i < layout.quickSlotButtons.length; i++) {
            UiRect slotButton = layout.quickSlotButtons[i];
            if (slotButton != null && layout.contentHit(slotButton, mouseX, mouseY)) {
                hoveredTarget = switch (i) {
                    case 0 -> HoverTarget.SLOT_0;
                    case 1 -> HoverTarget.SLOT_1;
                    case 2 -> HoverTarget.SLOT_2;
                    default -> HoverTarget.SLOT_3;
                };
                return;
            }
        }
        if (layout.contentHit(layout.vfxSettingsButton, mouseX, mouseY)
                || layout.contentHit(layout.vfxOverrideButton, mouseX, mouseY)
                || layout.contentHit(layout.vfxPreviewButton, mouseX, mouseY)) {
            hoveredTarget = HoverTarget.DONE;
            return;
        }
        if (layout.saveButton.contains(mouseX, mouseY)) {
            hoveredTarget = HoverTarget.SAVE;
            return;
        }
        if (layout.resetButton.contains(mouseX, mouseY)) {
            hoveredTarget = HoverTarget.RESET;
            return;
        }
        if (layout.animButton.contains(mouseX, mouseY)) {
            hoveredTarget = HoverTarget.ANIM;
            return;
        }
        if (layout.doneButton.contains(mouseX, mouseY)) {
            hoveredTarget = HoverTarget.DONE;
        }
    }

    private void cyclePmx(boolean held, int direction) {
        List<String> files = held ? SERVICE.listHeldPmxFiles(modelName) : pmxFiles;
        List<String> options = new ArrayList<>(files.size() + 1);
        options.add("");
        options.addAll(files);
        String current = held ? config.heldPmxFile : config.mainPmxFile;
        int index = Math.max(0, options.indexOf(current));
        String next = options.get(Math.floorMod(index + direction, options.size()));
        if (held) {
            selectHeldPmx(next);
        } else {
            config.mainPmxFile = next;
        }
    }

    private void selectHeldPmx(String value) {
        if (!com.shiroha.mmdskin.asset.catalog.HeldPmxAssets.modelName(modelName, config.heldPmxFile)
                .equals(com.shiroha.mmdskin.asset.catalog.HeldPmxAssets.modelName(modelName, value))) {
            config.heldPmxStageMotion = "";
        }
        config.heldPmxFile = value;
    }

    private void updateSliderValue(ActiveSlider slider, double mouseX) {
        if (slider == ActiveSlider.EYE) {
            config.eyeMaxAngle = valueFromSlider(
                    layout.eyeSlider,
                    mouseX,
                    ModelConfigData.MIN_EYE_MAX_ANGLE,
                    ModelConfigData.MAX_EYE_MAX_ANGLE);
            return;
        }
        if (slider == ActiveSlider.SCALE) {
            config.modelScale = valueFromSlider(
                    layout.scaleSlider,
                    mouseX,
                    ModelConfigData.MIN_MODEL_SCALE,
                    ModelConfigData.MAX_MODEL_SCALE);
            return;
        }
        if (slider == ActiveSlider.HELD_BLOCK) {
            config.heldItemScale = valueFromSlider(
                    layout.heldBlockSlider,
                    mouseX,
                    ModelConfigData.MIN_HELD_ITEM_SCALE,
                    ModelConfigData.MAX_HELD_ITEM_SCALE);
            return;
        }
        if (slider == ActiveSlider.FACE_OUTLINE) {
            config.faceOutlineScale = valueFromSlider(layout.styleFaceOutlineSlider, mouseX, 0.0f, 2.0f);
            return;
        }
        if (slider == ActiveSlider.EYE_LIT) {
            config.eyeLitScale = valueFromSlider(layout.styleEyeLitSlider, mouseX, 0.0f, 1.5f);
        }
    }

    private static String cycleOption(String current, String... options) {
        if (options.length == 0) return current;
        int idx = 0;
        for (int i = 0; i < options.length; i++) {
            if (options[i].equals(current)) {
                idx = i;
                break;
            }
        }
        return options[(idx + 1) % options.length];
    }

    private float valueFromSlider(UiRect sliderRect, double mouseX, float min, float max) {
        float t = (float) ((mouseX - sliderRect.x) / Math.max(1.0, sliderRect.w));
        return Mth.clamp(min + (max - min) * Mth.clamp(t, 0.0f, 1.0f), min, max);
    }

    private void updateTransformValue(double mouseX) {
        activeTransform.set(config, valueFromSlider(layout.heldPmxTransformSliders[activeTransform.ordinal()],
                mouseX, activeTransform.min, activeTransform.max));
    }

    private float normalized(float value, float min, float max) {
        return Mth.clamp((value - min) / (max - min), 0.0f, 1.0f);
    }

    private HoverTarget slotHoverTarget(int index) {
        return switch (index) {
            case 0 -> HoverTarget.SLOT_0;
            case 1 -> HoverTarget.SLOT_1;
            case 2 -> HoverTarget.SLOT_2;
            default -> HoverTarget.SLOT_3;
        };
    }
    private void renderFallback(GuiGraphics guiGraphics) {
        TranslucentTrayChrome.drawOverlay(guiGraphics, this.width, this.height);
        TranslucentTrayChrome.drawPanel(guiGraphics, layout.panel.x, layout.panel.y, layout.panel.w, layout.panel.h);

        guiGraphics.drawString(this.font, this.title.getString(), layout.header.x, layout.header.y + 1, TranslucentTrayChrome.TITLE_TEXT, false);
        guiGraphics.drawString(this.font, shorten(modelName, 14), layout.header.x, layout.header.y + 10, TranslucentTrayChrome.SUBTITLE_TEXT, false);

        guiGraphics.enableScissor(layout.viewport.x, layout.viewport.y, layout.viewport.right(), layout.viewport.bottom());
        try {
            drawSettingsContents(guiGraphics);
        } finally {
            guiGraphics.disableScissor();
        }
        if (layout.maxScroll > 0) {
            UiRect track = layout.scrollTrack;
            UiRect thumb = layout.scrollThumb;
            guiGraphics.fill(track.x, track.y, track.right(), track.bottom(), TranslucentTrayChrome.SCROLL_TRACK);
            guiGraphics.fill(thumb.x, thumb.y, thumb.right(), thumb.bottom(), TranslucentTrayChrome.SCROLL_THUMB);
        }

        drawFallbackButton(guiGraphics, layout.saveButton, Component.translatable("gui.mmdskin.model_settings.save").getString(), hoveredTarget == HoverTarget.SAVE);
        drawFallbackButton(guiGraphics, layout.resetButton, Component.translatable("gui.mmdskin.model_settings.reset").getString(), hoveredTarget == HoverTarget.RESET);
        drawFallbackButton(guiGraphics, layout.animButton, Component.translatable("gui.mmdskin.model_settings.anim_config").getString(), hoveredTarget == HoverTarget.ANIM);
        drawFallbackButton(guiGraphics, layout.doneButton, Component.translatable("gui.done").getString(), hoveredTarget == HoverTarget.DONE);
    }

    private void drawSettingsContents(GuiGraphics guiGraphics) {
        float eyeAngleNormalized = normalized(
                config.eyeMaxAngle,
                ModelConfigData.MIN_EYE_MAX_ANGLE,
                ModelConfigData.MAX_EYE_MAX_ANGLE);
        float modelScaleNormalized = normalized(
                config.modelScale,
                ModelConfigData.MIN_MODEL_SCALE,
                ModelConfigData.MAX_MODEL_SCALE);
        float heldBlockScaleNormalized = normalized(
                config.heldItemScale,
                ModelConfigData.MIN_HELD_ITEM_SCALE,
                ModelConfigData.MAX_HELD_ITEM_SCALE);
        drawFallbackCard(guiGraphics, layout.eyeCard, Component.translatable("gui.mmdskin.model_settings.eye_tracking").getString());
        guiGraphics.drawString(this.font, Component.translatable("gui.mmdskin.model_settings.eye_tracking_enabled").getString(), layout.eyeCard.x + 4, layout.eyeToggle.y, TranslucentTrayChrome.BODY_TEXT, false);
        drawFallbackSlider(
                guiGraphics,
                layout.eyeSlider,
                Component.translatable("gui.mmdskin.model_settings.eye_max_angle", String.format("%.0f", Math.toDegrees(config.eyeMaxAngle))).getString(),
                eyeAngleNormalized
        );
        drawFallbackToggle(guiGraphics, layout.eyeToggle, config.eyeTrackingEnabled, hoveredTarget == HoverTarget.EYE_TOGGLE);

        drawIdleStyles(guiGraphics);

        drawFallbackCard(guiGraphics, layout.scaleCard, Component.translatable("gui.mmdskin.model_settings.model_display").getString());
        drawFallbackSlider(
                guiGraphics,
                layout.scaleSlider,
                Component.translatable("gui.mmdskin.model_settings.model_scale", String.format("%.2f", config.modelScale)).getString(),
                modelScaleNormalized
        );

        drawFallbackCard(guiGraphics, layout.heldBlockCard, Component.translatable("gui.mmdskin.model_settings.held_item_display").getString());
        drawFallbackSlider(
                guiGraphics,
                layout.heldBlockSlider,
                Component.translatable("gui.mmdskin.model_settings.held_item_scale", String.format("%.2f", config.heldItemScale)).getString(),
                heldBlockScaleNormalized
        );

        drawPmxChooser(guiGraphics, layout.mainPmxCard, layout.mainPmxPrev, layout.mainPmxValue, layout.mainPmxNext,
                "gui.mmdskin.model_settings.main_pmx", config.mainPmxFile,
                "gui.mmdskin.model_settings.pmx_auto", HoverTarget.MAIN_PMX_PREV, HoverTarget.MAIN_PMX_NEXT);
        drawPmxChooser(guiGraphics, layout.heldPmxCard, layout.heldPmxPrev, layout.heldPmxValue, layout.heldPmxNext,
                "gui.mmdskin.model_settings.held_pmx", config.heldPmxFile,
                "gui.mmdskin.model_settings.pmx_disabled", HoverTarget.HELD_PMX_PREV, HoverTarget.HELD_PMX_NEXT);

        drawFallbackCard(guiGraphics, layout.heldPmxTransformCard,
                Component.translatable("gui.mmdskin.model_settings.held_pmx_transform").getString());
        for (HeldPmxTransformControl control : HeldPmxTransformControl.values()) {
            int i = control.ordinal();
            String value = String.format(java.util.Locale.ROOT, "%.2f", control.get(config));
            drawFallbackSlider(guiGraphics, layout.heldPmxTransformSliders[i],
                    Component.translatable(control.labelKey, value).getString(),
                    normalized(control.get(config), control.min, control.max));
            UiRect minus = layout.heldPmxTransformMinus[i];
            UiRect plus = layout.heldPmxTransformPlus[i];
            drawFallbackButton(guiGraphics, minus, "-", layout.contentHit(minus, hoverMouseX, hoverMouseY));
            drawFallbackButton(guiGraphics, plus, "+", layout.contentHit(plus, hoverMouseX, hoverMouseY));
        }
        drawFallbackButton(guiGraphics, layout.heldPmxTransformReset,
                Component.translatable("gui.mmdskin.model_settings.held_pmx_transform_reset").getString(),
                layout.contentHit(layout.heldPmxTransformReset, hoverMouseX, hoverMouseY));

        drawFallbackCard(guiGraphics, layout.heldPmxOptionsCard, Component.translatable("gui.mmdskin.model_settings.held_pmx_options").getString());
        guiGraphics.drawString(font,Component.translatable("gui.mmdskin.model_settings.held_pmx_physics"),layout.heldPmxOptionsCard.x+4,layout.heldPmxPhysicsToggle.y,TranslucentTrayChrome.BODY_TEXT,false);
        drawFallbackToggle(guiGraphics,layout.heldPmxPhysicsToggle,config.heldPmxPhysicsEnabled,layout.contentHit(layout.heldPmxPhysicsToggle,hoverMouseX,hoverMouseY));
        String bone=config.heldPmxBone.isEmpty()?Component.translatable("gui.mmdskin.model_settings.prop_bone_default").getString():config.heldPmxBone;
        String motion=config.heldPmxStageMotion.isEmpty()?Component.translatable("gui.mmdskin.model_settings.prop_motion_disabled").getString():config.heldPmxStageMotion;
        drawFallbackButton(guiGraphics,layout.heldPmxBoneButton,font.plainSubstrByWidth(Component.translatable("gui.mmdskin.model_settings.prop_bone",bone).getString(),layout.heldPmxBoneButton.w-8),layout.contentHit(layout.heldPmxBoneButton,hoverMouseX,hoverMouseY));
        drawFallbackButton(guiGraphics,layout.heldPmxMotionButton,font.plainSubstrByWidth(Component.translatable("gui.mmdskin.model_settings.prop_motion",motion).getString(),layout.heldPmxMotionButton.w-8),layout.contentHit(layout.heldPmxMotionButton,hoverMouseX,hoverMouseY));
        drawFallbackButton(guiGraphics,layout.heldPmxTimelineButton,
                Component.translatable(config.heldPmxFile.isEmpty() || config.heldPmxStageMotion.isEmpty()
                        ? "gui.mmdskin.timeline.select_assets" : "gui.mmdskin.timeline.open").getString(),
                layout.contentHit(layout.heldPmxTimelineButton,hoverMouseX,hoverMouseY));
        drawFallbackCard(guiGraphics, layout.tailCard, Component.translatable("gui.mmdskin.model_settings.tail_physics").getString());
        guiGraphics.drawString(this.font, Component.translatable("gui.mmdskin.model_settings.tail_idle_lift").getString(),
                layout.tailCard.x + 4, layout.tailIdleToggle.y, TranslucentTrayChrome.BODY_TEXT, false);
        drawFallbackToggle(guiGraphics, layout.tailIdleToggle, config.tailIdleLiftEnabled,
                hoveredTarget == HoverTarget.TAIL_IDLE_LIFT);
        guiGraphics.drawString(this.font, Component.translatable("gui.mmdskin.model_settings.tail_movement_boost").getString(),
                layout.tailCard.x + 4, layout.tailMovementToggle.y, TranslucentTrayChrome.BODY_TEXT, false);
        drawFallbackToggle(guiGraphics, layout.tailMovementToggle, config.tailMovementBoostEnabled,
                hoveredTarget == HoverTarget.TAIL_MOVEMENT_BOOST);

        drawFallbackCard(guiGraphics, layout.styleCard, Component.translatable("gui.mmdskin.model_settings.style").getString());
        drawFallbackButton(guiGraphics, layout.styleStockingBtn,
                font.plainSubstrByWidth(Component.translatable("gui.mmdskin.model_settings.style.stocking",
                        Component.translatable("gui.mmdskin.model_settings.style.stocking." + config.stockingPreset).getString()).getString(),
                        layout.styleStockingBtn.w - 6),
                layout.contentHit(layout.styleStockingBtn, hoverMouseX, hoverMouseY));
        drawFallbackButton(guiGraphics, layout.styleHairOutlineBtn,
                font.plainSubstrByWidth(Component.translatable("gui.mmdskin.model_settings.style.hair_outline",
                        Component.translatable("gui.mmdskin.model_settings.style.outline." + config.hairOutlineMode).getString()).getString(),
                        layout.styleHairOutlineBtn.w - 6),
                layout.contentHit(layout.styleHairOutlineBtn, hoverMouseX, hoverMouseY));
        drawFallbackButton(guiGraphics, layout.styleBangsBtn,
                font.plainSubstrByWidth(Component.translatable("gui.mmdskin.model_settings.style.bangs",
                        Component.translatable("gui.mmdskin.model_settings.style.toggle." + config.bangsShadowMode).getString()).getString(),
                        layout.styleBangsBtn.w - 6),
                layout.contentHit(layout.styleBangsBtn, hoverMouseX, hoverMouseY));
        drawFallbackButton(guiGraphics, layout.styleThroughHairBtn,
                font.plainSubstrByWidth(Component.translatable("gui.mmdskin.model_settings.style.through_hair",
                        Component.translatable("gui.mmdskin.model_settings.style.toggle." + config.throughHairMode).getString()).getString(),
                        layout.styleThroughHairBtn.w - 6),
                layout.contentHit(layout.styleThroughHairBtn, hoverMouseX, hoverMouseY));
        drawFallbackSlider(guiGraphics, layout.styleFaceOutlineSlider,
                Component.translatable("gui.mmdskin.model_settings.style.face_outline_scale",
                        String.format(java.util.Locale.ROOT, "%.2f", config.faceOutlineScale)).getString(),
                normalized(config.faceOutlineScale, 0.0f, 2.0f));
        drawFallbackSlider(guiGraphics, layout.styleEyeLitSlider,
                Component.translatable("gui.mmdskin.model_settings.style.eye_lit_scale",
                        String.format(java.util.Locale.ROOT, "%.2f", config.eyeLitScale)).getString(),
                normalized(config.eyeLitScale, 0.0f, 1.5f));

        drawFallbackCard(guiGraphics, layout.quickCard, Component.translatable("gui.mmdskin.model_settings.quick_bind").getString());
        for (int i = 0; i < quickSlotBindings.size() && i < layout.quickSlotButtons.length; i++) {
            ModelSettingsApplicationService.QuickSlotBinding binding = quickSlotBindings.get(i);
            UiRect rect = layout.quickSlotButtons[i];
            int bg = binding.boundToCurrentModel()
                    ? TranslucentTrayChrome.CARD_SELECTED
                    : TranslucentTrayChrome.cardBackground(false, hoveredTarget == slotHoverTarget(i));
            guiGraphics.fill(rect.x, rect.y, rect.x + rect.w, rect.y + rect.h, bg);
            guiGraphics.drawCenteredString(this.font, buildQuickSlotLabel(binding), rect.centerX(), rect.y + 4, TranslucentTrayChrome.TITLE_TEXT);
        }
        Boolean vfxOverride = com.shiroha.mmdskin.config.VfxSettings.global().modelOverride(modelName);
        String modeText = vfxOverride == null
                ? Component.translatable("gui.mmdskin.vfx.settings.inherit",
                        Component.translatable(com.shiroha.mmdskin.config.VfxSettings.global().isEnabled()
                                ? "gui.mmdskin.vfx.on" : "gui.mmdskin.vfx.off").getString()).getString()
                : Component.translatable("gui.mmdskin.vfx.settings.explicit",
                        Component.translatable(vfxOverride ? "gui.mmdskin.vfx.on" : "gui.mmdskin.vfx.off").getString()).getString();
        drawFallbackCard(guiGraphics, layout.vfxCard,
                Component.translatable("gui.mmdskin.vfx.settings.card_title").getString());
        drawFallbackButton(guiGraphics, layout.vfxOverrideButton,
                font.plainSubstrByWidth(Component.translatable("gui.mmdskin.vfx.settings.model_switch", modeText).getString(),
                        layout.vfxOverrideButton.w - 6),
                layout.contentHit(layout.vfxOverrideButton, hoverMouseX, hoverMouseY));
        drawFallbackButton(guiGraphics, layout.vfxSettingsButton,
                font.plainSubstrByWidth(Component.translatable("gui.mmdskin.vfx.settings.open_settings").getString(),
                        layout.vfxSettingsButton.w - 6),
                layout.contentHit(layout.vfxSettingsButton, hoverMouseX, hoverMouseY));
        drawFallbackButton(guiGraphics, layout.vfxPreviewButton,
                font.plainSubstrByWidth(Component.translatable("gui.mmdskin.vfx.settings.open_preview").getString(),
                        layout.vfxPreviewButton.w - 6),
                layout.contentHit(layout.vfxPreviewButton, hoverMouseX, hoverMouseY));
    }

    private void drawIdleStyles(GuiGraphics graphics) {
        drawFallbackCard(graphics, layout.idleStyleCard,
                Component.translatable("gui.mmdskin.model_settings.idle_style_title").getString());
        if (allMotionSlotsMapped) {
            UiRect rect = layout.idleMappingButton;
            drawFallbackButton(graphics, rect,
                    Component.translatable("gui.mmdskin.model_settings.idle_style.mapped").getString(),
                    layout.contentHit(rect, hoverMouseX, hoverMouseY));
            return;
        }
        for (int i = 0; i < layout.idleStyleButtons.length; i++) {
            UiRect rect = layout.idleStyleButtons[i];
            String style = ModelConfigData.IDLE_POSE_STYLES.get(i);
            boolean selected = style.equals(config.idlePoseStyle);
            int background = TranslucentTrayChrome.cardBackground(selected, layout.contentHit(rect, hoverMouseX, hoverMouseY));
            graphics.fill(rect.x, rect.y, rect.right(), rect.bottom(), background);
            if (selected) {
                graphics.fill(rect.x, rect.bottom() - 1, rect.right(), rect.bottom(), TranslucentTrayChrome.TITLE_TEXT);
            }
            String label = Component.translatable("gui.mmdskin.model_settings.idle_style." + style).getString();
            graphics.drawCenteredString(font, label, rect.centerX(), rect.y + 4, TranslucentTrayChrome.TITLE_TEXT);
        }
    }

    private void drawPmxChooser(GuiGraphics guiGraphics, UiRect card, UiRect prev, UiRect value, UiRect next,
                                String titleKey, String selected, String emptyKey,
                                HoverTarget prevTarget, HoverTarget nextTarget) {
        drawFallbackCard(guiGraphics, card, Component.translatable(titleKey).getString());
        drawFallbackButton(guiGraphics, prev, "<", hoveredTarget == prevTarget);
        drawFallbackButton(guiGraphics, next, ">", hoveredTarget == nextTarget);
        String label = selected == null || selected.isEmpty()
                ? Component.translatable(emptyKey).getString() : selected;
        guiGraphics.drawCenteredString(this.font, shorten(label, 19),
                value.centerX(), value.y + 4, TranslucentTrayChrome.SUBTITLE_TEXT);
    }

    private void drawFallbackCard(GuiGraphics guiGraphics, UiRect rect, String title) {
        TranslucentTrayChrome.fillListArea(guiGraphics, rect.x, rect.y, rect.w, rect.h);
        guiGraphics.drawString(this.font, title, rect.x + 4, rect.y + 3, TranslucentTrayChrome.BODY_TEXT, false);
    }

    private void drawFallbackSlider(GuiGraphics guiGraphics, UiRect rect, String label, float normalized) {
        guiGraphics.drawString(this.font, label, rect.x, rect.y - 9, TranslucentTrayChrome.SUBTITLE_TEXT, false);
        guiGraphics.fill(rect.x, rect.y + 3, rect.x + rect.w, rect.y + 7, 0x28FFFFFF);
        int fillRight = rect.x + Math.round(rect.w * normalized);
        guiGraphics.fill(rect.x, rect.y + 3, fillRight, rect.y + 7, 0x58FFFFFF);
    }

    private void drawFallbackToggle(GuiGraphics guiGraphics, UiRect rect, boolean enabled, boolean hovered) {
        guiGraphics.fill(rect.x, rect.y, rect.x + rect.w, rect.y + rect.h, hovered ? 0x30FFFFFF : 0x1A000000);
        int knobSize = rect.h - 2;
        int knobX = enabled ? rect.x + rect.w - knobSize - 1 : rect.x + 1;
        guiGraphics.fill(knobX, rect.y + 1, knobX + knobSize, rect.y + rect.h - 1, 0xFFDDE8F8);
    }

    private void drawFallbackButton(GuiGraphics guiGraphics, UiRect rect, String text, boolean hovered) {
        TranslucentTrayChrome.drawButton(guiGraphics, this.font, rect.x, rect.y, rect.w, rect.h, text, hovered, true);
    }

    private void saveAndClose() {
        SERVICE.save(modelName, config);
        pendingClose = true;
    }

    private void reloadQuickSlotBindings() {
        quickSlotBindings = List.copyOf(SERVICE.getQuickSlotBindings(modelName));
    }

    private void flushPendingActions(Minecraft minecraft) {
        if (pendingOpenVfxSettings && minecraft.screen == this) {
            pendingOpenVfxSettings = false;
            minecraft.setScreen(new com.shiroha.mmdskin.ui.vfx.VfxModelSettingsScreen(
                    modelName, config.mainPmxFile, this));
            return;
        }
        if (pendingOpenVfxPreview && minecraft.screen == this) {
            pendingOpenVfxPreview = false;
            minecraft.setScreen(new com.shiroha.mmdskin.ui.vfx.VfxPreviewScreen(
                    modelName, config.mainPmxFile, this));
            return;
        }
        if (pendingOpenAnimConfig && minecraft.screen == this) {
            pendingOpenAnimConfig = false;
            minecraft.setScreen(new ModelAnimationScreen(modelName, this));
            return;
        }
        if (pendingClose && minecraft.screen == this) {
            pendingClose = false;
            minecraft.setScreen(parentScreen);
        }
    }

    private void closeAfterFailure(Throwable throwable) {
        LOGGER.error("[ModelSettings] Native settings render failed and will close", throwable);
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen == this) {
            minecraft.setScreen(parentScreen);
        }
    }

    private static String buildQuickSlotLabel(ModelSettingsApplicationService.QuickSlotBinding binding) {
        String base = Component.translatable("gui.mmdskin.model_settings.slot", binding.slot() + 1).getString();
        if (binding.boundToCurrentModel()) {
            return "[x] " + base;
        }
        if (binding.boundModel() != null && !binding.boundModel().isEmpty()) {
            return "[*] " + base;
        }
        return "[ ] " + base;
    }

    private static String shorten(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) {
            return value == null ? "" : value;
        }
        if (maxChars <= 3) {
            return value.substring(0, Math.max(0, maxChars));
        }
        return value.substring(0, maxChars - 2) + "..";
    }

}
