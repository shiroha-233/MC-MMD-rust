package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.effectpack.EffectPackRuntime;
import com.shiroha.mmdskin.render.effectpack.FxEffect;
import com.shiroha.mmdskin.render.effectpack.StylePackImporter;
import com.shiroha.mmdskin.scene.client.SceneModelManager;
import com.shiroha.mmdskin.ui.StylePackConfigScreen;
import com.shiroha.mmdskin.ui.selector.application.MaterialVisibilityApplicationService;
import com.shiroha.mmdskin.ui.selector.application.MaterialVisibilityApplicationService.MaterialEntryState;
import com.shiroha.mmdskin.ui.selector.application.MaterialVisibilityApplicationService.MaterialScreenContext;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** 从已加载的模型读取真实材质列表，支持 StylePack 预设切换与逐材质效果覆写。 */
public final class MaterialEffectsScreen extends Screen {
    private static final MaterialVisibilityApplicationService MATERIALS = ModelSelectorServices.materialVisibility();
    private static final String[][] PRESET_CHIPS = {
            {"", "关"},
            {"builtin:zzz", "ZZZ"},
            {"builtin:hsr", "HSR"},
            {"builtin:genshin", "原神"},
            {"builtin:mmd", "MMD"}
    };

    private final Screen parent;
    private final EffectPackRuntime runtime = EffectPackRuntime.get();
    private boolean placed;
    private int page;
    private MaterialScreenContext context;
    private List<MaterialEntryState> materials = List.of();
    private String status = "每个材质可选择内置风格预设或已导入 FX；继承、关闭和独立效果分别保存。";

    public MaterialEffectsScreen(Screen parent) {
        super(Component.literal("材质效果组合"));
        this.parent = parent;
        loadModel();
    }

    private void loadModel() {
        context = null;
        materials = List.of();
        if (placed) {
            String name = SceneModelManager.getInstance().getSceneModelName();
            if (name != null) {
                var model = ClientRenderRuntime.get().modelRepository().acquire(ModelRequestKey.scene(name, name));
                if (model != null && model.modelInstance() != null)
                    context = new MaterialScreenContext(model.modelInstance().getModelHandle(), name, name);
            }
        } else {
            context = MATERIALS.createPlayerContext().orElse(null);
        }
        if (context != null) materials = MATERIALS.loadMaterials(context);
        status = context == null ? (placed ? "请先放置并加载一个场景。" : "请先选择并加载一个角色模型。")
                : "每个材质可选择内置风格预设或已导入 FX；继承、关闭和独立效果分别保存。";
    }

    @Override protected void init() {
        int left = left(), panel = panel();
        addRenderableWidget(Button.builder(Component.literal((!placed ? "✓ " : "") + "角色"), b -> switchTarget(false)).bounds(left, 26, 56, 18).build());
        addRenderableWidget(Button.builder(Component.literal((placed ? "✓ " : "") + "场景"), b -> switchTarget(true)).bounds(left + 60, 26, 56, 18).build());
        addRenderableWidget(Button.builder(Component.literal("风格微调"), b -> {
            List<String> matNames = materials.stream().map(MaterialEntryState::name).toList();
            Minecraft.getInstance().setScreen(new StylePackConfigScreen(this, matNames));
        }).bounds(left + panel - 134, 26, 68, 18).build());
        addRenderableWidget(Button.builder(Component.literal("刷新材质"), b -> { loadModel(); page = 0; rebuildWidgets(); }).bounds(left + panel - 62, 26, 62, 18).build());

        // 一键整模 StylePack 预设切换条（同步 characters / scenes 默认风格）
        int chipGap = 4;
        int chipW = (panel - chipGap * (PRESET_CHIPS.length - 1)) / PRESET_CHIPS.length;
        String activeModelEffectId = placed ? runtime.settings().scenes : runtime.settings().characters;
        for (int i = 0; i < PRESET_CHIPS.length; i++) {
            String presetId = PRESET_CHIPS[i][0];
            String chipName = PRESET_CHIPS[i][1];
            boolean selected = presetId.equals(activeModelEffectId == null ? "" : activeModelEffectId);
            addRenderableWidget(Button.builder(Component.literal((selected ? "✓ " : "") + chipName), b -> {
                if (placed) runtime.settings().scenes = presetId;
                else runtime.settings().characters = presetId;
                runtime.save();
                status = presetId.isEmpty()
                        ? "已关闭整模默认 StylePack"
                        : "已应用整模预设: " + effectLabel(presetId);
                rebuildWidgets();
            }).bounds(left + i * (chipW + chipGap), 48, chipW, 18).build());
        }

        FxEffect wholeEffect = runtime.effect(activeModelEffectId);
        FxEffect.StylePackData wholeStyle = wholeEffect != null ? wholeEffect.stylePack() : null;

        if (page * rows() >= materials.size()) page = 0;
        for (int i = page * rows(); i < Math.min((page + 1) * rows(), materials.size()); i++) {
            var material = materials.get(i);
            var rule = runtime.settings().rule(placed, context.modelName(), material.index(), material.name());
            String inheritLabel = wholeStyle != null
                    ? "继承 [" + wholeStyle.resolveMaterial(material.index(), material.name()).category() + "]"
                    : "继承整模默认";
            String label = rule == null ? inheritLabel : rule.effect().isEmpty() ? "关闭效果" : effectLabel(rule.effect());
            int buttonWidth = panel / 2;
            addRenderableWidget(Button.builder(Component.literal(font.plainSubstrByWidth(label, buttonWidth - 12)), b -> {
                Minecraft.getInstance().setScreen(new MaterialFxPickerScreen(this, material));
            }).bounds(left + panel - buttonWidth, 92 + (i - page * rows()) * 24, buttonWidth, 20)
                    .tooltip(Tooltip.create(Component.literal(label + (rule == null ? "" : "\n" + rule.effect())))).build());
        }

        int cell = (panel - 12) / 4, y = height - 28;
        addRenderableWidget(Button.builder(Component.literal("上一页"), b -> { page = Math.max(0, page - 1); rebuildWidgets(); }).bounds(left, y, cell, 20).build());
        addRenderableWidget(Button.builder(Component.literal("下一页"), b -> { if ((page + 1) * rows() < materials.size()) page++; rebuildWidgets(); }).bounds(left + cell + 4, y, cell, 20).build());
        addRenderableWidget(Button.builder(Component.literal("全部继承"), b -> {
            if (context != null) {
                (placed ? runtime.settings().sceneMaterials : runtime.settings().characterMaterials).remove(context.modelName());
                runtime.save();
                rebuildWidgets();
            }
        }).bounds(left + (cell + 4) * 2, y, cell, 20).build());
        addRenderableWidget(Button.builder(Component.literal("完成"), b -> onClose()).bounds(left + (cell + 4) * 3, y, cell, 20).build());
    }

    private void switchTarget(boolean scene) { placed = scene; page = 0; loadModel(); rebuildWidgets(); }
    private int panel() { return Math.min(520, width - 20); }
    private int left() { return (width - panel()) / 2; }
    private int rows() { return Math.max(1, (height - 156) / 24); }

    private String effectLabel(String id) {
        if (id == null || id.isEmpty()) return "关闭效果";
        var effect = runtime.effect(id);
        if (effect == null) return "未加载：" + id;
        if (id.startsWith("builtin:")) return effect.name() + " · 内置预设";
        int slash = id.indexOf('/');
        String pack = slash >= 0 ? id.substring(0, slash) : id;
        return effect.name() + " · " + pack;
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, 10, 0xffffff);
        String activeId = placed ? runtime.settings().scenes : runtime.settings().characters;
        FxEffect activeWhole = runtime.effect(activeId);
        String wholeText = activeWhole != null ? activeWhole.name() : "无 (原版 Toon)";
        String name = context == null ? "没有已加载的模型" : context.modelName() + "（" + materials.size() + " 个材质）| 默认: " + wholeText;
        graphics.drawString(font, font.plainSubstrByWidth(name, panel()), left(), 72, 0xdddddd);
        for (int i = page * rows(); i < Math.min((page + 1) * rows(), materials.size()); i++) {
            var material = materials.get(i);
            graphics.drawString(font, font.plainSubstrByWidth("#" + material.index() + " " + material.name(), panel() / 2 - 8),
                    left(), 98 + (i - page * rows()) * 24, 0xffffff);
        }
        graphics.drawString(font, font.plainSubstrByWidth(status, panel()), left(), height - 46, 0xaaaaaa);
    }

    @Override public void onClose() { Minecraft.getInstance().setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }

    private static final class MaterialFxPickerScreen extends Screen {
        private final MaterialEffectsScreen owner;
        private final MaterialEntryState material;
        private int page;

        MaterialFxPickerScreen(MaterialEffectsScreen owner, MaterialEntryState material) {
            super(Component.literal("#" + material.index() + " " + material.name()));
            this.owner = owner;
            this.material = material;
        }

        private int rows() { return Math.max(1, (height - 120) / 24); }

        @Override protected void init() {
            int panel = Math.min(500, width - 20), left = (width - panel) / 2, half = (panel - 4) / 2;
            addRenderableWidget(Button.builder(Component.literal("继承整模默认"), b -> choose(null)).bounds(left, 32, half, 20).build());
            addRenderableWidget(Button.builder(Component.literal("关闭这个材质的效果"), b -> choose("")).bounds(left + half + 4, 32, half, 20).build());

            var effects = new ArrayList<FxEffect>(StylePackImporter.builtinPresets());
            effects.addAll(owner.runtime.scan().effects());

            for (int i = page * rows(); i < Math.min((page + 1) * rows(), effects.size()); i++) {
                var effect = effects.get(i);
                String label = owner.effectLabel(effect.id());
                addRenderableWidget(Button.builder(Component.literal(font.plainSubstrByWidth(label, panel - 12)), b -> choose(effect.id()))
                        .bounds(left, 62 + (i - page * rows()) * 24, panel, 20)
                        .tooltip(Tooltip.create(Component.literal(effect.id() + "\n" + String.join("\n", effect.notes())))).build());
            }
            int cell = (panel - 8) / 3;
            addRenderableWidget(Button.builder(Component.literal("上一页"), b -> { page = Math.max(0, page - 1); rebuildWidgets(); }).bounds(left, height - 28, cell, 20).build());
            addRenderableWidget(Button.builder(Component.literal("下一页"), b -> { if ((page + 1) * rows() < effects.size()) page++; rebuildWidgets(); }).bounds(left + cell + 4, height - 28, cell, 20).build());
            addRenderableWidget(Button.builder(Component.literal("返回"), b -> onClose()).bounds(left + (cell + 4) * 2, height - 28, cell, 20).build());
        }

        private void choose(String effect) {
            owner.runtime.settings().bind(owner.placed, owner.context.modelName(), material.index(), material.name(), effect);
            owner.runtime.save();
            onClose();
        }

        @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            renderBackground(graphics);
            super.render(graphics, mouseX, mouseY, partialTick);
            graphics.drawCenteredString(font, font.plainSubstrByWidth(title.getString(), width - 20), width / 2, 12, 0xffffff);
        }

        @Override public void onClose() { Minecraft.getInstance().setScreen(owner); }
        @Override public boolean isPauseScreen() { return false; }
    }
}
