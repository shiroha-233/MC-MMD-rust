package com.shiroha.mmdskin.asset.catalog;

import com.shiroha.mmdskin.vfx.VfxAssetResolver;
import com.shiroha.mmdskin.vfx.VfxDiagnostic;
import com.shiroha.mmdskin.vfx.VfxLimits;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;

/**
 * Resolves VFX sub-model PMX, VMD, and indirect texture paths strictly inside the owning
 * character's real package root. Does not affect {@link HeldPmxAssets} cross-directory loading.
 */
public final class VfxPropAssetResolver {
    private VfxPropAssetResolver() { }

    /** Outcome of validating all indirect texture references on a loaded VFX prop PMX. */
    public record IndirectTextureCheck(boolean valid, VfxDiagnostic.Code code, String offendingPath, String reason) {
        public static final IndirectTextureCheck OK = new IndirectTextureCheck(true, null, "", "");

        public static IndirectTextureCheck rejected(String offendingPath, String reason) {
            return new IndirectTextureCheck(false, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT, offendingPath, reason);
        }
    }

    /** Returns the canonical real directory of {@code ownerModelName}, or {@code null} if unavailable. */
    public static Path resolveActorRoot(String ownerModelName) {
        ModelCatalogEntry base = ModelCatalogEntry.findByFolderName(ownerModelName);
        if (base == null || base.getFolderPath() == null || base.getFolderPath().isBlank()) {
            return null;
        }
        try {
            return Path.of(base.getFolderPath()).toRealPath();
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }

    /**
     * Resolves {@code normalizedAssetPath} strictly inside {@code ownerModelName}'s real directory.
     * The returned {@link ModelCatalogEntry} preserves {@code ownerModelName} as {@code folderName}
     * while pointing {@code folderPath} at the sub-PMX's parent directory so internal texture paths
     * resolve relative to the sub-PMX.
     */
    public static ModelCatalogEntry resolveProp(String ownerModelName, String normalizedAssetPath) {
        Path actorRoot = resolveActorRoot(ownerModelName);
        if (actorRoot == null) {
            return null;
        }
        return resolveProp(actorRoot, ownerModelName, normalizedAssetPath);
    }

    static ModelCatalogEntry resolveProp(Path actorRoot, String ownerModelName, String normalizedAssetPath) {
        if (actorRoot == null || ownerModelName == null || ownerModelName.isBlank()) {
            return null;
        }
        VfxAssetResolver.AssetResult result = VfxAssetResolver.resolveAsset(
                actorRoot, normalizedAssetPath, VfxAssetResolver.PMX_EXTENSION, VfxLimits.MAX_PMX_BYTES);
        if (!(result instanceof VfxAssetResolver.AssetResult.Resolved resolved)) {
            return null;
        }
        Path realFile = resolved.realPath();
        Path parent = realFile.getParent();
        if (parent == null) {
            return null;
        }
        return new ModelCatalogEntry(
                ownerModelName,
                parent.toString(),
                realFile.toString(),
                realFile.getFileName().toString(),
                false,
                false,
                false,
                resolved.sizeBytes());
    }

    /** Validates a VFX prop VMD strictly inside {@code ownerModelName}'s real package root (<= 16 MiB). */
    public static VfxAssetResolver.AssetResult resolvePropVmd(String ownerModelName, String normalizedVmdPath) {
        Path actorRoot = resolveActorRoot(ownerModelName);
        if (actorRoot == null) {
            return new VfxAssetResolver.AssetResult.Rejected(normalizedVmdPath,
                    VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Actor root directory not found for model '" + ownerModelName + "'");
        }
        return resolvePropVmd(actorRoot, normalizedVmdPath);
    }

    /** Validates a VFX prop VMD strictly inside {@code actorRoot} (<= 16 MiB). */
    public static VfxAssetResolver.AssetResult resolvePropVmd(Path actorRoot, String normalizedVmdPath) {
        return VfxAssetResolver.resolveAsset(
                actorRoot, normalizedVmdPath, VfxAssetResolver.VMD_EXTENSION, VfxLimits.MAX_VMD_BYTES);
    }

    /**
     * Checks all diffuse textures, sphere textures, and {@code <modelDir>/lightMap.png} segment-by-segment
     * against {@code realActorRoot} before {@code preloadModelTextures} may touch disk.
     * Rejects traversal, absolute/UNC escapes, symlinks, NTFS junctions/reparse points, and aliases.
     */
    public static IndirectTextureCheck validateIndirectTextures(Path realActorRoot,
                                                                Path modelDir,
                                                                List<String> diffusePaths,
                                                                List<String> spherePaths) {
        if (realActorRoot == null || modelDir == null) {
            return IndirectTextureCheck.rejected("", "Missing real actor root or sub-PMX directory");
        }
        Path canonicalRoot;
        try {
            canonicalRoot = realActorRoot.toRealPath();
        } catch (IOException e) {
            return IndirectTextureCheck.rejected(realActorRoot.toString(),
                    "Cannot canonicalize actor root: " + e.getMessage());
        }

        if (diffusePaths != null) {
            for (String raw : diffusePaths) {
                if (raw == null || raw.isEmpty()) {
                    continue;
                }
                IndirectTextureCheck check = checkOneTexturePath(canonicalRoot, modelDir, raw, false);
                if (!check.valid()) {
                    return check;
                }
            }
        }
        if (spherePaths != null) {
            for (String raw : spherePaths) {
                if (raw == null || raw.isEmpty()) {
                    continue;
                }
                IndirectTextureCheck check = checkOneTexturePath(canonicalRoot, modelDir, raw, false);
                if (!check.valid()) {
                    return check;
                }
            }
        }
        // Preload unconditionally probes <modelDir>/lightMap.png; reject if it exists as a link or escapes root.
        Path lightMap = modelDir.resolve("lightMap.png");
        return checkOneTexturePath(canonicalRoot, modelDir, lightMap.toString(), true);
    }

    private static IndirectTextureCheck checkOneTexturePath(Path canonicalRoot,
                                                            Path modelDir,
                                                            String rawPath,
                                                            boolean optionalFile) {
        String normalizedRaw = rawPath.replace('\\', '/');
        if (normalizedRaw.indexOf('\0') >= 0) {
            return IndirectTextureCheck.rejected(rawPath, "Texture path contains NUL character");
        }
        Path candidate;
        try {
            Path parsed = Path.of(rawPath);
            if (!parsed.isAbsolute()) {
                // Reject raw traversal passing through a symlink/junction before normalize() removes '..'.
                IndirectTextureCheck rawCheck = checkRawSegmentsForLinks(modelDir, normalizedRaw, rawPath);
                if (!rawCheck.valid()) {
                    return rawCheck;
                }
            }
            candidate = (parsed.isAbsolute() ? parsed : modelDir.resolve(normalizedRaw)).normalize();
        } catch (InvalidPathException e) {
            return IndirectTextureCheck.rejected(rawPath, "Invalid texture path syntax: " + e.getMessage());
        }
        if (!candidate.isAbsolute()) {
            candidate = canonicalRoot.resolve(candidate).normalize();
        }
        if (!candidate.startsWith(canonicalRoot) || candidate.equals(canonicalRoot)) {
            return IndirectTextureCheck.rejected(rawPath, "Indirect texture path escapes real actor root");
        }

        Path relative;
        try {
            relative = canonicalRoot.relativize(candidate);
        } catch (IllegalArgumentException e) {
            return IndirectTextureCheck.rejected(rawPath, "Indirect texture path cannot be relativized to actor root");
        }

        // Walk every segment from canonicalRoot using NOFOLLOW_LINKS so lexical normalize() never hides symlinks.
        Path current = canonicalRoot;
        int nameCount = relative.getNameCount();
        for (int i = 0; i < nameCount; i++) {
            String seg = relative.getName(i).toString();
            current = current.resolve(seg);
            if (Files.isSymbolicLink(current)) {
                return IndirectTextureCheck.rejected(rawPath,
                        "Indirect texture traverses symbolic link segment: " + seg);
            }
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                // Missing file under verified non-link parents cannot read outside the package root.
                return IndirectTextureCheck.OK;
            }
            try {
                BasicFileAttributes attrs = Files.readAttributes(
                        current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                // Windows NTFS directory junctions report isOther() == true under NOFOLLOW_LINKS.
                if (attrs.isSymbolicLink() || attrs.isOther()) {
                    return IndirectTextureCheck.rejected(rawPath,
                            "Indirect texture traverses link or reparse point: " + seg);
                }
                Path realCurrent = current.toRealPath();
                if (!realCurrent.startsWith(canonicalRoot)) {
                    return IndirectTextureCheck.rejected(rawPath,
                            "Indirect texture real path escapes actor root: " + seg);
                }
                if (!realCurrent.equals(current)) {
                    return IndirectTextureCheck.rejected(rawPath,
                            "Indirect texture real path diverges from expected segment: " + seg);
                }
                boolean isLast = (i == nameCount - 1);
                if (!isLast && !attrs.isDirectory()) {
                    return IndirectTextureCheck.rejected(rawPath,
                            "Indirect texture parent segment is not a directory: " + seg);
                }
                if (isLast && !attrs.isRegularFile()) {
                    return optionalFile
                            ? IndirectTextureCheck.rejected(rawPath, "lightMap.png is not a regular file")
                            : IndirectTextureCheck.rejected(rawPath, "Indirect texture target is not a regular file");
                }
            } catch (IOException e) {
                return IndirectTextureCheck.rejected(rawPath,
                        "Cannot verify indirect texture segment '" + seg + "': " + e.getMessage());
            }
        }
        return IndirectTextureCheck.OK;
    }

    private static IndirectTextureCheck checkRawSegmentsForLinks(Path baseDir, String normalizedRaw, String rawPath) {
        if (!normalizedRaw.contains("..")) {
            return IndirectTextureCheck.OK;
        }
        Path walk = baseDir;
        for (String seg : normalizedRaw.split("/", -1)) {
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            if ("..".equals(seg)) {
                walk = walk.getParent();
                if (walk == null) {
                    return IndirectTextureCheck.rejected(rawPath, "Indirect texture path escapes filesystem root");
                }
                continue;
            }
            walk = walk.resolve(seg);
            if (Files.isSymbolicLink(walk)) {
                return IndirectTextureCheck.rejected(rawPath,
                        "Indirect texture traverses symbolic link before '..': " + seg);
            }
            if (Files.exists(walk, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    BasicFileAttributes attrs = Files.readAttributes(
                            walk, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (attrs.isSymbolicLink() || attrs.isOther()) {
                        return IndirectTextureCheck.rejected(rawPath,
                                "Indirect texture traverses link/reparse point before '..': " + seg);
                    }
                } catch (IOException e) {
                    return IndirectTextureCheck.rejected(rawPath,
                            "Cannot inspect indirect texture segment '" + seg + "': " + e.getMessage());
                }
            }
        }
        return IndirectTextureCheck.OK;
    }
}
