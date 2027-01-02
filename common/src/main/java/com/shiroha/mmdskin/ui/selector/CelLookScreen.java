package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.render.effectpack.CelLook;
import com.shiroha.mmdskin.render.effectpack.EffectPackRuntime;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** 卡渲叠加在材质与 StylePack 之后，人物和摆放场景各自保留一套参数。 */
final class CelLookScreen extends Screen {
    private final Screen parent;
    private final EffectPackRuntime runtime = EffectPackRuntime.get();
    private boolean scene, night;
    private int tab;
    private String status = "只影响匹配的 MMD 模型，可与 StylePack 同时使用";
    private EditBox path;

    CelLookScreen(Screen parent) {
        super(Component.literal("卡渲预设"));
        this.parent = parent;
    }

    private CelLook active() {
        var s = runtime.settings();
        if (scene) return s.sceneCel;
        if (!s.celDaylight) return s.characterCel;
        return night ? s.nightCel : s.dayCel;
    }

    private void choose(CelLook look) {
        var s = runtime.settings();
        if (scene) s.sceneCel = look;
        else if (!s.celDaylight) s.characterCel = look;
        else if (night) s.nightCel = look;
        else s.dayCel = look;
    }

    private void select(CelLook look) {
        choose(look);
        status = look == null ? "已关闭当前目标的卡渲" : "已设置 " + look.definition().name();
        tab = 0;
        rebuildWidgets();
    }

    private Button button(String label, int x, int y, int w, Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(label), b -> action.run())
                .bounds(x, y, w, 18).build());
    }

    private void slot(String name, CelLook look, boolean placed, boolean dark, int x, int width) {
        boolean active = scene == placed && (scene || dark == night);
        String text = (active ? "▶ " : "") + name + " " + (look == null ? "关闭" : look.definition().name());
        button(font.plainSubstrByWidth(text, width - 6), x, 6, width, () -> {
            scene = placed;
            night = dark;
            tab = 0;
            status = text + (scene ? " · 只影响摆放场景" : " · 叠加在角色风格之上");
            rebuildWidgets();
        }).setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(text)));
    }

    private void toggleDaylight() {
        var s = runtime.settings();
        s.setCelDaylight(!s.celDaylight);
        scene = night = false;
        tab = 0;
        status = s.celDaylight ? "随世界时间渐变，固定时间维度沿用手动角色预设" : "已恢复手动角色预设";
        rebuildWidgets();
    }

    @Override protected void init() {
        int w = Math.min(440, width - 16), x = (width - w) / 2;
        int col = (w - 4) / 2, third = (w - 8) / 3;
        var s = runtime.settings();
        int slots = s.celDaylight ? 3 : 2;
        int step = (w - 76) / slots;
        slot(s.celDaylight ? "白天" : "角色", s.celDaylight ? s.dayCel : s.characterCel, false, false, x, step - 3);
        if (s.celDaylight) slot("夜晚", s.nightCel, false, true, x + step, step - 3);
        slot("场景", s.sceneCel, true, false, x + (slots - 1) * step, step - 3);
        button("昼夜试验 " + (s.celDaylight ? "开" : "关"), x + w - 76, 6, 76, this::toggleDaylight);
        String[] tabs = {"卡渲预设", "颜色与阴影", "高光与边缘"};
        for (int t = 0; t < tabs.length; t++) {
            int page = t;
            button((tab == t ? "● " : "") + tabs[t], x + (third + 4) * t, 28, third,
                    () -> { tab = page; rebuildWidgets(); }).active = t == 0 || active() != null;
        }
        if (tab == 0) {
            int i = 0;
            for (var preset : CelLook.presets()) {
                if (preset.scene() != scene) continue;
                boolean selected = active() != null && active().id().equals(preset.id());
                button((selected ? "✓ " : "") + preset.name(), x + (i % 2) * (col + 4), 52 + (i / 2) * 20,
                        col, () -> select(CelLook.of(preset.id())));
                i++;
            }
            String previous = path == null ? "" : path.getValue();
            int y = height - 68;
            path = new EditBox(font, x, y, w - 104, 18, Component.literal("卡渲文件路径"));
            path.setMaxLength(1024);
            path.setHint(Component.literal("粘贴 Blender 导出的 .cel.json 路径"));
            path.setValue(previous);
            addRenderableWidget(path);
            button("读取", x + w - 100, y, 48, this::read);
            button("导出", x + w - 48, y, 48, this::write).active = active() != null;
        } else {
            int i = 0;
            boolean lighting = false;
            for (var entry : CelLook.controls().entrySet()) {
                String key = entry.getKey();
                if (key.equals("channel")) lighting = true;
                if (lighting != (tab == 2)) continue;
                var c = entry.getValue();
                for (int rgb = c.color() ? 0 : -1; rgb < (c.color() ? 3 : 0); rgb++) {
                    int component = rgb;
                    float min = c.color() ? 0 : c.min(), max = c.color() ? 1 : c.max();
                    float current = c.color() ? active().component(key, rgb) : active().value(key);
                    String name = c.label() + (rgb < 0 ? "" : " " + "RGB".charAt(rgb));
                    addRenderableWidget(new AbstractSliderButton(x + (i % 2) * (col + 4), 52 + (i / 2) * 20,
                            col, 18, sliderText(name, key, current), (current - min) / (max - min)) {
                        private float actual() {
                            float result = min + (float) value * (max - min);
                            return key.equals("channel") ? Math.round(result) : result;
                        }
                        @Override protected void updateMessage() { setMessage(sliderText(name, key, actual())); }
                        @Override protected void applyValue() { choose(active().with(key, component, actual())); }
                    });
                    i++;
                }
            }
        }
        int bottom = height - 26;
        if (s.celDaylight && !scene) {
            button("退出昼夜试验", x, bottom, third, this::toggleDaylight);
        } else {
            button("关闭当前卡渲", x, bottom, third, () -> select(null)).active = active() != null;
        }
        button("恢复预设参数", x + third + 4, bottom, third, () -> select(CelLook.of(active().id())))
                .active = active() != null;
        button("保存并返回", x + (third + 4) * 2, bottom, third, this::onClose);
    }

    private static Component sliderText(String label, String key, float value) {
        String text = key.equals("channel") ? new String[]{"全部", "R", "G", "B"}[Math.round(value)]
                : String.format(Locale.ROOT, "%.2f", value);
        return Component.literal(label + "  " + text);
    }

    private void read() {
        try {
            String file = path.getValue().trim();
            if (file.length() >= 2 && file.startsWith("\"") && file.endsWith("\""))
                file = file.substring(1, file.length() - 1);
            select(CelLook.read(Path.of(file)));
        } catch (IOException | IllegalArgumentException e) {
            status = "读取失败  " + e.getMessage();
        }
    }

    private void write() {
        try {
            Path file = active().exportTo(runtime.config().resolveSibling("cel-looks"));
            path.setValue(file.toAbsolutePath().toString());
            status = "已导出，选中路径可复制到 Blender";
        } catch (IOException e) {
            status = "导出失败  " + e.getMessage();
        }
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float tick) {
        super.render(graphics, mouseX, mouseY, tick);
        graphics.drawCenteredString(font, font.plainSubstrByWidth(status, width - 20), width / 2, height - 42, 0xa8d9ff);
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void onClose() {
        runtime.save();
        minecraft.setScreen(parent);
    }
}
