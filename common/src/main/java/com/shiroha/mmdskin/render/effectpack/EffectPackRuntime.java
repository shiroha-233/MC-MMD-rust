package com.shiroha.mmdskin.render.effectpack;

import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.render.port.IrisBackend;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.texture.runtime.TextureRepository;
import net.minecraft.client.Minecraft;
import org.apache.logging.log4j.LogManager;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** 仅在客户端渲染线程访问；磁盘扫描和纹理加载不进入逐材质的热路径。 */
public final class EffectPackRuntime {
    private static final IrisBackend IRIS = IrisBackend.current();
    private static final int MAX_TEXTURE_PIXELS = 128 * 1024 * 1024 / 4;
    private static final int MAX_TEXTURE_ENTRIES = 256;
    private static final Executor SCAN_WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "mmd-effect-pack-scanner");
        thread.setDaemon(true);
        return thread;
    });
    private static EffectPackRuntime instance;
    private final Path library;
    private final Path config;
    private final Executor scanWorker;
    private final Executor publishExecutor;
    private EffectPackSettings settings;
    private FxPackLibrary.Scan scan = new FxPackLibrary.Scan(List.of(), List.of());
    private Map<String, FxEffect> effects = Map.of();
    private final Map<String, Integer> textures = new LinkedHashMap<>();
    // 只缓存本轮资源加载得到的句柄。首次访问仍经 FxPaths 校验，重载后重新校验。
    private record TextureKey(Path root, String file) {}
    private record MaterialKey(String effectId, int selection, String model, int index, String name) {}
    private record PaperDollKey(String characters, String characterModel, List<MaterialEffectRule> rules,
                                boolean celDaylight, CelLook characterCel, CelLook dayCel, CelLook nightCel,
                                int toonSteps, float transitionSoftnessScale, float outlineWidthScale,
                                float rimIntensityScale, float exposureScale) {}
    private final Map<TextureKey, Integer> textureHandles = new java.util.HashMap<>();
    private final Map<MaterialKey, FxMaterialData> materialData = new java.util.HashMap<>();
    private final Map<FxProgram, String> variantKeyCache = new java.util.HashMap<>();
    private FxEffect cachedCurrent;
    private FxEffect cachedWorld;
    private List<MaterialEffectRule> cachedRules = List.of();
    private FxProgram cachedProgram = FxProgram.EMPTY;
    private int texturePixels;
    private final Map<String, String> problems = new LinkedHashMap<>();
    private FxEffect current;
    private CelLook celLook;
    private final CelDaylight daylight = new CelDaylight();
    private List<MaterialEffectRule> materialRules = List.of();
    private FxProgram program = FxProgram.EMPTY;
    private boolean worldScene;
    private String activeModel = "";
    private com.shiroha.mmdskin.config.ModelConfigData activeModelConfig;
    private boolean scanning;
    private Consumer<Boolean> pendingReload;

    private EffectPackRuntime() {
        this(PathConstants.getSkinRootDir().toPath().resolve("effectpacks"),
                PathConstants.getConfigRootPath().resolve("effectpacks.json"),
                SCAN_WORKER, Minecraft.getInstance()::execute);
    }

    EffectPackRuntime(Path library, Path config, Executor scanWorker, Executor publishExecutor) {
        this.library = library;
        this.config = config;
        this.scanWorker = scanWorker;
        this.publishExecutor = publishExecutor;
        try { settings = EffectPackSettings.load(config); }
        catch (Exception e) { settings = new EffectPackSettings(); problem("config", "配置读取失败: " + e.getMessage()); }
        reload();
    }

    public static EffectPackRuntime get() {
        if (instance == null) instance = new EffectPackRuntime();
        return instance;
    }
    public static EffectPackRuntime active() { return instance; }
    public Path library() { return library; }
    public Path config() { return config; }
    public EffectPackSettings settings() { return settings; }
    public FxPackLibrary.Scan scan() { return scan; }
    public List<String> problems() { return List.copyOf(problems.values()); }
    public FxEffect effect(String id) {
        if (id == null || id.isEmpty()) return null;
        FxEffect found = effects.get(id);
        return found != null ? found : StylePackImporter.builtin(id);
    }
    public CelLook celLook() { return celLook; }
    public boolean requiresToon() { return celLook != null || enabled(); }
    public boolean needsStyleOutline() {
        return program.hasStyleOutline()
                && (settings.styleOverrides == null || settings.styleOverrides.outlineWidthScale > 0.0f);
    }
    /** 只读预判指定场景是否会启用 Toon，不修改运行时作用域状态。 */
    public boolean willRequireToon(RenderScene scene, String model) {
        if (scene == null || scene.sceneType() == RenderScene.SceneType.ITEM || scene.isHeldItem() || scene.isVfxProp() || IRIS.isShadowPass()) {
            return false;
        }
        boolean placed = scene.isPlacedScene();
        boolean world = scene.isWorldScene();
        String selector = placed ? settings.sceneModel : settings.characterModel;
        boolean matches = EffectPackSettings.matches(selector, model);
        if (matches) {
            CelLook look = placed ? settings.sceneCel : daylight.character(settings);
            if (look != null) return true;
            FxEffect whole = effect(placed ? settings.scenes : settings.characters);
            if (world) whole = deduplicateWorld(whole);
            if (whole != null && whole.kind() != FxEffect.Kind.WORLD_GRAPH) return true;
        }
        for (var rule : settings.rules(placed, model)) {
            FxEffect bound = effect(rule.effect());
            if (world) bound = deduplicateWorld(bound);
            if (bound != null && bound.kind() != FxEffect.Kind.WORLD_GRAPH) return true;
        }
        return false;
    }
    public Object paperDollCacheKey(String model) {
        var ov = settings.styleOverrides;
        return new PaperDollKey(
                settings.characters,
                settings.characterModel,
                List.copyOf(settings.rules(false, model)),
                settings.celDaylight,
                settings.characterCel,
                settings.dayCel,
                settings.nightCel,
                ov == null ? 0 : ov.toonSteps,
                ov == null ? 1.0f : ov.transitionSoftnessScale,
                ov == null ? 1.0f : ov.outlineWidthScale,
                ov == null ? 1.0f : ov.rimIntensityScale,
                ov == null ? 1.0f : ov.exposureScale);
    }
    public FxEffect current() { return current; }
    public boolean enabled() { return program.enabled(); }
    public FxProgram program() { return program; }
    public boolean needsStyleFullDepth() {
        return program.hasStyleDepthRim() || needsStyleThroughHair();
    }
    public boolean needsStyleThroughHair() {
        if (!program.hasStylePack()) return false;
        if (activeModelConfig != null) {
            if ("off".equals(activeModelConfig.throughHairMode)) return false;
            if ("on".equals(activeModelConfig.throughHairMode) || activeModelConfig.throughHairAlphaOverride > 0.0f) return true;
        }
        return program.hasStyleThroughHair();
    }
    public boolean needsStyleHairDepth() {
        if (!program.hasStylePack()) return false;
        boolean bangs = program.hasStyleBangsShadow();
        if (activeModelConfig != null) {
            if ("on".equals(activeModelConfig.bangsShadowMode)) bangs = true;
            else if ("off".equals(activeModelConfig.bangsShadowMode)) bangs = false;
        }
        return bangs || needsStyleThroughHair();
    }
    public static void invalidateMaterialCacheIfActive() {
        if (instance != null) instance.materialData.clear();
    }
    public FxEffect materialEffect(int index, String name) {
        FxEffect selected = current;
        for (MaterialEffectRule rule : materialRules) if (rule.matches(index, name)) { selected = effect(rule.effect()); break; }
        if (selected != null && selected.kind() == FxEffect.Kind.WORLD_GRAPH) {
            problem("graph-model:" + selected.id(), "多 pass 渲染图只能用于世界画面: " + selected.name());
            return null;
        }
        return deduplicateWorld(selected);
    }
    private FxEffect deduplicateWorld(FxEffect effect) {
        return effect != null && effect.supportsWorld() && worldScene && world() != null && effect.id().equals(world().id()) ? null : effect;
    }
    public FxEffect world() {
        FxEffect result = effects.get(settings.world);
        return result != null && result.supportsWorld() ? result : null;
    }

    public void save() {
        try { settings.save(config); problems.remove("save"); problems.remove("config"); }
        catch (IOException e) { problem("save", "配置保存失败: " + e.getMessage()); }
    }

    public void reload() {
        reload(success -> { });
    }

    public void reload(Consumer<Boolean> completion) {
        if (scanning) {
            pendingReload = completion;
            return;
        }
        scanning = true;
        CompletableFuture.supplyAsync(() -> {
            try {
                return FxPackLibrary.scan(library);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }, scanWorker).whenCompleteAsync((result, error) -> {
            scanning = false;
            if (pendingReload != null) {
                var pending = pendingReload;
                pendingReload = null;
                reload(pending);
                return;
            }
            if (error == null) publish(result);
            else problem("scan", "效果库扫描失败: " + error.getCause());
            completion.accept(error == null);
        }, publishExecutor);
    }

    private void publish(FxPackLibrary.Scan result) {
        releaseTextures();
        FxSceneColor.release();
        WorldColorEffect.release();
        problems.keySet().removeIf(key -> !key.equals("config") && !key.equals("save"));
        scan = result;
        var next = new LinkedHashMap<String, FxEffect>();
        for (FxEffect preset : StylePackImporter.builtinPresets()) next.put(preset.id(), preset);
        for (FxEffect effect : scan.effects()) next.put(effect.id(), effect);
        effects = Map.copyOf(next);
        for (String id : new String[]{settings.characters, settings.scenes, settings.world})
            if (!id.isEmpty() && !effects.containsKey(id)) problem("missing:" + id, "所选效果未加载: " + id);
        java.util.stream.Stream.concat(settings.characterMaterials.values().stream(), settings.sceneMaterials.values().stream())
                .flatMap(List::stream).map(MaterialEffectRule::effect).filter(id -> !id.isEmpty() && !effects.containsKey(id))
                .forEach(id -> problem("missing:" + id, "材质绑定的效果未加载: " + id));
        FxEffect worldEffect = effect(settings.world);
        if (worldEffect != null && !worldEffect.supportsWorld()) problem("world-kind", "所选效果只有模型材质通道，无法作用于世界: " + worldEffect.name());
    }

    public Scope enter(RenderScene scene, String model) {
        Scope previous = new Scope(current, materialRules, program, worldScene, activeModel, activeModelConfig);
        current = null;
        celLook = null;
        materialRules = List.of();
        program = FxProgram.EMPTY;
        worldScene = scene != null && scene.isWorldScene();
        activeModel = model == null ? "" : model;
        if (scene != null && (scene.isVfxProp() || scene.isHeldItem() || scene.sceneType() == RenderScene.SceneType.ITEM)) {
            // Keep worldScene=true for world transparency & lighting, but never match character
            // rules or load ModelConfig for a prop's directory name (e.g. "props").
            activeModelConfig = null;
            return previous;
        }
        activeModelConfig = loadModelConfig(activeModel);
        if (scene != null && scene.sceneType() != RenderScene.SceneType.ITEM) {
            boolean placed = scene.isPlacedScene();
            String selector = placed ? settings.sceneModel : settings.characterModel;
            boolean matches = EffectPackSettings.matches(selector, model);
            if (matches) current = effect(placed ? settings.scenes : settings.characters);
            materialRules = settings.rules(placed, model);
            current = deduplicateWorld(current);
            if (!IRIS.isShadowPass()) {
                FxEffect activeWorld = worldScene ? world() : null;
                if (cachedCurrent == current && cachedWorld == activeWorld
                        && java.util.Objects.equals(cachedRules, materialRules)) {
                    program = cachedProgram;
                } else {
                    var active = new java.util.ArrayList<FxEffect>(1 + materialRules.size());
                    active.add(current);
                    for (var rule : materialRules) active.add(deduplicateWorld(effect(rule.effect())));
                    program = FxProgram.of(active);
                    cachedCurrent = current;
                    cachedWorld = activeWorld;
                    cachedRules = materialRules.isEmpty() ? List.of() : List.copyOf(materialRules);
                    cachedProgram = program;
                }
                if (matches) celLook = placed ? settings.sceneCel : daylight.character(settings);
            }
        }
        return previous;
    }

    private static com.shiroha.mmdskin.config.ModelConfigData loadModelConfig(String model) {
        if (model == null || model.isEmpty()) return null;
        try {
            return com.shiroha.mmdskin.config.ModelConfigManager.peekConfig(model);
        } catch (RuntimeException ignored) {
            // Headless unit tests may not initialize Minecraft game directories.
            return null;
        }
    }

    public boolean hasExternalAlpha() {
        if (current != null && current.channels().containsKey("ALPHA")) return true;
        return materialRules.stream().map(r -> effect(r.effect())).filter(java.util.Objects::nonNull)
                .anyMatch(e -> e.channels().containsKey("ALPHA"));
    }

    public final class Scope implements AutoCloseable {
        private final FxEffect previous;
        private final CelLook previousCel = celLook;
        private final List<MaterialEffectRule> previousRules;
        private final FxProgram previousProgram;
        private final boolean previousWorld;
        private final String previousModel;
        private final com.shiroha.mmdskin.config.ModelConfigData previousModelConfig;
        private Scope(FxEffect previous, List<MaterialEffectRule> rules, FxProgram program, boolean world,
                      String model, com.shiroha.mmdskin.config.ModelConfigData modelConfig) {
            this.previous = previous; previousRules = rules; previousProgram = program; previousWorld = world;
            previousModel = model; previousModelConfig = modelConfig;
        }
        @Override public void close() {
            current = previous; celLook = previousCel; materialRules = previousRules; program = previousProgram;
            worldScene = previousWorld; activeModel = previousModel; activeModelConfig = previousModelConfig;
        }
    }

    public String colorFunction() {
        return program.colorFunction();
    }
    public String variantKey() {
        if (!program.enabled()) return "";
        String cached = variantKeyCache.get(program);
        if (cached != null) return cached;
        if (variantKeyCache.size() >= 64) variantKeyCache.clear();
        String computed = program.key();
        variantKeyCache.put(program, computed);
        return computed;
    }

    public int texture(FxEffect effect, FxEffect.Channel channel) {
        return channel == null ? 0 : texture(effect, channel.file());
    }

    public int texture(FxEffect effect, String relativeFile) {
        if (effect == null || effect.root() == null || relativeFile == null || relativeFile.isBlank()) return 0;
        var key = new TextureKey(effect.root(), relativeFile);
        Integer cached = textureHandles.get(key);
        if (cached != null) return cached;
        int id = loadTexture(effect, relativeFile);
        if (textureHandles.size() < MAX_TEXTURE_ENTRIES * 4) textureHandles.put(key, id);
        return id;
    }

    private int loadTexture(FxEffect effect, String relativeFile) {
        String path;
        try {
            path = FxPaths.resolve(effect.root(), effect.root(), relativeFile).toString();
        } catch (IOException e) {
            problem("texture:" + relativeFile, "FX 贴图路径不合法: " + relativeFile);
            return 0;
        }
        Integer existing = textures.get(path);
        if (existing != null) return existing;
        if (textures.size() >= MAX_TEXTURE_ENTRIES) {
            problem("texture-budget", "FX 贴图数量超过 256 张");
            return 0;
        }
        var texture = TextureRepository.getEffectTexture(path, effect.id(),
                Math.min(4096 * 4096, MAX_TEXTURE_PIXELS - texturePixels));
        int id = texture == null ? 0 : texture.tex;
        if (id > 0) {
            TextureRepository.addRef(path);
            texturePixels += texture.width * texture.height;
        } else {
            problem("texture:" + path, "FX 贴图加载失败或超出预算: " + relativeFile);
        }
        textures.put(path, id);
        return id;
    }

    FxMaterialData captureMaterial(int index, String name) {
        FxEffect effect = materialEffect(index, name);
        if (effect == null) return FxMaterialData.NONE;
        int selection = program.selection(effect);
        // 只有 StylePack 按部位分类。Ray 的实时 morph、透明度仍由 DrawMaterialCache 每次求值。
        boolean classified = effect.kind() == FxEffect.Kind.STYLE_PACK;
        var key = new MaterialKey(effect.id(), selection, classified ? activeModel : "", classified ? index : -1, classified ? name : "");
        var cached = materialData.get(key);
        if (cached != null && cached.effect() == effect) return cached;
        var data = FxMaterialData.resolve(this, effect, selection, index, name, classified ? activeModelConfig : null);
        if (data != FxMaterialData.NONE && materialData.size() < 4096) materialData.put(key, data);
        return data;
    }

    public void problem(String key, String message) {
        if (!message.equals(problems.put(key, message))) LogManager.getLogger().warn("[MMD FX] {}", message);
        while (problems.size() > 32) problems.remove(problems.keySet().iterator().next());
    }
    private void releaseTextures() {
        textures.forEach((path, id) -> { if (id > 0) TextureRepository.release(path); });
        materialData.clear();
        variantKeyCache.clear();
        cachedCurrent = null;
        cachedWorld = null;
        cachedRules = List.of();
        cachedProgram = FxProgram.EMPTY;
        textureHandles.clear();
        textures.clear();
        texturePixels = 0;
    }

    public static void release() { if (instance != null) instance.releaseTextures(); FxSceneColor.release(); }
}
