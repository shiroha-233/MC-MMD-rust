package com.shiroha.mmdskin.ui;

import com.shiroha.mmdskin.render.effectpack.EffectPackRuntime;
import com.shiroha.mmdskin.render.effectpack.StylePackScreenModel;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * 面向 Minecraft 1.21 的角色风格包 (StylePack v1.0) 配置界面。
 * 提供内置 ZZZ/HSR/Genshin/MMD 预设切换、外部导入、全局微调滑块与材质分类预览。
 */
public class StylePackConfigScreen extends Screen {
    private static final int PRESET_ROW_HEIGHT = 22;
    private static final int MAX_VISIBLE_PRESETS = 7;

    private final Screen parent;
    private final StylePackScreenModel model;
    private final List<String> previewMaterials;

    private EditBox importPathBox;
    private int presetPage = 0;

    public StylePackConfigScreen(Screen parent) {
        this(parent, createModel(EffectPackRuntime.get()), StylePackScreenModel.DEFAULT_PREVIEW_MATERIALS);
    }

    public StylePackConfigScreen(Screen parent, List<String> previewMaterials) {
        this(parent, createModel(EffectPackRuntime.get()), previewMaterials);
    }

    private static StylePackScreenModel createModel(EffectPackRuntime runtime) {
        return new StylePackScreenModel(runtime.library(), runtime.config(), runtime.settings(),
                runtime.scan(), runtime::save, runtime::reload);
    }

    public StylePackConfigScreen(Screen parent, StylePackScreenModel model, List<String> previewMaterials) {
        super(Component.literal("MMD 角色风格包配置 (StylePack v1.0)"));
        this.parent = parent;
        this.model = model;
        this.previewMaterials = previewMaterials == null || previewMaterials.isEmpty()
                ? StylePackScreenModel.DEFAULT_PREVIEW_MATERIALS
                : List.copyOf(previewMaterials);
    }

    @Override
    protected void init() {
        super.init();
        int leftX = 18;
        int leftW = Math.min(200, Math.max(150, this.width / 3 - 20));
        int rightX = leftX + leftW + 18;
        int rightW = Math.max(180, this.width - rightX - 18);

        List<StylePackScreenModel.PresetOption> options = model.allOptions();
        int totalPages = Math.max(1, (options.size() + MAX_VISIBLE_PRESETS - 1) / MAX_VISIBLE_PRESETS);
        presetPage = Math.max(0, Math.min(presetPage, totalPages - 1));
        int startIdx = presetPage * MAX_VISIBLE_PRESETS;
        int endIdx = Math.min(options.size(), startIdx + MAX_VISIBLE_PRESETS);

        int y = 42;
        for (int i = startIdx; i < endIdx; i++) {
            StylePackScreenModel.PresetOption option = options.get(i);
            boolean selected = option.id().equals(model.selectedId());
            String label = (selected ? "▶ " : "") + option.displayName();
            addRenderableWidget(Button.builder(Component.literal(label), btn -> {
                model.selectPreset(option.id());
                rebuildWidgets();
            }).bounds(leftX, y, leftW, 20).build());
            y += PRESET_ROW_HEIGHT;
        }

        if (totalPages > 1) {
            int navY = 42 + MAX_VISIBLE_PRESETS * PRESET_ROW_HEIGHT + 4;
            int halfW = (leftW - 4) / 2;
            addRenderableWidget(Button.builder(Component.literal("◀ 上一页"), btn -> {
                presetPage = Math.max(0, presetPage - 1);
                rebuildWidgets();
            }).bounds(leftX, navY, halfW, 18).build());
            addRenderableWidget(Button.builder(Component.literal("下一页 ▶"), btn -> {
                presetPage = Math.min(totalPages - 1, presetPage + 1);
                rebuildWidgets();
            }).bounds(leftX + halfW + 4, navY, halfW, 18).build());
        }

        // 右侧上半：外部导入栏
        int boxW = Math.max(100, rightW - 148);
        String previousInput = importPathBox != null ? importPathBox.getValue() : "";
        importPathBox = new EditBox(this.font, rightX, 42, boxW, 20, Component.literal("外部 StylePack 路径"));
        importPathBox.setMaxLength(512);
        importPathBox.setValue(previousInput);
        importPathBox.setHint(Component.literal("输入 .stylepack.json / .zip / 目录路径"));
        addRenderableWidget(importPathBox);

        addRenderableWidget(Button.builder(Component.literal("导入包"), btn -> {
            String raw = importPathBox.getValue().trim();
            if (raw.startsWith("\"") && raw.endsWith("\"") && raw.length() >= 2) {
                raw = raw.substring(1, raw.length() - 1);
            }
            if (!raw.isEmpty()) {
                model.importExternalPack(Path.of(raw));
                rebuildWidgets();
            }
        }).bounds(rightX + boxW + 4, 42, 70, 20).build());

        addRenderableWidget(Button.builder(Component.literal("刷新"), btn -> {
            model.reloadLibrary();
            rebuildWidgets();
        }).bounds(rightX + boxW + 78, 42, 66, 20).build());

        // 右侧中段：描边 / 边缘光 / 色阶覆盖滑块
        int sliderY = 74;
        int sliderStep = 22;
        addRenderableWidget(new StyleSlider(
                rightX, sliderY, rightW, 18,
                model.toonStepsOverride() == 0 ? 0.0 : (model.toonStepsOverride() - 1) / 4.0,
                v -> {
                    int steps = (int) Math.round(v * 4.0);
                    return Component.literal("色阶覆盖: " + (steps <= 0 ? "跟随风格包" : (steps + 1) + " 段"));
                },
                v -> {
                    int steps = (int) Math.round(v * 4.0);
                    model.setToonStepsOverride(steps <= 0 ? 0 : steps + 1);
                }
        ));

        addRenderableWidget(new StyleSlider(
                rightX, sliderY + sliderStep, rightW, 18,
                normalize(model.transitionSoftnessScale(), 0.2f, 3.0f),
                v -> Component.literal(String.format(Locale.ROOT, "明暗交界柔和度倍率: %.2fx", denormalize(v, 0.2f, 3.0f))),
                v -> model.setTransitionSoftnessScale(denormalize(v, 0.2f, 3.0f))
        ));

        addRenderableWidget(new StyleSlider(
                rightX, sliderY + sliderStep * 2, rightW, 18,
                normalize(model.outlineWidthScale(), 0.0f, 3.0f),
                v -> Component.literal(String.format(Locale.ROOT, "描边宽度倍率: %.2fx", denormalize(v, 0.0f, 3.0f))),
                v -> model.setOutlineWidthScale(denormalize(v, 0.0f, 3.0f))
        ));

        addRenderableWidget(new StyleSlider(
                rightX, sliderY + sliderStep * 3, rightW, 18,
                normalize(model.rimIntensityScale(), 0.0f, 3.0f),
                v -> Component.literal(String.format(Locale.ROOT, "边缘光强度倍率: %.2fx", denormalize(v, 0.0f, 3.0f))),
                v -> model.setRimIntensityScale(denormalize(v, 0.0f, 3.0f))
        ));

        addRenderableWidget(new StyleSlider(
                rightX, sliderY + sliderStep * 4, rightW, 18,
                normalize(model.exposureScale(), 0.5f, 2.0f),
                v -> Component.literal(String.format(Locale.ROOT, "曝光倍率: %.2fx", denormalize(v, 0.5f, 2.0f))),
                v -> model.setExposureScale(denormalize(v, 0.5f, 2.0f))
        ));

        // 底部按钮栏
        int bottomY = this.height - 28;
        int btnW = 104;
        int centerX = this.width / 2;
        addRenderableWidget(Button.builder(Component.literal("重置覆盖参数"), btn -> {
            model.resetOverrides();
            rebuildWidgets();
        }).bounds(centerX - btnW - btnW / 2 - 8, bottomY, btnW, 20).build());

        addRenderableWidget(Button.builder(Component.literal("保存并应用"), btn -> {
            try {
                model.save();
            } catch (IOException ignored) { }
            rebuildWidgets();
        }).bounds(centerX - btnW / 2, bottomY, btnW, 20).build());

        addRenderableWidget(Button.builder(Component.literal("返回"), btn -> onClose())
                .bounds(centerX + btnW / 2 + 8, bottomY, btnW, 20).build());
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(guiGraphics);
        guiGraphics.fill(0, 0, this.width, this.height, 0x90101218);
        super.render(guiGraphics, mouseX, mouseY, partialTick);

        int leftX = 18;
        int leftW = Math.min(200, Math.max(150, this.width / 3 - 20));
        int rightX = leftX + leftW + 18;
        int rightW = Math.max(180, this.width - rightX - 18);

        guiGraphics.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
        guiGraphics.drawString(this.font, "风格预设列表", leftX, 28, 0xA8C8FF, false);
        guiGraphics.drawString(this.font, "外部导入与全局覆盖参数", rightX, 28, 0xA8C8FF, false);

        // 材质部位匹配预览面板
        int previewY = 190;
        int previewBottom = this.height - 40;
        if (previewBottom > previewY + 24) {
            guiGraphics.fill(rightX, previewY, rightX + rightW, previewBottom, 0x80181C24);
            guiGraphics.drawString(this.font, "材质部位匹配预览 (3-Tier Semantic Classifier)", rightX + 6, previewY + 6, 0xFFE082, false);
            List<StylePackScreenModel.MaterialMatchPreview> matches = model.previewMaterialMatches(previewMaterials);
            int rowY = previewY + 20;
            for (StylePackScreenModel.MaterialMatchPreview m : matches) {
                if (rowY + 11 > previewBottom - 4) break;
                String line = String.format(Locale.ROOT, "#%d %s -> [%s] (%s) | 描边:%.1fpx 边缘光:%.2f 色阶:%d",
                        m.index(), m.materialName(), m.matchedCategory(), m.matchedSource(),
                        m.effectiveOutlineWidthPx(), m.effectiveRimIntensity(), m.effectiveToonSteps());
                guiGraphics.drawString(this.font, font.plainSubstrByWidth(line, rightW - 12), rightX + 6, rowY, 0xE0E6F0, false);
                rowY += 12;
            }
        }

        if (!model.statusMessage().isEmpty()) {
            guiGraphics.drawString(this.font, font.plainSubstrByWidth(model.statusMessage(), leftW), leftX, this.height - 44, 0x80E8A0, false);
        }
    }

    @Override
    public void onClose() {
        try {
            model.save();
        } catch (IOException ignored) { }
        Minecraft.getInstance().setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static double normalize(float val, float min, float max) {
        return Math.max(0.0, Math.min(1.0, (val - min) / Math.max(max - min, 0.0001f)));
    }

    private static float denormalize(double t, float min, float max) {
        return (float) (min + Math.max(0.0, Math.min(1.0, t)) * (max - min));
    }

    private static final class StyleSlider extends AbstractSliderButton {
        private final DoubleFunction<Component> labelProvider;
        private final DoubleConsumer onApply;

        StyleSlider(int x, int y, int width, int height, double initialValue,
                    DoubleFunction<Component> labelProvider, DoubleConsumer onApply) {
            super(x, y, width, height, labelProvider.apply(initialValue), initialValue);
            this.labelProvider = labelProvider;
            this.onApply = onApply;
        }

        @Override
        protected void updateMessage() {
            setMessage(labelProvider.apply(this.value));
        }

        @Override
        protected void applyValue() {
            onApply.accept(this.value);
        }
    }
}
