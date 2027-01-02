package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.vfx.OwnerKey;
import com.shiroha.mmdskin.vfx.VfxLimits;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java bounded VFX texture cache, budget accountant and owner lifecycle tracker.
 * Holds one TextureRepository reference per distinct resolved file and releases it once
 * when the last owning generation (or legacy caller) leaves. No GL work happens here.
 */
final class VfxTextureBudget {
    static final int MAX_DISTINCT_PER_PACKAGE = 512;
    static final int MAX_DISTINCT_GLOBAL = 4096;
    static final int MAX_NEGATIVE_ENTRIES = 2048;
    static final int MAX_SINGLE_TEXTURE_PIXELS = VfxLimits.MAX_TEXTURE_DIM * VfxLimits.MAX_TEXTURE_DIM;

    @FunctionalInterface
    interface AssetInspector {
        InspectedAsset inspect(Path actorRoot, String relativePath);
    }

    /** Acquires exactly one repository reference on success; returns null when load failed. */
    @FunctionalInterface
    interface TextureLoader {
        LoadedTexture load(String absPath, String context, int maxSingleTexturePixels);
    }

    @FunctionalInterface
    interface TextureReleaser {
        void release(String absPath);
    }

    record InspectedAsset(String absPath, String packageKey, int width, int height) { }

    record LoadedTexture(int textureId, int width, int height, long vramBytes) { }

    private record RequestKey(String rootKey, String relativePath) { }

    private static final class SharedEntry {
        final String absPath;
        final String packageKey;
        final int textureId;
        final long pixels;
        final long vramBytes;
        final Set<OwnerKey> owners = new HashSet<>();
        final Set<RequestKey> requestKeys = new HashSet<>();
        boolean legacyHeld;

        SharedEntry(String absPath, String packageKey, int textureId, long pixels, long vramBytes) {
            this.absPath = absPath;
            this.packageKey = packageKey;
            this.textureId = textureId;
            this.pixels = pixels;
            this.vramBytes = vramBytes;
        }
    }

    private static final class PackageUsage {
        long pixels;
        int count;
    }

    private final long maxPackagePixels;
    private final long maxGlobalBytes;
    private final int maxPackageEntries;
    private final int maxGlobalEntries;
    private final int maxNegativeEntries;
    private final AssetInspector inspector;
    private final TextureLoader loader;
    private final TextureReleaser releaser;

    private final Map<String, SharedEntry> entries = new HashMap<>();
    private final Map<String, PackageUsage> packageUsage = new HashMap<>();
    private final Map<OwnerKey, Set<String>> ownerAbsPaths = new HashMap<>();
    private final Map<RequestKey, String> requestToAbsPath = new HashMap<>();
    private final Map<RequestKey, Boolean> negativeCache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<RequestKey, Boolean> eldest) {
            return size() > maxNegativeEntries;
        }
    };
    private long globalVramBytes;

    VfxTextureBudget(long maxPackagePixels, long maxGlobalBytes, int maxPackageEntries,
                     int maxGlobalEntries, int maxNegativeEntries,
                     AssetInspector inspector, TextureLoader loader, TextureReleaser releaser) {
        this.maxPackagePixels = maxPackagePixels;
        this.maxGlobalBytes = maxGlobalBytes;
        this.maxPackageEntries = maxPackageEntries;
        this.maxGlobalEntries = maxGlobalEntries;
        this.maxNegativeEntries = maxNegativeEntries;
        this.inspector = inspector;
        this.loader = loader;
        this.releaser = releaser;
    }

    int resolve(OwnerKey owner, Path actorRoot, String ownerModelName, String relativePath) {
        if (owner == null) {
            return resolveLegacy(actorRoot, ownerModelName, relativePath);
        }
        return resolveInternal(owner, false, actorRoot, ownerModelName, relativePath);
    }

    int resolveLegacy(Path actorRoot, String ownerModelName, String relativePath) {
        return resolveInternal(null, true, actorRoot, ownerModelName, relativePath);
    }

    private synchronized int resolveInternal(OwnerKey owner, boolean legacy,
                                             Path actorRoot, String ownerModelName, String relativePath) {
        if (actorRoot == null || relativePath == null || relativePath.isBlank()) {
            return 0;
        }
        RequestKey requestKey;
        try {
            requestKey = new RequestKey(actorRoot.toAbsolutePath().normalize().toString(), relativePath);
        } catch (RuntimeException e) {
            return 0;
        }

        String knownAbsPath = requestToAbsPath.get(requestKey);
        if (knownAbsPath != null) {
            SharedEntry existing = entries.get(knownAbsPath);
            if (existing != null) {
                attach(existing, owner, legacy, requestKey);
                return existing.textureId;
            }
            requestToAbsPath.remove(requestKey);
        }
        if (negativeCache.get(requestKey) != null) {
            return 0;
        }

        InspectedAsset inspected;
        try {
            inspected = inspector.inspect(actorRoot, relativePath);
        } catch (RuntimeException e) {
            inspected = null;
        }
        if (inspected == null || inspected.absPath() == null || inspected.packageKey() == null
                || inspected.width() <= 0 || inspected.height() <= 0
                || inspected.width() > VfxLimits.MAX_TEXTURE_DIM || inspected.height() > VfxLimits.MAX_TEXTURE_DIM) {
            rememberNegative(requestKey);
            return 0;
        }

        SharedEntry aliased = entries.get(inspected.absPath());
        if (aliased != null) {
            attach(aliased, owner, legacy, requestKey);
            return aliased.textureId;
        }

        long pixels;
        long estimatedBytes;
        try {
            pixels = Math.multiplyExact((long) inspected.width(), (long) inspected.height());
            estimatedBytes = Math.multiplyExact(pixels, 4L);
        } catch (ArithmeticException e) {
            rememberNegative(requestKey);
            return 0;
        }
        PackageUsage usage = packageUsage.get(inspected.packageKey());
        long usedPackagePixels = usage == null ? 0L : usage.pixels;
        int usedPackageCount = usage == null ? 0 : usage.count;
        if (!fitsBudget(usedPackagePixels, usedPackageCount, pixels, estimatedBytes)) {
            rememberNegative(requestKey);
            return 0;
        }

        LoadedTexture loaded;
        try {
            String context = "vfx:" + (ownerModelName == null ? "" : ownerModelName);
            loaded = loader.load(inspected.absPath(), context, MAX_SINGLE_TEXTURE_PIXELS);
        } catch (RuntimeException e) {
            loaded = null;
        }
        if (loaded == null || loaded.textureId() <= 0) {
            rememberNegative(requestKey);
            return 0;
        }

        int actualWidth = loaded.width() > 0 ? loaded.width() : inspected.width();
        int actualHeight = loaded.height() > 0 ? loaded.height() : inspected.height();
        long actualPixels = (long) actualWidth * (long) actualHeight;
        long chargePixels = Math.max(pixels, actualPixels);
        long chargeBytes = Math.max(estimatedBytes, Math.max(
                loaded.vramBytes(), Math.multiplyExact(chargePixels, 4L)));
        boolean dimsExceeded = actualWidth > VfxLimits.MAX_TEXTURE_DIM || actualHeight > VfxLimits.MAX_TEXTURE_DIM;
        if (dimsExceeded || !fitsBudget(usedPackagePixels, usedPackageCount, chargePixels, chargeBytes)) {
            safeRelease(inspected.absPath());
            rememberNegative(requestKey);
            return 0;
        }

        SharedEntry entry = new SharedEntry(
                inspected.absPath(), inspected.packageKey(), loaded.textureId(), chargePixels, chargeBytes);
        attach(entry, owner, legacy, requestKey);
        entries.put(entry.absPath, entry);
        PackageUsage current = packageUsage.computeIfAbsent(entry.packageKey, k -> new PackageUsage());
        current.pixels += chargePixels;
        current.count++;
        globalVramBytes += chargeBytes;
        return entry.textureId;
    }

    private boolean fitsBudget(long usedPackagePixels, int usedPackageCount,
                               long addedPixels, long addedBytes) {
        return addedPixels >= 0 && addedBytes >= 0
                && usedPackagePixels <= maxPackagePixels
                && addedPixels <= maxPackagePixels - usedPackagePixels
                && usedPackageCount + 1 <= maxPackageEntries
                && entries.size() + 1 <= maxGlobalEntries
                && globalVramBytes <= maxGlobalBytes
                && addedBytes <= maxGlobalBytes - globalVramBytes;
    }

    private void attach(SharedEntry entry, OwnerKey owner, boolean legacy, RequestKey requestKey) {
        if (legacy) {
            entry.legacyHeld = true;
        }
        if (owner != null && entry.owners.add(owner)) {
            ownerAbsPaths.computeIfAbsent(owner, k -> new HashSet<>()).add(entry.absPath);
        }
        entry.requestKeys.add(requestKey);
        requestToAbsPath.put(requestKey, entry.absPath);
    }

    private void rememberNegative(RequestKey requestKey) {
        negativeCache.put(requestKey, Boolean.TRUE);
    }

    void releaseOwner(OwnerKey owner) {
        if (owner == null) {
            return;
        }
        List<String> toRelease = new ArrayList<>();
        synchronized (this) {
            Set<String> owned = ownerAbsPaths.remove(owner);
            if (owned != null) {
                for (String absPath : owned) {
                    SharedEntry entry = entries.get(absPath);
                    if (entry != null) {
                        entry.owners.remove(owner);
                        if (entry.owners.isEmpty() && !entry.legacyHeld) {
                            removeEntryLocked(entry, toRelease);
                        }
                    }
                }
            }
            if (!toRelease.isEmpty()) {
                // Freed budget may admit textures that were rejected by budget earlier.
                negativeCache.clear();
            }
        }
        releaseAll(toRelease);
    }

    void clear() {
        List<String> toRelease = new ArrayList<>();
        synchronized (this) {
            for (SharedEntry entry : entries.values()) {
                toRelease.add(entry.absPath);
            }
            entries.clear();
            packageUsage.clear();
            ownerAbsPaths.clear();
            requestToAbsPath.clear();
            negativeCache.clear();
            globalVramBytes = 0L;
        }
        releaseAll(toRelease);
    }

    private void removeEntryLocked(SharedEntry entry, List<String> toRelease) {
        entries.remove(entry.absPath);
        globalVramBytes = Math.max(0L, globalVramBytes - entry.vramBytes);
        PackageUsage usage = packageUsage.get(entry.packageKey);
        if (usage != null) {
            usage.pixels = Math.max(0L, usage.pixels - entry.pixels);
            usage.count--;
            if (usage.count <= 0) {
                packageUsage.remove(entry.packageKey);
            }
        }
        for (RequestKey requestKey : entry.requestKeys) {
            requestToAbsPath.remove(requestKey, entry.absPath);
        }
        toRelease.add(entry.absPath);
    }

    private void releaseAll(List<String> paths) {
        for (String absPath : paths) {
            safeRelease(absPath);
        }
    }

    private void safeRelease(String absPath) {
        try {
            releaser.release(absPath);
        } catch (RuntimeException ignored) {
            // Repository release must never leave budget bookkeeping partially updated.
        }
    }

    synchronized long trackedGlobalBytes() {
        return globalVramBytes;
    }

    synchronized long trackedPackagePixels(String packageKey) {
        PackageUsage usage = packageUsage.get(packageKey);
        return usage == null ? 0L : usage.pixels;
    }

    synchronized int trackedDistinctCount() {
        return entries.size();
    }

    synchronized int negativeCacheSize() {
        return negativeCache.size();
    }
}
