package com.shiroha.mmdskin.render.effectpack;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 与 Minecraft 版本解耦的 StylePack 配置界面 ViewModel/控制器。
 * 支持切换内置 ZZZ/HSR/Genshin/MMD 预设、导入外部风格包、预览材质部位匹配及保存全局覆盖参数。
 */
public final class StylePackScreenModel {
    public record PresetOption(String id, String displayName, String family, boolean builtin) { }

    public record MaterialMatchPreview(
            int index,
            String materialName,
            String matchedCategory,
            String matchedSource,
            float effectiveOutlineWidthPx,
            float effectiveRimIntensity,
            int effectiveToonSteps
    ) { }

    public record ImportResult(boolean success, String selectedId, String message, List<FxPackLibrary.Failure> failures) { }

    private static final List<PresetOption> BUILTIN_OPTIONS = List.of(
            new PresetOption("", "关闭 (原版 Toon)", "none", true),
            new PresetOption("builtin:zzz", "绝区零风格 (ZZZ Urban)", "zzz", true),
            new PresetOption("builtin:hsr", "崩坏：星穹铁道风格 (HSR)", "hsr", true),
            new PresetOption("builtin:genshin", "原神风格 (Genshin)", "genshin", true),
            new PresetOption("builtin:mmd", "传统 MMD 风格 (Classic)", "mmd_classic", true)
    );

    public static final List<String> DEFAULT_PREVIEW_MATERIALS = List.of(
            "顔 (Face)", "瞳 (Eye)", "前髪 (Hair)", "肌 (Skin)", "上着 (Cloth)", "金属装飾 (Metal)"
    );

    private final Path library;
    private final Path configPath;
    private final EffectPackSettings settings;
    private final Runnable saveAction;
    private final Runnable reloadAction;
    private FxPackLibrary.Scan scan;
    private final Map<String, FxEffect> styleEffects = new LinkedHashMap<>();
    private String statusMessage = "";

    public StylePackScreenModel(Path library, Path configPath, EffectPackSettings settings,
                                FxPackLibrary.Scan scan, Runnable saveAction, Runnable reloadAction) {
        this.library = Objects.requireNonNull(library, "library");
        this.configPath = configPath;
        this.settings = settings != null ? settings : new EffectPackSettings();
        if (this.settings.styleOverrides == null) this.settings.styleOverrides = new EffectPackSettings.StyleOverrides();
        this.saveAction = saveAction;
        this.reloadAction = reloadAction;
        refreshFromScan(scan != null ? scan : new FxPackLibrary.Scan(List.of(), List.of()));
    }

    public void refreshFromScan(FxPackLibrary.Scan nextScan) {
        this.scan = nextScan;
        styleEffects.clear();
        for (FxEffect preset : StylePackImporter.builtinPresets()) {
            styleEffects.put(preset.id(), preset);
        }
        for (FxEffect effect : nextScan.effects()) {
            if (effect.kind() == FxEffect.Kind.STYLE_PACK) {
                styleEffects.put(effect.id(), effect);
            }
        }
    }

    public List<PresetOption> builtinOptions() {
        return BUILTIN_OPTIONS;
    }

    public List<PresetOption> externalOptions() {
        var list = new ArrayList<PresetOption>();
        for (FxEffect effect : styleEffects.values()) {
            if (!effect.id().startsWith("builtin:")) {
                String family = effect.stylePack() != null ? effect.stylePack().presetFamily() : "custom";
                list.add(new PresetOption(effect.id(), effect.name(), family, false));
            }
        }
        return List.copyOf(list);
    }

    public List<PresetOption> allOptions() {
        var all = new ArrayList<PresetOption>(BUILTIN_OPTIONS);
        all.addAll(externalOptions());
        return List.copyOf(all);
    }

    public String selectedId() {
        return settings.characters == null ? "" : settings.characters;
    }

    public void selectPreset(String presetId) {
        String id = presetId == null ? "" : presetId.trim();
        settings.characters = id;
        if (id.isEmpty()) {
            statusMessage = "已关闭 StylePack，恢复原版 Toon 着色";
        } else {
            FxEffect effect = activeEffect();
            statusMessage = effect != null ? "已选择风格包: " + effect.name() : "所选风格包未加载: " + id;
        }
    }

    public FxEffect activeEffect() {
        String id = selectedId();
        if (id.isEmpty()) return null;
        FxEffect effect = styleEffects.get(id);
        return effect != null ? effect : StylePackImporter.builtin(id);
    }

    public FxEffect.StylePackData activeStyleData() {
        FxEffect effect = activeEffect();
        return effect != null ? effect.stylePack() : null;
    }

    public ImportResult importExternalPack(Path source) {
        if (source == null) {
            statusMessage = "请先输入外部 StylePack 路径";
            return new ImportResult(false, selectedId(), statusMessage, List.of());
        }
        try {
            Path destination = FxPackLibrary.importPack(source, library);
            FxPackLibrary.Scan nextScan = FxPackLibrary.scan(library);
            refreshFromScan(nextScan);
            String prefix = destination.getFileName() + "/";
            FxEffect importedStyle = nextScan.effects().stream()
                    .filter(e -> e.kind() == FxEffect.Kind.STYLE_PACK && e.id().startsWith(prefix))
                    .findFirst().orElse(null);
            List<FxPackLibrary.Failure> packFailures = nextScan.failures().stream()
                    .filter(f -> f.file().startsWith(prefix)).toList();
            if (importedStyle != null) {
                selectPreset(importedStyle.id());
                statusMessage = "成功导入 StylePack: " + importedStyle.name();
                return new ImportResult(true, importedStyle.id(), statusMessage, packFailures);
            }
            statusMessage = packFailures.isEmpty()
                    ? "导入完成，但目录中未发现有效 .stylepack.json"
                    : "导入失败: " + packFailures.get(0).reason();
            return new ImportResult(false, selectedId(), statusMessage, packFailures);
        } catch (IOException | RuntimeException e) {
            statusMessage = "导入失败: " + e.getMessage();
            return new ImportResult(false, selectedId(), statusMessage, List.of());
        }
    }

    public void reloadLibrary() {
        try {
            refreshFromScan(FxPackLibrary.scan(library));
            if (reloadAction != null) reloadAction.run();
            statusMessage = "已刷新风格包列表 (" + externalOptions().size() + " 个外部包)";
        } catch (IOException e) {
            statusMessage = "刷新风格包失败: " + e.getMessage();
        }
    }

    public List<MaterialMatchPreview> previewMaterialMatches(List<String> materialNames) {
        List<String> names = (materialNames == null || materialNames.isEmpty()) ? DEFAULT_PREVIEW_MATERIALS : materialNames;
        FxEffect.StylePackData data = activeStyleData();
        EffectPackSettings.StyleOverrides ov = settings.styleOverrides;
        var previews = new ArrayList<MaterialMatchPreview>(names.size());
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i) == null ? "" : names.get(i);
            if (data == null) {
                String cat = FxEffect.StylePackData.classifyCategory(name);
                previews.add(new MaterialMatchPreview(i, name, cat, "vanilla", 1.4f * ov.outlineWidthScale, 0.0f,
                        ov.toonSteps > 0 ? ov.toonSteps : 2));
                continue;
            }
            FxEffect.StylePackData.ResolvedMaterial resolved = data.resolveMaterial(i, name);
            String source = resolveMatchSource(data, i, name, resolved.category());
            int steps = ov.toonSteps > 0 ? ov.toonSteps : resolved.toonSteps();
            float outlineW = resolved.outlineEnabled() ? resolved.outlineWidthPx() * ov.outlineWidthScale : 0.0f;
            float rim = resolved.rimIntensity() * ov.rimIntensityScale;
            previews.add(new MaterialMatchPreview(i, name, resolved.category(), source, outlineW, rim, steps));
        }
        return List.copyOf(previews);
    }

    private static String resolveMatchSource(FxEffect.StylePackData data, int idx, String name, String category) {
        for (FxEffect.StylePackData.BindingRule rule : data.bindings()) {
            if (rule.matches(idx, name) && data.profiles().containsKey(rule.profile())) {
                return "binding:" + rule.profile();
            }
        }
        return data.profiles().containsKey(category) ? "profile:" + category : "fallback";
    }

    public void bindMaterialStyle(String modelName, int index, String materialName, String effectId) {
        settings.bind(false, modelName, index, materialName, effectId);
        statusMessage = effectId == null ? "已恢复材质默认风格: " + materialName : "已覆盖材质风格: " + materialName;
    }

    public int toonStepsOverride() { return settings.styleOverrides.toonSteps; }
    public void setToonStepsOverride(int steps) {
        settings.styleOverrides.toonSteps = steps <= 0 ? 0 : Math.max(2, Math.min(5, steps));
        settings.styleOverrides.sanitize();
    }

    public float transitionSoftnessScale() { return settings.styleOverrides.transitionSoftnessScale; }
    public void setTransitionSoftnessScale(float scale) {
        settings.styleOverrides.transitionSoftnessScale = scale;
        settings.styleOverrides.sanitize();
    }

    public float outlineWidthScale() { return settings.styleOverrides.outlineWidthScale; }
    public void setOutlineWidthScale(float scale) {
        settings.styleOverrides.outlineWidthScale = scale;
        settings.styleOverrides.sanitize();
    }

    public float rimIntensityScale() { return settings.styleOverrides.rimIntensityScale; }
    public void setRimIntensityScale(float scale) {
        settings.styleOverrides.rimIntensityScale = scale;
        settings.styleOverrides.sanitize();
    }

    public float exposureScale() { return settings.styleOverrides.exposureScale; }
    public void setExposureScale(float scale) {
        settings.styleOverrides.exposureScale = scale;
        settings.styleOverrides.sanitize();
    }

    public void resetOverrides() {
        settings.styleOverrides = new EffectPackSettings.StyleOverrides();
        statusMessage = "已重置风格覆盖参数";
    }

    public void save() throws IOException {
        settings.styleOverrides.sanitize();
        if (saveAction != null) {
            saveAction.run();
        } else if (configPath != null) {
            settings.save(configPath);
        }
        if (reloadAction != null) reloadAction.run();
        statusMessage = "已保存 StylePack 配置";
    }

    public EffectPackSettings settings() { return settings; }
    public String statusMessage() { return statusMessage; }
    public List<FxPackLibrary.Failure> scanFailures() { return scan.failures(); }
}
