package com.shiroha.mmdskin.model.runtime;

import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.asset.catalog.VfxPropAssetResolver;
import com.shiroha.mmdskin.model.port.ModelRepositoryExtensionPort;
import com.shiroha.mmdskin.model.port.ModelRuntimeAccessPort;
import com.shiroha.mmdskin.model.runtime.cache.ModelCache;
import com.shiroha.mmdskin.vfx.VfxManifest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class VfxModelRepositoryTest {
    @TempDir Path tempDir;

    private Object prevDefaultAnimDir;
    private Object prevCustomAnimDir;

    @BeforeEach
    void seedAnimationDirs() throws Exception {
        Field defField = AnimationLibrary.class.getDeclaredField("defaultAnimDir");
        defField.setAccessible(true);
        Field customField = AnimationLibrary.class.getDeclaredField("customAnimDir");
        customField.setAccessible(true);
        prevDefaultAnimDir = defField.get(null);
        prevCustomAnimDir = customField.get(null);
        defField.set(null, tempDir.toString());
        customField.set(null, tempDir.toString());
    }

    @AfterEach
    void restoreAnimationDirs() throws Exception {
        Field defField = AnimationLibrary.class.getDeclaredField("defaultAnimDir");
        defField.setAccessible(true);
        Field customField = AnimationLibrary.class.getDeclaredField("customAnimDir");
        customField.setAccessible(true);
        defField.set(null, prevDefaultAnimDir);
        customField.set(null, prevCustomAnimDir);
    }

    @Test void vfxPropRequestKeyUsesSlashSeparatorAndUniqueIdentities() {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        ModelRequestKey k1 = ModelRequestKey.vfxProp(1L, p1, 1L, "box", "actor", "props/gacha_box.pmx");
        ModelRequestKey k2 = ModelRequestKey.vfxProp(1L, p1, 1L, "box_b", "actor", "props/gacha_box.pmx");
        ModelRequestKey k3 = ModelRequestKey.vfxProp(1L, p2, 1L, "box", "actor", "props/gacha_box.pmx");
        ModelRequestKey k4 = ModelRequestKey.vfxProp(2L, p1, 1L, "box", "actor", "props/gacha_box.pmx");
        ModelRequestKey k5 = ModelRequestKey.vfxProp(1L, p1, 2L, "box", "actor", "props/gacha_box.pmx");

        assertEquals(ModelSubjectKind.VFX_PROP, k1.subjectKind());
        assertTrue(k1.isVfxProp());
        assertFalse(k1.isHeldItem());
        assertFalse(k1.subjectId().contains(":"), "subjectId must not contain ':'");
        assertTrue(k1.subjectId().contains("/"));
        assertTrue(k1.cacheKey().contains(":actor:pmx:props/gacha_box.pmx"));

        assertNotEquals(k1.cacheKey(), k2.cacheKey());
        assertNotEquals(k1.cacheKey(), k3.cacheKey());
        assertNotEquals(k1.cacheKey(), k4.cacheKey());
        assertNotEquals(k1.cacheKey(), k5.cacheKey());
    }

    @Test void loadedWorldModelCountExcludesVfxPropsInCacheAndExtensions() throws Exception {
        UUID uuid = UUID.randomUUID();
        ManagedModel playerModel = stubManagedModel(
                new ModelRequestKey(ModelSubjectKind.PLAYER, uuid.toString(), "actor"), 10L);
        ManagedModel prop1 = stubManagedModel(
                ModelRequestKey.vfxProp(1L, uuid, 1L, "box1", "actor", "props/box.pmx"), 11L);
        ManagedModel prop2 = stubManagedModel(
                ModelRequestKey.vfxProp(1L, uuid, 1L, "box2", "actor", "props/box.pmx"), 12L);
        ManagedModel extProp = stubManagedModel(
                ModelRequestKey.vfxProp(1L, uuid, 1L, "ext_box", "actor", "props/box.pmx"), 13L);

        ModelRepositoryExtensionPort ext = new ModelRepositoryExtensionPort() {
            @Override
            public Collection<ManagedModel> additionalLoadedModels() {
                return List.of(extProp);
            }
        };
        ModelRepository repo = new ModelRepository(noopAccessPort(), ext);
        var cacheField = ModelRepository.class.getDeclaredField("modelCache");
        cacheField.setAccessible(true);
        @SuppressWarnings("unchecked")
        ModelCache<ManagedModel> cache = (ModelCache<ManagedModel>) cacheField.get(repo);
        cache.put(playerModel.requestKey().cacheKey(), playerModel);
        cache.put(prop1.requestKey().cacheKey(), prop1);
        cache.put(prop2.requestKey().cacheKey(), prop2);

        assertEquals(1, repo.loadedWorldModelCount(), "VFX_PROP must never inflate loadedWorldModelCount");
        assertEquals(4, repo.loadedModels().size());
    }

    @Test void modelCacheClearAndRemoveMatchingDoNotDoubleDisposeOnReentrancy() {
        ModelCache<String> cache = new ModelCache<>("test");
        cache.put("a", "A");
        cache.put("b", "B");

        AtomicInteger disposeCountA = new AtomicInteger();
        AtomicInteger disposeCountB = new AtomicInteger();
        cache.clear(val -> {
            if ("A".equals(val)) {
                disposeCountA.incrementAndGet();
                // Re-entrant clear must see empty maps and NOT re-dispose A or B.
                cache.clear(other -> {
                    if ("A".equals(other)) disposeCountA.incrementAndGet();
                    if ("B".equals(other)) disposeCountB.incrementAndGet();
                });
            } else if ("B".equals(val)) {
                disposeCountB.incrementAndGet();
            }
        });
        assertEquals(1, disposeCountA.get());
        assertEquals(1, disposeCountB.get());
        assertEquals(0, cache.size());
        assertEquals(0, cache.pendingSize());

        cache.put("actor", "ACTOR");
        cache.put("prop", "PROP");
        AtomicInteger actorDisposes = new AtomicInteger();
        AtomicInteger propDisposes = new AtomicInteger();
        cache.removeMatching(k -> k.equals("actor") || k.equals("prop"), val -> {
            if ("ACTOR".equals(val)) {
                actorDisposes.incrementAndGet();
                // Re-entrant removal of sibling key must be a no-op because removeMatching snapped & removed first.
                cache.removeMatching(k -> k.equals("prop"), v -> propDisposes.incrementAndGet());
            } else if ("PROP".equals(val)) {
                propDisposes.incrementAndGet();
            }
        });
        assertEquals(1, actorDisposes.get());
        assertEquals(1, propDisposes.get());
    }

    @Test void compositeExtensionPreservesAllDelegatesIncludingMaidCallbacksEvenOnFailure() {
        ManagedModel maidModel = stubManagedModel(ModelRequestKey.maid(UUID.randomUUID(), "maid"), 99L);
        AtomicInteger maidDisposed = new AtomicInteger();
        AtomicInteger maidReloaded = new AtomicInteger();
        AtomicInteger vfxDisposed = new AtomicInteger();
        AtomicInteger vfxReloaded = new AtomicInteger();

        ModelRepositoryExtensionPort maidExt = new ModelRepositoryExtensionPort() {
            @Override
            public Collection<ManagedModel> additionalLoadedModels() {
                return List.of(maidModel);
            }

            @Override
            public void onManagedModelDisposed(ManagedModel model) {
                maidDisposed.incrementAndGet();
            }

            @Override
            public void onRepositoryReloadAll() {
                maidReloaded.incrementAndGet();
            }
        };
        ModelRepositoryExtensionPort throwingExt = new ModelRepositoryExtensionPort() {
            @Override
            public Collection<ManagedModel> additionalLoadedModels() {
                throw new RuntimeException("boom");
            }

            @Override
            public void onManagedModelDisposed(ManagedModel model) {
                throw new RuntimeException("boom");
            }

            @Override
            public void onRepositoryReloadAll() {
                throw new RuntimeException("boom");
            }
        };
        ModelRepositoryExtensionPort vfxExt = new ModelRepositoryExtensionPort() {
            @Override
            public void onManagedModelDisposed(ManagedModel model) {
                vfxDisposed.incrementAndGet();
            }

            @Override
            public void onRepositoryReloadAll() {
                vfxReloaded.incrementAndGet();
            }
        };

        CompositeModelRepositoryExtension composite =
                new CompositeModelRepositoryExtension(maidExt, throwingExt, vfxExt);
        assertEquals(List.of(maidModel), composite.additionalLoadedModels());
        composite.onManagedModelDisposed(maidModel);
        composite.onRepositoryReloadAll();

        assertEquals(1, maidDisposed.get());
        assertEquals(1, maidReloaded.get());
        assertEquals(1, vfxDisposed.get());
        assertEquals(1, vfxReloaded.get());
    }

    @Test void indirectTextureValidationBlocksTraversalSymlinksAndLightMapEscape() throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("actor"));
        Path outside = Files.createDirectories(tempDir.resolve("outside"));
        Files.writeString(outside.resolve("secret.png"), "secret");
        Path props = Files.createDirectories(root.resolve("props"));
        Path tex = Files.createDirectories(props.resolve("tex"));
        Files.writeString(tex.resolve("ok.png"), "ok");
        Path rootTex = Files.createDirectories(root.resolve("textures"));
        Files.writeString(rootTex.resolve("shared.png"), "ok");

        // Valid relative & backslash & parent-inside-root paths.
        assertTrue(VfxPropAssetResolver.validateIndirectTextures(
                root, props, List.of("tex\\ok.png", "..\\textures\\shared.png"), List.of()).valid());

        // Traversal escaping actor root.
        var esc = VfxPropAssetResolver.validateIndirectTextures(
                root, props, List.of("..\\..\\outside\\secret.png"), List.of());
        assertFalse(esc.valid());
        assertEquals(com.shiroha.mmdskin.vfx.VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT, esc.code());

        // Absolute external path returned by Rust loader.
        var abs = VfxPropAssetResolver.validateIndirectTextures(
                root, props, List.of(), List.of(outside.resolve("secret.png").toString()));
        assertFalse(abs.valid());

        // Symlinked texture or symlinked lightMap.png must be rejected before preload.
        Path linkedDir = props.resolve("linked");
        try {
            Files.createSymbolicLink(linkedDir, outside);
        } catch (java.io.IOException | UnsupportedOperationException unavailable) {
            Assumptions.assumeTrue(false, "Symlinks unavailable: " + unavailable);
        }
        var sym = VfxPropAssetResolver.validateIndirectTextures(
                root, props, List.of("linked/secret.png"), List.of());
        assertFalse(sym.valid());

        var lightLink = props.resolve("lightMap.png");
        Files.createSymbolicLink(lightLink, outside.resolve("secret.png"));
        var lightCheck = VfxPropAssetResolver.validateIndirectTextures(root, props, List.of(), List.of());
        assertFalse(lightCheck.valid());
    }

    @Test void managedModelRetainsAbsentDefaultAndCustomVfxMetadata() {
        ModelRequestKey key = new ModelRequestKey(ModelSubjectKind.PLAYER, "u", "actor");
        ModelInstance inst = stubModelInstance(7L, tempDir.toString());
        ManagedModel legacy = new ManagedModel(key, "actor", inst, new Properties(), ModelRenderProperties.DEFAULT);
        assertInstanceOf(VfxManifest.LoadResult.Absent.class, legacy.vfxManifestResult());
        assertNull(legacy.resolvedModelInfo());
        assertNull(legacy.resolvedActorRoot());

        ModelCatalogEntry entry = new ModelCatalogEntry("actor", tempDir.toString(),
                tempDir.resolve("model.pmx").toString(), "model.pmx", false, false, 123L);
        ManagedModel withMeta = new ManagedModel(key, "actor", inst, new Properties(), ModelRenderProperties.DEFAULT,
                entry, new VfxManifest.LoadResult.Rejected("vfx.json", List.of()), tempDir);
        assertSame(entry, withMeta.resolvedModelInfo());
        assertInstanceOf(VfxManifest.LoadResult.Rejected.class, withMeta.vfxManifestResult());
        assertEquals(tempDir, withMeta.resolvedActorRoot());
    }

    @Test void vfxPropVmdValidationEnforcesRootBoundaryAndExtension() throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("actor_vmd"));
        Path props = Files.createDirectories(root.resolve("props"));
        Files.writeString(props.resolve("open.vmd"), "vmd");

        assertInstanceOf(com.shiroha.mmdskin.vfx.VfxAssetResolver.AssetResult.Resolved.class,
                VfxPropAssetResolver.resolvePropVmd(root, "props/open.vmd"));
        assertInstanceOf(com.shiroha.mmdskin.vfx.VfxAssetResolver.AssetResult.Rejected.class,
                VfxPropAssetResolver.resolvePropVmd(root, "../open.vmd"));
        assertInstanceOf(com.shiroha.mmdskin.vfx.VfxAssetResolver.AssetResult.Rejected.class,
                VfxPropAssetResolver.resolvePropVmd(root, "props/open.VMD"));
    }

    @Test void modelRepositoryLoadsVfxPropWithoutCharacterConfigOrPreloadOnEscape() throws Exception {
        Path entityDir = Files.createDirectories(tempDir.resolve("EntityPlayer"));
        Path actorDir = Files.createDirectories(entityDir.resolve("TestActor"));
        Path outside = Files.createDirectories(tempDir.resolve("outside"));
        Files.writeString(actorDir.resolve("model.pmx"), "actor");
        Path props = Files.createDirectories(actorDir.resolve("props"));
        Files.writeString(props.resolve("box.pmx"), "box");
        Files.writeString(outside.resolve("evil.png"), "evil");

        var oldCacheField = ModelCatalogEntry.class.getDeclaredField("cache");
        oldCacheField.setAccessible(true);
        Object oldCache = oldCacheField.get(null);
        // Seed EntityPlayer catalog via ModelCatalogEntry reflection without touching real user dirs.
        ModelCatalogEntry actorEntry = new ModelCatalogEntry("TestActor", actorDir.toString(),
                actorDir.resolve("model.pmx").toString(), "model.pmx", false, false, 5L);
        var snapshotCtor = Class.forName(ModelCatalogEntry.class.getName() + "$CacheSnapshot")
                .getDeclaredConstructor(List.class, long.class);
        snapshotCtor.setAccessible(true);
        oldCacheField.set(null, snapshotCtor.newInstance(List.of(actorEntry), System.currentTimeMillis()));

        try {
            AtomicInteger preloads = new AtomicInteger();
            AtomicInteger deletes = new AtomicInteger();
            AtomicInteger vfxPoseConfigs = new AtomicInteger();
            AtomicInteger tailConfigs = new AtomicInteger();
            List<String> loadedPaths = new ArrayList<>();

            // Case 1: valid indirect texture -> succeeds, calls configureVfxPropPose, skips tail/idle/hide.
            ModelRuntimeAccessPort okPort = portForProp(
                    props.resolve("tex/ok.png").toString(), preloads, deletes, vfxPoseConfigs, tailConfigs, loadedPaths);
            Files.createDirectories(props.resolve("tex"));
            Files.writeString(props.resolve("tex/ok.png"), "ok");

            ModelRepository okRepo = new ModelRepository(okPort);
            ModelRequestKey propKey = ModelRequestKey.vfxProp(1L, UUID.randomUUID(), 1L, "box",
                    "TestActor", "props/box.pmx");
            assertNull(okRepo.acquire(propKey));
            ManagedModel loaded = waitForLoad(okRepo, propKey);
            assertNotNull(loaded);
            assertEquals(1, vfxPoseConfigs.get());
            assertEquals(0, tailConfigs.get());
            assertTrue(preloads.get() > 0);
            assertEquals(0, okRepo.loadedWorldModelCount());
            okRepo.reloadAll();

            // Case 2: indirect texture escapes actor root -> handle deleted immediately, ZERO preloads!
            preloads.set(0);
            deletes.set(0);
            ModelRuntimeAccessPort badPort = portForProp(
                    outside.resolve("evil.png").toString(), preloads, deletes, vfxPoseConfigs, tailConfigs, loadedPaths);
            ModelRepository badRepo = new ModelRepository(badPort);
            assertNull(badRepo.acquire(propKey));
            long deadline = System.currentTimeMillis() + 3000;
            while (badRepo.isPending(propKey) && System.currentTimeMillis() < deadline) {
                badRepo.acquire(propKey);
                Thread.sleep(10);
            }
            assertNull(badRepo.peek(propKey));
            assertEquals(0, preloads.get(), "Escaping indirect texture must be rejected before preloadTexture");
            assertEquals(1, deletes.get(), "Native handle must be deleted immediately on texture escape");
        } finally {
            oldCacheField.set(null, oldCache);
        }
    }

    private static ManagedModel waitForLoad(ModelRepository repo, ModelRequestKey key) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            ManagedModel m = repo.acquire(key);
            if (m != null) {
                return m;
            }
            Thread.sleep(10);
        }
        fail("Timed out waiting for model load: " + key);
        return null;
    }

    private static ModelRuntimeAccessPort portForProp(String texturePath,
                                                      AtomicInteger preloads,
                                                      AtomicInteger deletes,
                                                      AtomicInteger vfxPoseConfigs,
                                                      AtomicInteger tailConfigs,
                                                      List<String> loadedPaths) {
        return (ModelRuntimeAccessPort) Proxy.newProxyInstance(
                ModelRuntimeAccessPort.class.getClassLoader(),
                new Class<?>[]{ModelRuntimeAccessPort.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isRenderingShadows" -> false;
                    case "loadPmxModel" -> {
                        loadedPaths.add((String) args[0]);
                        yield 77L;
                    }
                    case "createModelFromHandle" -> stubModelInstance((Long) args[0], (String) args[1]);
                    case "getMaterialCount" -> 1;
                    case "getMaterialTexturePath" -> texturePath;
                    case "getMaterialSphereTextureMode" -> 0;
                    case "getMaterialSphereTexturePath" -> "";
                    case "preloadTexture" -> {
                        preloads.incrementAndGet();
                        yield null;
                    }
                    case "deleteModel" -> {
                        deletes.incrementAndGet();
                        yield null;
                    }
                    case "configureVfxPropPose" -> {
                        vfxPoseConfigs.incrementAndGet();
                        yield null;
                    }
                    case "setTailPhysicsOptions" -> {
                        tailConfigs.incrementAndGet();
                        yield null;
                    }
                    case "clearPreloadedTextures", "tickTextures" -> null;
                    default -> throw new AssertionError("Unexpected call on VFX_PROP port: " + method.getName());
                });
    }

    private static ManagedModel stubManagedModel(ModelRequestKey key, long handle) {
        return new ManagedModel(key, key.modelName(), stubModelInstance(handle, "/tmp/" + key.modelName()),
                new Properties(), ModelRenderProperties.DEFAULT);
    }

    private static ModelInstance stubModelInstance(long handle, String dir) {
        return (ModelInstance) Proxy.newProxyInstance(
                ModelInstance.class.getClassLoader(),
                new Class<?>[]{ModelInstance.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getModelHandle", "modelHandle" -> handle;
                    case "getModelDir", "modelDir" -> dir;
                    case "getModelName", "modelName" -> Path.of(dir).getFileName().toString();
                    case "dispose", "resetPhysics", "changeAnim", "transitionAnim" -> null;
                    case "setLayerBoneMask", "setLayerBoneExclude" -> false;
                    case "getRamUsage", "ramUsage", "getVramUsage", "vramUsage" -> 0L;
                    default -> null;
                });
    }

    private static ModelRuntimeAccessPort noopAccessPort() {
        return (ModelRuntimeAccessPort) Proxy.newProxyInstance(
                ModelRuntimeAccessPort.class.getClassLoader(),
                new Class<?>[]{ModelRuntimeAccessPort.class},
                (proxy, method, args) -> {
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class) return false;
                    if (rt == int.class) return 0;
                    if (rt == long.class) return 0L;
                    if (rt == String.class) return "";
                    return null;
                });
    }
}
