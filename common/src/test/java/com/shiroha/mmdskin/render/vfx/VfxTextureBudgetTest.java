package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.vfx.OwnerKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VfxTextureBudgetTest {
    private static final OwnerKey OWNER_A = new OwnerKey(1L, UUID.randomUUID(), 1L);
    private static final OwnerKey OWNER_B = new OwnerKey(1L, UUID.randomUUID(), 1L);

    @TempDir
    Path tempDir;

    @Test
    void pngHeaderReadsRealPngAndRejectsOversizedOrCorruptHeaders() throws IOException {
        BufferedImage image = new BufferedImage(7, 5, BufferedImage.TYPE_INT_ARGB);
        byte[] png = toPng(image);
        assertEquals(new VfxTexturePngHeader.Dimensions(7, 5), VfxTexturePngHeader.parse(png));

        byte[] truncated = new byte[23];
        System.arraycopy(png, 0, truncated, 0, 23);
        assertNull(VfxTexturePngHeader.parse(truncated));

        assertNull(VfxTexturePngHeader.parse(new byte[24]));

        byte[] tooWide = png.clone();
        writeInt(tooWide, 16, 4097);
        assertNull(VfxTexturePngHeader.parse(tooWide));

        byte[] zeroHeight = png.clone();
        writeInt(zeroHeight, 20, 0);
        assertNull(VfxTexturePngHeader.parse(zeroHeight));

        Path file = tempDir.resolve("mask.png");
        Files.write(file, png);
        assertEquals(new VfxTexturePngHeader.Dimensions(7, 5), VfxTexturePngHeader.read(file));
        assertNull(VfxTexturePngHeader.read(tempDir.resolve("missing.png")));
    }

    @Test
    void enforcesPackagePixelsAndGlobalBytesBeforeLoading() {
        Map<String, int[]> sizes = new HashMap<>();
        sizes.put("a.png", new int[]{200, 200});
        sizes.put("b.png", new int[]{150, 200});
        sizes.put("c.png", new int[]{100, 100});

        FakeBackend fake = new FakeBackend(sizes);
        VfxTextureBudget budget = budget(70_000L, 200_000L, 100, 100, 16, fake);

        int a = budget.resolve(OWNER_A, tempDir, "m", "a.png");
        assertTrue(a > 0);
        assertEquals(1, fake.loadCalls);

        assertEquals(0, budget.resolve(OWNER_A, tempDir, "m", "b.png"));
        assertEquals(1, fake.loadCalls, "Budget rejection must not decode or upload the texture");

        int c = budget.resolve(OWNER_A, tempDir, "m", "c.png");
        assertTrue(c > 0);
        assertEquals(2, fake.loadCalls);
        assertEquals(200_000L, budget.trackedGlobalBytes());
        assertEquals(50_000L, budget.trackedPackagePixels("pkg"));

        assertEquals(0, budget.resolve(OWNER_A, tempDir, "m", "b.png"));
        assertEquals(1, fake.inspectCallsFor("b.png"));
    }

    @Test
    void packagePixelBudgetRejectsBeforeDecode() {
        Map<String, int[]> sizes = new HashMap<>();
        sizes.put("a.png", new int[]{100, 100});
        FakeBackend fake = new FakeBackend(sizes);
        VfxTextureBudget budget = budget(12_000L, 10_000_000L, 100, 100, 16, fake);
        assertTrue(budget.resolve(OWNER_A, tempDir, "m", "a.png") > 0);

        fake.sizes.put("b.png", new int[]{100, 100});
        assertEquals(0, budget.resolve(OWNER_A, tempDir, "m", "b.png"));
        assertEquals(1, fake.loadCalls, "Package pixel budget must reject before texture decode");
        assertEquals(10_000L, budget.trackedPackagePixels("pkg"));
    }

    @Test
    void sharesOneRepositoryReferenceAcrossOwnersAndReleasesOnlyWhenUnused() {
        FakeBackend fake = new FakeBackend(Map.of("tex.png", new int[]{10, 10}));
        VfxTextureBudget budget = budget(1_000_000L, 1_000_000L, 100, 100, 16, fake);

        int first = budget.resolve(OWNER_A, tempDir, "m1", "tex.png");
        int second = budget.resolve(OWNER_B, tempDir, "m2", "tex.png");
        assertEquals(first, second);
        assertEquals(1, fake.loadCalls, "Shared file must only load once");
        assertEquals(Integer.valueOf(1), fake.refs.get(fake.absOf("tex.png")));

        budget.releaseOwner(OWNER_A);
        assertEquals(0, fake.releases.size(), "Still used by OWNER_B");
        assertEquals(400L, budget.trackedGlobalBytes());

        budget.releaseOwner(OWNER_B);
        assertEquals(1, fake.releases.size(), "Last owner release must drop repository ref");
        assertEquals(0L, budget.trackedGlobalBytes());
        assertEquals(0, budget.trackedDistinctCount());

        assertTrue(budget.resolve(OWNER_A, tempDir, "m1", "tex.png") > 0);
        assertEquals(Integer.valueOf(1), fake.refs.get(fake.absOf("tex.png")));
    }

    @Test
    void ownerReleaseKeepsTexturesSharedWithLegacyCallersAndClearReleasesEverythingOnce() {
        FakeBackend fake = new FakeBackend(Map.of("x.png", new int[]{8, 8}, "y.png", new int[]{8, 8}));
        VfxTextureBudget budget = budget(1_000_000L, 1_000_000L, 100, 100, 16, fake);

        budget.resolve(OWNER_A, tempDir, "m", "x.png");
        budget.resolveLegacy(tempDir, "m", "x.png");
        budget.resolve(OWNER_A, tempDir, "m", "y.png");
        assertEquals(2, fake.loadCalls);

        budget.releaseOwner(OWNER_A);
        assertEquals(List.of(fake.absOf("y.png")), fake.releases);
        assertEquals(1, budget.trackedDistinctCount());

        budget.releaseOwner(OWNER_A);
        assertEquals(1, fake.releases.size(), "releaseOwner must be idempotent");

        budget.clear();
        assertEquals(2, fake.releases.size());
        assertEquals(0L, budget.trackedGlobalBytes());
        budget.clear();
        assertEquals(2, fake.releases.size(), "clear must not double-release");
    }

    @Test
    void repeatedMissesAreCachedWithBoundedNegativeCacheAndBudgetFailuresRetryAfterFree() {
        Map<String, int[]> sizes = new HashMap<>();
        sizes.put("good.png", new int[]{100, 100});
        FakeBackend fake = new FakeBackend(sizes);
        VfxTextureBudget budget = budget(15_000L, 1_000_000L, 100, 100, 4, fake);

        for (int i = 0; i < 20; i++) {
            assertEquals(0, budget.resolve(OWNER_A, tempDir, "m", "missing.png"));
        }
        assertEquals(1, fake.inspectCalls, "Negative lookup must not repeat file checks");
        assertTrue(budget.negativeCacheSize() <= 4, "Negative cache must stay within its bound");

        assertEquals(0, budget.resolve(OWNER_A, tempDir, "m", "bad.pmx"));
        assertEquals(0, budget.resolve(OWNER_A, tempDir, "m", "bad.pmx"));
        assertEquals(1, fake.inspectCallsFor("bad.pmx"));

        assertTrue(budget.resolve(OWNER_A, tempDir, "m", "good.png") > 0);
        sizes.put("second.png", new int[]{100, 100});
        assertEquals(0, budget.resolve(OWNER_A, tempDir, "m", "second.png"));
        assertEquals(0, budget.resolve(OWNER_A, tempDir, "m", "second.png"));
        assertEquals(1, fake.inspectCallsFor("second.png"));

        budget.releaseOwner(OWNER_A);
        assertTrue(budget.resolve(OWNER_A, tempDir, "m", "second.png") > 0);
        assertEquals(2, fake.inspectCallsFor("second.png"));
    }

    @Test
    void distinctEntryCapsPreventUnboundedCacheGrowthEvenWithTinyTextures() {
        Map<String, int[]> sizes = new HashMap<>();
        for (int i = 0; i < 20; i++) {
            sizes.put("t" + i + ".png", new int[]{1, 1});
        }
        FakeBackend fake = new FakeBackend(sizes);
        VfxTextureBudget budget = budget(1_000_000L, 1_000_000L, 5, 100, 16, fake);
        for (int i = 0; i < 20; i++) {
            budget.resolve(OWNER_A, tempDir, "m", "t" + i + ".png");
        }
        assertEquals(5, budget.trackedDistinctCount());
        assertEquals(5, fake.loadCalls);

        VfxTextureBudget globalCapped = budget(1_000_000L, 1_000_000L, 100, 3, 16, fake);
        for (int i = 0; i < 20; i++) {
            globalCapped.resolve(OWNER_A, tempDir, "m", "t" + i + ".png");
        }
        assertEquals(3, globalCapped.trackedDistinctCount());
    }

    @Test
    void packagePixelBudgetDeduplicatesSharedFilesAndIsIndependentPerPackage() {
        Map<String, Path> rootByPath = new HashMap<>();
        rootByPath.put(tempDir.resolve("a").toString(), tempDir.resolve("a"));
        rootByPath.put(tempDir.resolve("b").toString(), tempDir.resolve("b"));
        List<String> loadedPaths = new ArrayList<>();
        List<String> released = new ArrayList<>();
        Map<String, Integer> inspectCounts = new HashMap<>();

        VfxTextureBudget budget = new VfxTextureBudget(
                16L, 1_000_000L, 10, 10, 16,
                (root, rel) -> {
                    inspectCounts.merge(root + ":" + rel, 1, Integer::sum);
                    String pkg = root.equals(tempDir.resolve("a")) ? "pkgA" : "pkgB";
                    String abs = root.resolve(rel).normalize().toString();
                    return new VfxTextureBudget.InspectedAsset(abs, pkg, 4, 4);
                },
                (abs, ctx, maxPx) -> {
                    loadedPaths.add(abs);
                    return new VfxTextureBudget.LoadedTexture(100 + loadedPaths.size(), 4, 4, 64L);
                },
                released::add);

        int idA1 = budget.resolve(OWNER_A, tempDir.resolve("a"), "m", "mask.png");
        int idA2 = budget.resolve(OWNER_B, tempDir.resolve("a"), "m", "mask.png");
        assertEquals(idA1, idA2);
        assertEquals(16L, budget.trackedPackagePixels("pkgA"));
        assertEquals(1, loadedPaths.size());

        int idB = budget.resolve(OWNER_A, tempDir.resolve("b"), "m", "mask.png");
        assertTrue(idB > 0);
        assertEquals(16L, budget.trackedPackagePixels("pkgB"));
        assertEquals(2, loadedPaths.size());

        budget.releaseOwner(OWNER_B);
        assertTrue(released.isEmpty(), "pkgA texture still owned by OWNER_A");
        budget.releaseOwner(OWNER_A);
        assertEquals(2, released.size(), "OWNER_A is the last owner of both pkgA and pkgB textures");
    }

    private static VfxTextureBudget budget(long pkgPixels, long globalBytes, int pkgEntries,
                                           int globalEntries, int negLimit, FakeBackend fake) {
        return new VfxTextureBudget(pkgPixels, globalBytes, pkgEntries, globalEntries, negLimit,
                fake, fake, fake);
    }

    @Test
    void publicResolverIsSafeWithoutGlContextAndRejectsTraversal() throws IOException {
        Path root = Files.createDirectories(tempDir.resolve("pkg"));
        Files.write(root.resolve("ok.png"), toPng(new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)));
        VfxTextureResolver.clear();
        try {
            assertEquals(0, VfxTextureResolver.resolve(OWNER_A, root, "model", "ok.png"));
            assertEquals(0, VfxTextureResolver.resolve(OWNER_A, root, "model", "../ok.png"));
            assertEquals(0, VfxTextureResolver.resolve(root, "model", "ok.png"));
            assertEquals(0, VfxTextureResolver.resolve(OWNER_A, root, "model", null));
            VfxTextureResolver.releaseOwner(OWNER_A);
        } finally {
            VfxTextureResolver.clear();
        }
    }

    private static byte[] toPng(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static void writeInt(byte[] data, int offset, int value) {
        data[offset] = (byte) (value >>> 24);
        data[offset + 1] = (byte) (value >>> 16);
        data[offset + 2] = (byte) (value >>> 8);
        data[offset + 3] = (byte) value;
    }

    private static final class FakeBackend implements
            VfxTextureBudget.AssetInspector, VfxTextureBudget.TextureLoader, VfxTextureBudget.TextureReleaser {
        final Map<String, int[]> sizes;
        final Map<String, Integer> refs = new HashMap<>();
        final Map<String, Integer> inspectCounts = new HashMap<>();
        final List<String> releases = new ArrayList<>();
        int loadCalls;
        int inspectCalls;
        int nextId = 1;

        FakeBackend(Map<String, int[]> sizes) {
            this.sizes = sizes;
        }

        String absOf(String rel) {
            return "fake:/" + rel;
        }

        int inspectCallsFor(String rel) {
            return inspectCounts.getOrDefault(rel, 0);
        }

        @Override
        public VfxTextureBudget.InspectedAsset inspect(Path actorRoot, String relativePath) {
            inspectCalls++;
            inspectCounts.merge(relativePath, 1, Integer::sum);
            int[] dim = sizes.get(relativePath);
            if (dim == null || !relativePath.endsWith(".png") || relativePath.contains("..")) {
                return null;
            }
            return new VfxTextureBudget.InspectedAsset(absOf(relativePath), "pkg", dim[0], dim[1]);
        }

        @Override
        public VfxTextureBudget.LoadedTexture load(String absPath, String context, int maxSingleTexturePixels) {
            loadCalls++;
            refs.merge(absPath, 1, Integer::sum);
            return new VfxTextureBudget.LoadedTexture(nextId++, 0, 0, 0L);
        }

        @Override
        public void release(String absPath) {
            releases.add(absPath);
            refs.computeIfPresent(absPath, (k, v) -> v > 1 ? v - 1 : null);
        }
    }
}
