package com.shiroha.mmdskin.vfx;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Discovers VFX manifests and strictly validates relative asset paths against the real package root.
 * Rejects symlinks, junctions/reparse points, traversal, Windows device names, colons, trailing dots/spaces,
 * control characters, uppercase extensions, and any path escaping the real package root.
 */
public final class VfxAssetResolver {
    public static final String DEFAULT_MANIFEST_NAME = "vfx.json";
    public static final String PMX_EXTENSION = ".pmx";
    public static final String VMD_EXTENSION = ".vmd";
    public static final String PNG_EXTENSION = ".png";
    public static final String PARTICLE_JSON_EXTENSION = ".particle.json";

    private static final Set<String> WINDOWS_DEVICE_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    );

    private static final Pattern DRIVE_PREFIX = Pattern.compile("^[A-Za-z]:.*");
    private static final Pattern SCHEME_PREFIX = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:.*");
    private static final String FORBIDDEN_CHARS = "\\:*?\"<>|";

    private VfxAssetResolver() { }

    /** Outcome of discovering a VFX manifest for a selected PMX file. */
    public sealed interface DiscoveryResult permits DiscoveryResult.Absent, DiscoveryResult.Found, DiscoveryResult.Rejected {
        record Absent() implements DiscoveryResult { }

        record Found(Path realPackageRoot, Path realManifestPath, String manifestFileName, boolean specific)
                implements DiscoveryResult { }

        record Rejected(String manifestFileName, VfxDiagnostic diagnostic) implements DiscoveryResult { }
    }

    /** Outcome of resolving a relative asset path inside a package root. */
    public sealed interface AssetResult permits AssetResult.Resolved, AssetResult.Missing, AssetResult.Rejected {
        record Resolved(String normalizedRelativePath, Path realPath, long sizeBytes) implements AssetResult { }

        record Missing(String normalizedRelativePath, VfxDiagnostic.Code code, String reason) implements AssetResult { }

        record Rejected(String rawPath, VfxDiagnostic.Code code, String reason) implements AssetResult { }
    }

    /**
     * Discovers the single manifest file for {@code selectedPmxFile} in {@code packageRoot}.
     * Checks {@code <exactPmxFilename>.vfx.json} first, then {@code vfx.json}. Never merges.
     * If the specific manifest exists (even as a broken link or unreadable file), it is selected
     * exclusively and any failure returns {@link DiscoveryResult.Rejected} without falling back.
     */
    public static DiscoveryResult discoverManifest(Path packageRoot, String selectedPmxFile) {
        if (packageRoot == null || selectedPmxFile == null || selectedPmxFile.isBlank()) {
            return new DiscoveryResult.Absent();
        }
        String pmxBaseName = extractSafeBaseName(selectedPmxFile);
        if (pmxBaseName == null) {
            return new DiscoveryResult.Rejected(selectedPmxFile,
                    VfxDiagnostic.error(selectedPmxFile, "", "$", VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                            "Selected PMX filename is invalid or contains path separators",
                            "Disable VFX for this model"));
        }
        Path realRoot;
        try {
            realRoot = packageRoot.toRealPath();
        } catch (IOException e) {
            return new DiscoveryResult.Rejected(pmxBaseName,
                    VfxDiagnostic.error(pmxBaseName, "", "$", VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                            "Cannot resolve package root: " + e.getMessage(),
                            "Disable VFX for this model"));
        }

        String specificName = pmxBaseName + ".vfx.json";
        Path specificCandidate = realRoot.resolve(specificName);
        if (Files.exists(specificCandidate, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(specificCandidate)) {
            return verifyManifestCandidate(realRoot, specificName, true, pmxBaseName);
        }

        Path sharedCandidate = realRoot.resolve(DEFAULT_MANIFEST_NAME);
        if (Files.exists(sharedCandidate, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(sharedCandidate)) {
            return verifyManifestCandidate(realRoot, DEFAULT_MANIFEST_NAME, false, pmxBaseName);
        }

        return new DiscoveryResult.Absent();
    }

    private static DiscoveryResult verifyManifestCandidate(Path realRoot, String fileName,
                                                           boolean specific, String modelFile) {
        AssetResult checked = resolveExistingRegularFile(realRoot, fileName, VfxLimits.MAX_MANIFEST_BYTES);
        if (checked instanceof AssetResult.Resolved resolved) {
            return new DiscoveryResult.Found(realRoot, resolved.realPath(), fileName, specific);
        }
        if (checked instanceof AssetResult.Missing missing) {
            return new DiscoveryResult.Rejected(fileName,
                    VfxDiagnostic.error(modelFile, "", "$", missing.code(),
                            missing.reason(), "Ignore manifest; do not fall back"));
        }
        AssetResult.Rejected rejected = (AssetResult.Rejected) checked;
        return new DiscoveryResult.Rejected(fileName,
                VfxDiagnostic.error(modelFile, "", "$", rejected.code(),
                        rejected.reason(), "Ignore manifest; do not fall back"));
    }

    /**
     * Validates strict author-facing relative path syntax per {@code manifest-v1.md} §1.2–1.3.
     * Returns {@code null} when valid, or an error {@link VfxDiagnostic.Code} + reason pair when invalid.
     */
    public static PathValidationError validateManifestRelativePath(String rawPath, String requiredLowercaseExtension) {
        if (rawPath == null || rawPath.isEmpty()) {
            return new PathValidationError(VfxDiagnostic.Code.BAD_SCHEMA, "Path must not be empty");
        }
        if (rawPath.length() > VfxLimits.MAX_PATH_LENGTH) {
            return new PathValidationError(VfxDiagnostic.Code.BAD_SCHEMA,
                    "Path exceeds max length " + VfxLimits.MAX_PATH_LENGTH);
        }
        if (rawPath.startsWith("/") || rawPath.startsWith("\\")) {
            return new PathValidationError(VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT, "Absolute path is forbidden");
        }
        if (rawPath.startsWith(".")) {
            return new PathValidationError(VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Path must not start with '.'");
        }
        if (DRIVE_PREFIX.matcher(rawPath).matches() || SCHEME_PREFIX.matcher(rawPath).matches()) {
            return new PathValidationError(VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Drive letter or URI scheme is forbidden");
        }
        if (rawPath.contains("\\")) {
            return new PathValidationError(VfxDiagnostic.Code.BAD_SCHEMA,
                    "Backslash is forbidden in manifest paths; use forward slash '/'");
        }
        if (hasForbiddenOrControlChars(rawPath)) {
            return new PathValidationError(VfxDiagnostic.Code.BAD_SCHEMA,
                    "Path contains forbidden or control characters");
        }
        String[] segments = rawPath.split("/", -1);
        for (String seg : segments) {
            PathValidationError segError = validateSegment(seg, true);
            if (segError != null) {
                return segError;
            }
        }
        if (requiredLowercaseExtension != null && !requiredLowercaseExtension.isEmpty()) {
            if (!rawPath.endsWith(requiredLowercaseExtension)) {
                return new PathValidationError(VfxDiagnostic.Code.BAD_SCHEMA,
                        "Path must end with lowercase extension '" + requiredLowercaseExtension + "'");
            }
        }
        return null;
    }

    /**
     * Resolves an author-facing manifest relative asset path strictly inside {@code packageRoot}.
     * Checks lexical rules, link/junction status of every prefix segment, realpath containment,
     * regular-file status, and optional byte-size limit without opening or decoding the asset.
     */
    public static AssetResult resolveAsset(Path packageRoot, String rawPath,
                                           String requiredLowercaseExtension, long maxBytes) {
        PathValidationError syntaxErr = validateManifestRelativePath(rawPath, requiredLowercaseExtension);
        if (syntaxErr != null) {
            return new AssetResult.Rejected(rawPath, syntaxErr.code(), syntaxErr.reason());
        }
        if (packageRoot == null) {
            return new AssetResult.Rejected(rawPath, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Package root is null");
        }
        Path realRoot;
        try {
            realRoot = packageRoot.toRealPath();
        } catch (IOException e) {
            return new AssetResult.Rejected(rawPath, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Cannot resolve package root: " + e.getMessage());
        }
        return resolveExistingRegularFile(realRoot, rawPath, maxBytes);
    }

    /**
     * Normalizes a PMX internal texture path (which may use backslashes or relative {@code ..})
     * relative to {@code subPmxPath}'s parent directory, while strictly enforcing that the
     * resolved file and every existing directory segment stay inside {@code packageRoot}.
     */
    public static AssetResult resolvePmxInternalTexture(Path packageRoot, Path subPmxPath,
                                                        String rawTexturePath, long maxBytes) {
        if (packageRoot == null || subPmxPath == null) {
            return new AssetResult.Rejected(rawTexturePath, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Package root or sub-PMX path is null");
        }
        if (rawTexturePath == null || rawTexturePath.isBlank()) {
            return new AssetResult.Rejected(rawTexturePath, VfxDiagnostic.Code.BAD_SCHEMA,
                    "PMX texture path is empty");
        }
        String normalized = rawTexturePath.replace('\\', '/');
        if (normalized.startsWith("/") || DRIVE_PREFIX.matcher(normalized).matches()
                || SCHEME_PREFIX.matcher(normalized).matches()) {
            return new AssetResult.Rejected(rawTexturePath, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Absolute/drive/UNC/scheme PMX texture path is forbidden");
        }
        if (hasForbiddenOrControlChars(normalized)) {
            return new AssetResult.Rejected(rawTexturePath, VfxDiagnostic.Code.BAD_SCHEMA,
                    "PMX texture path contains forbidden or control characters");
        }
        String[] rawSegments = normalized.split("/", -1);
        for (String seg : rawSegments) {
            if (seg.isEmpty()) {
                return new AssetResult.Rejected(rawTexturePath, VfxDiagnostic.Code.BAD_SCHEMA,
                        "PMX texture path contains empty segment");
            }
            if (seg.equals(".") || seg.equals("..")) {
                continue;
            }
            PathValidationError segErr = validateSegment(seg, false);
            if (segErr != null) {
                return new AssetResult.Rejected(rawTexturePath, segErr.code(), segErr.reason());
            }
        }

        Path realRoot;
        Path realPmx;
        try {
            realRoot = packageRoot.toRealPath();
            realPmx = subPmxPath.toRealPath();
        } catch (IOException e) {
            return new AssetResult.Rejected(rawTexturePath, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Cannot resolve root or sub-PMX path: " + e.getMessage());
        }
        if (!realPmx.startsWith(realRoot) || realPmx.equals(realRoot)) {
            return new AssetResult.Rejected(rawTexturePath, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Sub-PMX is outside package root");
        }
        Path pmxParent = realPmx.getParent();
        if (pmxParent == null || !pmxParent.startsWith(realRoot)) {
            return new AssetResult.Rejected(rawTexturePath, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Sub-PMX parent is outside package root");
        }

        Path candidateNormalized = pmxParent.resolve(normalized).normalize();
        if (!candidateNormalized.startsWith(realRoot) || candidateNormalized.equals(realRoot)) {
            return new AssetResult.Rejected(rawTexturePath, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "PMX internal texture path escapes package root");
        }
        String relativeFromRoot = realRoot.relativize(candidateNormalized).toString().replace('\\', '/');
        return resolveExistingRegularFile(realRoot, relativeFromRoot, maxBytes);
    }

    /**
     * Resolves a Bedrock texture identifier relative to the package root, appending {@code .png}
     * if no extension is present, then applying the full strict path and root-boundary check.
     */
    public static AssetResult resolveBedrockTexture(Path packageRoot, String rawIdentifier, long maxBytes) {
        if (rawIdentifier == null || rawIdentifier.isEmpty()) {
            return new AssetResult.Rejected(rawIdentifier, VfxDiagnostic.Code.BAD_SCHEMA,
                    "Bedrock texture identifier is empty");
        }
        int lastSlash = rawIdentifier.lastIndexOf('/');
        String lastSeg = lastSlash >= 0 ? rawIdentifier.substring(lastSlash + 1) : rawIdentifier;
        String withExt = lastSeg.contains(".") ? rawIdentifier : rawIdentifier + PNG_EXTENSION;
        return resolveAsset(packageRoot, withExt, PNG_EXTENSION, maxBytes);
    }

    /**
     * Re-verifies that {@code resolvedPath} is still a regular file inside {@code realRoot}
     * with no symlink/junction components, immediately before reading bytes.
     */
    public static boolean verifyBeforeRead(Path realRoot, Path resolvedPath) {
        if (realRoot == null || resolvedPath == null) {
            return false;
        }
        try {
            Path rootCheck = realRoot.toRealPath();
            Path normalized = resolvedPath.normalize();
            if (!normalized.startsWith(rootCheck) || normalized.equals(rootCheck)) {
                return false;
            }
            String rel = rootCheck.relativize(normalized).toString().replace('\\', '/');
            AssetResult result = resolveExistingRegularFile(rootCheck, rel, Long.MAX_VALUE);
            return result instanceof AssetResult.Resolved;
        } catch (IOException e) {
            return false;
        }
    }

    /** Reads up to {@code maxBytes} bytes from a verified path inside {@code realRoot}. */
    public static byte[] readBoundedUtf8Bytes(Path realRoot, Path resolvedPath, int maxBytes) throws IOException {
        if (!verifyBeforeRead(realRoot, resolvedPath)) {
            throw new IOException("Asset failed pre-read boundary verification");
        }
        try (InputStream in = Files.newInputStream(resolvedPath)) {
            byte[] data = in.readNBytes(maxBytes + 1);
            if (data.length > maxBytes) {
                throw new IOException("File exceeds byte budget of " + maxBytes + " bytes");
            }
            return data;
        }
    }

    private static AssetResult resolveExistingRegularFile(Path realRoot, String normalizedRelative, long maxBytes) {
        String[] segments = normalizedRelative.split("/", -1);
        Path current = realRoot;
        for (int i = 0; i < segments.length; i++) {
            String seg = segments[i];
            if (seg.isEmpty() || seg.equals(".") || seg.equals("..")) {
                return new AssetResult.Rejected(normalizedRelative, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                        "Unsafe path segment '" + seg + "'");
            }
            current = current.resolve(seg);
            boolean exists = Files.exists(current, LinkOption.NOFOLLOW_LINKS);
            boolean isSymlink = Files.isSymbolicLink(current);
            if (isSymlink) {
                return new AssetResult.Rejected(normalizedRelative, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                        "Symbolic link segment is forbidden: " + seg);
            }
            if (!exists) {
                return new AssetResult.Missing(normalizedRelative, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                        "Asset does not exist: " + normalizedRelative);
            }
            try {
                BasicFileAttributes attrs = Files.readAttributes(current, BasicFileAttributes.class,
                        LinkOption.NOFOLLOW_LINKS);
                // On Windows NTFS, directory junctions report isOther() == true with NOFOLLOW_LINKS.
                if (attrs.isSymbolicLink() || attrs.isOther()) {
                    return new AssetResult.Rejected(normalizedRelative, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                            "Link or reparse point is forbidden: " + seg);
                }
                Path realCurrent = current.toRealPath();
                if (!realCurrent.startsWith(realRoot)) {
                    return new AssetResult.Rejected(normalizedRelative, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                            "Resolved path escapes package root: " + normalizedRelative);
                }
                Path expected = realRoot.resolve(String.join("/", java.util.Arrays.copyOfRange(segments, 0, i + 1)));
                if (!realCurrent.equals(expected)) {
                    return new AssetResult.Rejected(normalizedRelative, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                            "Resolved path diverges from expected lexical path (alias/junction/case mismatch): "
                                    + normalizedRelative);
                }
                boolean isLast = (i == segments.length - 1);
                if (!isLast && !attrs.isDirectory()) {
                    return new AssetResult.Rejected(normalizedRelative, VfxDiagnostic.Code.BAD_SCHEMA,
                            "Intermediate segment is not a directory: " + seg);
                }
                if (isLast) {
                    if (!attrs.isRegularFile()) {
                        return new AssetResult.Rejected(normalizedRelative, VfxDiagnostic.Code.BAD_SCHEMA,
                                "Asset target is not a regular file: " + normalizedRelative);
                    }
                    long size = attrs.size();
                    if (size > maxBytes) {
                        return new AssetResult.Rejected(normalizedRelative, VfxDiagnostic.Code.BUDGET_CLAMPED,
                                "Asset size " + size + " bytes exceeds limit " + maxBytes);
                    }
                    return new AssetResult.Resolved(normalizedRelative, realCurrent, size);
                }
            } catch (IOException e) {
                return new AssetResult.Rejected(normalizedRelative, VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                        "Cannot verify path segment '" + seg + "': " + e.getMessage());
            }
        }
        return new AssetResult.Rejected(normalizedRelative, VfxDiagnostic.Code.BAD_SCHEMA, "Empty path");
    }

    private static PathValidationError validateSegment(String seg, boolean forbidLeadingDot) {
        if (seg.isEmpty()) {
            return new PathValidationError(VfxDiagnostic.Code.BAD_SCHEMA, "Path contains empty segment");
        }
        if (seg.equals(".") || seg.equals("..")) {
            return new PathValidationError(VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Path segment '" + seg + "' is forbidden");
        }
        if (forbidLeadingDot && seg.startsWith(".")) {
            return new PathValidationError(VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Path segment must not start with '.': " + seg);
        }
        if (seg.endsWith(" ") || seg.endsWith(".")) {
            return new PathValidationError(VfxDiagnostic.Code.BAD_SCHEMA,
                    "Path segment must not end with space or dot: '" + seg + "'");
        }
        int dot = seg.indexOf('.');
        String stem = (dot >= 0 ? seg.substring(0, dot) : seg).stripTrailing().toUpperCase(Locale.ROOT);
        if (WINDOWS_DEVICE_NAMES.contains(stem)) {
            return new PathValidationError(VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Windows reserved device name is forbidden: " + seg);
        }
        return null;
    }

    private static boolean hasForbiddenOrControlChars(String value) {
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            if (cp < 0x20 || Character.isISOControl(cp)
                    || (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE)) {
                return true;
            }
            if (cp < 128 && FORBIDDEN_CHARS.indexOf(cp) >= 0) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    private static String extractSafeBaseName(String fileName) {
        if (fileName.contains("/") || fileName.contains("\\") || fileName.equals(".") || fileName.equals("..")) {
            return null;
        }
        if (hasForbiddenOrControlChars(fileName)) {
            return null;
        }
        return fileName;
    }

    public record PathValidationError(VfxDiagnostic.Code code, String reason) { }
}
