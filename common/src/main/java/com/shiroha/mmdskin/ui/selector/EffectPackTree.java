package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.render.effectpack.FxEffect;
import com.shiroha.mmdskin.render.effectpack.FxPackLibrary;
import com.shiroha.mmdskin.render.effectpack.StylePackImporter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** 内置和外部共用树视图。分组键与磁盘目录分开，保留效果原始 ID。 */
final class EffectPackTree {
    static final String BUILTIN = "builtin:";
    static final String EXTERNAL = "external:";

    record Row(String path, String label, int depth, boolean directory, FxEffect effect, String failure) {
        String text(Set<String> expanded) {
            String icon = directory ? (expanded.contains(path) ? "▼ " : "▶ ") : failure == null ? "" : "! ";
            return icon + label;
        }
    }

    static List<Row> rows(FxPackLibrary.Scan scan, Set<String> expanded) {
        var result = new ArrayList<Row>();
        result.add(new Row(BUILTIN, "内置", 0, true, null, null));
        if (expanded.contains(BUILTIN)) {
            for (var effect : StylePackImporter.builtinPresets()) {
                String title = switch (effect.stylePack().presetFamily()) {
                    case "zzz" -> "ZZZ";
                    case "hsr" -> "HSR";
                    case "genshin" -> "原神";
                    default -> "MMD";
                };
                result.add(new Row(effect.id(), title, 1, false, effect, null));
            }
        }
        result.add(new Row(EXTERNAL, "外部渲染包", 0, true, null, null));
        if (expanded.contains(EXTERNAL)) {
            var entries = new TreeMap<String, Row>();
            for (var effect : scan.effects()) add(entries, expanded, effect.id(), effect, null);
            for (var failure : scan.failures()) add(entries, expanded, failure.file(), null, failure.reason());
            result.addAll(entries.values());
        }
        return result;
    }

    private static void add(Map<String, Row> rows, Set<String> expanded, String path, FxEffect effect, String error) {
        int depth = 1, start = 0;
        for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', start)) {
            String folder = path.substring(0, slash);
            rows.putIfAbsent(folder + "/", new Row(folder, path.substring(start, slash), depth++, true, null, null));
            if (!expanded.contains(folder)) return;
            start = slash + 1;
        }
        rows.put(path, new Row(path, path.substring(start), depth, false, effect, error));
    }
}
