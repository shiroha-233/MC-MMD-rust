package com.shiroha.mmdskin.render.effectpack;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** 卡渲参数与 Blender 共用一份清单。只读数据，修改时生成新实例。 */
public final class CelLook {
    public record Control(String label, boolean color, float min, float max, float base) {}
    public record Preset(String id, String name, boolean scene, JsonObject values) {}
    private record Catalog(int version, Map<String, Control> controls, List<Preset> presets) {}
    private static final Gson GSON = new Gson();
    private static final Catalog CATALOG = catalog();
    private final int version;
    private final String preset;
    private final JsonObject values;

    private CelLook(String preset, JsonObject values) {
        this.version = 1;
        this.preset = preset;
        this.values = values;
    }

    private static Catalog catalog() {
        try (var input = CelLook.class.getResourceAsStream("/assets/mmdskin/cel_presets.json")) {
            if (input == null) throw new IOException("卡渲清单缺失");
            var result = GSON.fromJson(new InputStreamReader(input, StandardCharsets.UTF_8), Catalog.class);
            if (result.version != 1) throw new IOException("卡渲清单版本错误");
            return result;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static List<Preset> presets() { return CATALOG.presets; }
    public static Map<String, Control> controls() { return java.util.Collections.unmodifiableMap(CATALOG.controls); }
    public String id() { return preset; }
    public Preset definition() { return find(preset); }
    private static Preset find(String id) {
        return presets().stream().filter(p -> p.id.equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("未知卡渲预设"));
    }

    public static CelLook of(String id) {
        Preset def = find(id);
        JsonObject obj = new JsonObject();
        CATALOG.controls.forEach((k, c) -> {
            if (def.values.has(k)) obj.add(k, def.values.get(k).deepCopy());
            else if (c.color) {
                JsonArray rgb = new JsonArray();
                for (int i = 0; i < 3; i++) rgb.add(1f);
                obj.add(k, rgb);
            } else obj.addProperty(k, c.base);
        });
        return new CelLook(id, obj).validate();
    }

    public float value(String key) { return values.get(key).getAsFloat(); }
    public float component(String key, int i) { return values.getAsJsonArray(key).get(i).getAsFloat(); }

    public CelLook with(String key, int component, float value) {
        JsonObject copy = values.deepCopy();
        if (component < 0) copy.addProperty(key, value);
        else copy.getAsJsonArray(key).set(component, new com.google.gson.JsonPrimitive(value));
        return new CelLook(preset, copy).validate();
    }

    static CelLook blend(CelLook a, CelLook b, float t) {
        JsonObject out = new JsonObject();
        for (var entry : CATALOG.controls.entrySet()) {
            String key = entry.getKey();
            if (entry.getValue().color) {
                JsonArray rgb = new JsonArray();
                for (int i = 0; i < 3; i++) {
                    float start = a.component(key, i);
                    rgb.add(start + (b.component(key, i) - start) * t);
                }
                out.add(key, rgb);
            } else {
                float start = a.value(key), end = b.value(key);
                float v = switch (key) {
                    case "channel" -> t < .5f ? start : end;
                    case "rotation", "direction", "spin" ->
                            start + (float) Math.IEEEremainder(end - start, 2 * Math.PI) * t;
                    default -> start + (end - start) * t;
                };
                out.addProperty(key, v);
            }
        }
        return new CelLook(t < .5f ? a.id() : b.id(), out);
    }

    private static void check(JsonElement e, double min, double max) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("卡渲参数需要数字");
        double v = e.getAsDouble();
        if (!Double.isFinite(v) || v < min - 1e-6 || v > max + 1e-6)
            throw new IllegalArgumentException("卡渲参数超出范围");
    }

    private CelLook validate() {
        find(preset);
        if (version != 1 || values == null || !values.keySet().equals(CATALOG.controls.keySet()))
            throw new IllegalArgumentException("卡渲版本或参数列表不匹配");
        CATALOG.controls.forEach((k, c) -> {
            JsonElement e = values.get(k);
            if (c.color) {
                if (!e.isJsonArray() || e.getAsJsonArray().size() != 3)
                    throw new IllegalArgumentException("颜色需要 RGB 三个分量");
                for (var channel : e.getAsJsonArray()) check(channel, 0, 1);
            } else {
                check(e, c.min, c.max);
                if ("channel".equals(k) && e.getAsDouble() != Math.rint(e.getAsDouble()))
                    throw new IllegalArgumentException("高光通道需要整数");
            }
        });
        return this;
    }

    static CelLook validOrOff(CelLook look) {
        if (look == null) return null;
        try { return look.validate(); }
        catch (IllegalArgumentException e) { return null; }
    }

    public static CelLook read(Path path) throws IOException {
        if (!Files.isRegularFile(path) || !path.getFileName().toString().endsWith(".cel.json"))
            throw new IOException("请选择 .cel.json 文件");
        try (var input = Files.newInputStream(path)) {
            byte[] bytes = input.readNBytes(16385);
            if (bytes.length > 16384) throw new IOException("卡渲文件超过 16 KiB");
            JsonObject obj = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            check(obj.get("version"), 1, 1);
            if (!obj.has("preset") || !obj.get("preset").isJsonPrimitive() || !obj.getAsJsonPrimitive("preset").isString())
                throw new IllegalArgumentException("缺少卡渲预设名称");
            return new CelLook(obj.get("preset").getAsString(), obj.getAsJsonObject("values")).validate();
        } catch (RuntimeException e) {
            throw new IOException("无效卡渲文件", e);
        }
    }

    public Path exportTo(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path file = Files.createTempFile(directory, preset + "-", ".cel.json");
        return Files.writeString(file, GSON.toJson(this));
    }
}
