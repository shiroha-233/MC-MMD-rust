package com.shiroha.mmdskin.vfx;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class VfxAssetResolverTest {
    @TempDir Path tempDir;

    @Test void discoveryReturnsAbsentWhenNoManifestExists() throws IOException {
        Path pkg = Files.createDirectory(tempDir.resolve("actor"));
        Files.writeString(pkg.resolve("model.pmx"), "pmx");

        var result = VfxAssetResolver.discoverManifest(pkg, "model.pmx");
        assertInstanceOf(VfxAssetResolver.DiscoveryResult.Absent.class, result);
    }

    @Test void discoveryPrefersSpecificManifestOverSharedWithoutMerging() throws IOException {
        Path pkg = Files.createDirectory(tempDir.resolve("actor"));
        Files.writeString(pkg.resolve("春装.pmx"), "pmx");
        Files.writeString(pkg.resolve("春装.pmx.vfx.json"), "{\"schema_version\":1,\"sockets\":{},\"effects\":[]}");
        Files.writeString(pkg.resolve("vfx.json"), "{\"schema_version\":1,\"sockets\":{},\"effects\":[]}");

        var specific = VfxAssetResolver.discoverManifest(pkg, "春装.pmx");
        var found = assertInstanceOf(VfxAssetResolver.DiscoveryResult.Found.class, specific);
        assertTrue(found.specific());
        assertEquals("春装.pmx.vfx.json", found.manifestFileName());

        var shared = VfxAssetResolver.discoverManifest(pkg, "常服.pmx");
        var sharedFound = assertInstanceOf(VfxAssetResolver.DiscoveryResult.Found.class, shared);
        assertFalse(sharedFound.specific());
        assertEquals("vfx.json", sharedFound.manifestFileName());
    }

    @Test void brokenSpecificManifestNeverFallsBackToSharedManifest() throws IOException {
        Path pkg = Files.createDirectory(tempDir.resolve("actor"));
        Files.writeString(pkg.resolve("variant.pmx"), "pmx");
        Files.writeString(pkg.resolve("variant.pmx.vfx.json"), "{ invalid json");
        String validShared = """
                {
                  "schema_version": 1,
                  "sockets": {"chest": {"bone": "上半身2"}},
                  "effects": [{
                    "id": "box",
                    "type": "attached_prop",
                    "when": {"state": "fishing"},
                    "socket": "chest",
                    "asset": "props/box.pmx"
                  }]
                }
                """;
        Files.writeString(pkg.resolve("vfx.json"), validShared);

        var loaded = VfxManifestLoader.loadForModel(pkg, "variant.pmx");
        var rejected = assertInstanceOf(VfxManifest.LoadResult.Rejected.class, loaded);
        assertEquals("variant.pmx.vfx.json", rejected.manifestFile());
        assertFalse(rejected.diagnostics().isEmpty());
    }

    @Test void strictManifestPathRejectsTraversalSchemesDeviceNamesAndBadExtensions() {
        String[] badPaths = {
                "",
                "/props/box.pmx",
                "\\props\\box.pmx",
                "props\\box.pmx",
                "C:/props/box.pmx",
                "C:props/box.pmx",
                "//server/share/box.pmx",
                "file:///c:/box.pmx",
                "http://example.com/box.pmx",
                "props//box.pmx",
                "./props/box.pmx",
                "props/./box.pmx",
                "../props/box.pmx",
                "props/../box.pmx",
                "props/.hidden.pmx",
                "props/box.PMX",
                "props/box.pmd",
                "props /box.pmx",
                "props/box.pmx ",
                "props/box.pmx.",
                "props/box\u0000.pmx",
                "props/box\n.pmx",
                "props/box:stream.pmx",
                "props/box?.pmx",
                "props/box*.pmx",
                "props/box<1>.pmx",
                "props/box|a.pmx",
                "CON.pmx",
                "CON .pmx",
                "NUL .tar.pmx",
                "props/prn.pmx",
                "props/AUX/box.pmx",
                "props/nul.pmx",
                "props/com1.pmx",
                "props/COM9.tar.pmx",
                "props/lpt1.pmx",
                "props/LPT9.pmx"
        };
        for (String bad : badPaths) {
            var err = VfxAssetResolver.validateManifestRelativePath(bad, ".pmx");
            assertNotNull(err, "Expected rejection for path: " + bad);
        }

        assertNull(VfxAssetResolver.validateManifestRelativePath("props/gacha_box.pmx", ".pmx"));
        assertNull(VfxAssetResolver.validateManifestRelativePath("textures/中文_rune.png", ".png"));
        assertNull(VfxAssetResolver.validateManifestRelativePath("particles/run_stars.particle.json", ".particle.json"));
    }

    @Test void assetResolutionRejectsSymlinkEscapingPackageRoot() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("pkg"));
        Path outside = Files.createDirectory(tempDir.resolve("outside"));
        Files.writeString(outside.resolve("secret.png"), "marker-outside-root");
        Path linkDir = root.resolve("linked");
        try {
            Files.createSymbolicLink(linkDir, outside);
        } catch (IOException | UnsupportedOperationException unavailable) {
            Assumptions.assumeTrue(false, "Symlinks unavailable in environment: " + unavailable);
        }

        var result = VfxAssetResolver.resolveAsset(root, "linked/secret.png", ".png", 1024);
        var rejected = assertInstanceOf(VfxAssetResolver.AssetResult.Rejected.class, result);
        assertEquals(VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT, rejected.code());
        assertFalse(VfxAssetResolver.verifyBeforeRead(root, linkDir.resolve("secret.png")));
    }

    @Test void pmxInternalTextureNormalizesBackslashAndEnforcesRootBoundary() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("pkg"));
        Path outside = Files.createDirectory(tempDir.resolve("outside"));
        Files.writeString(outside.resolve("secret.png"), "outside");

        Path props = Files.createDirectories(root.resolve("props"));
        Path subTex = Files.createDirectories(props.resolve("tex"));
        Path sharedTex = Files.createDirectories(root.resolve("textures"));
        Path subPmx = Files.writeString(props.resolve("box.pmx"), "pmx");
        Files.writeString(subTex.resolve("albedo.png"), "ok");
        Files.writeString(sharedTex.resolve("rune.png"), "ok");

        // Backslash relative to sub-PMX parent dir.
        var ok1 = VfxAssetResolver.resolvePmxInternalTexture(root, subPmx, "tex\\albedo.png", 1024);
        var res1 = assertInstanceOf(VfxAssetResolver.AssetResult.Resolved.class, ok1);
        assertEquals("props/tex/albedo.png", res1.normalizedRelativePath());

        // Parent dir traversal that stays inside real package root.
        var ok2 = VfxAssetResolver.resolvePmxInternalTexture(root, subPmx, "..\\textures\\rune.png", 1024);
        var res2 = assertInstanceOf(VfxAssetResolver.AssetResult.Resolved.class, ok2);
        assertEquals("textures/rune.png", res2.normalizedRelativePath());

        // Traversal escaping real package root.
        var esc = VfxAssetResolver.resolvePmxInternalTexture(root, subPmx, "..\\..\\outside\\secret.png", 1024);
        var rej = assertInstanceOf(VfxAssetResolver.AssetResult.Rejected.class, esc);
        assertEquals(VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT, rej.code());

        // Absolute, UNC, drive.
        assertInstanceOf(VfxAssetResolver.AssetResult.Rejected.class,
                VfxAssetResolver.resolvePmxInternalTexture(root, subPmx, "C:\\outside\\secret.png", 1024));
        assertInstanceOf(VfxAssetResolver.AssetResult.Rejected.class,
                VfxAssetResolver.resolvePmxInternalTexture(root, subPmx, "\\\\server\\share\\a.png", 1024));
    }

    @Test void bedrockTextureAppendsPngAndEnforcesBoundary() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("pkg"));
        Path textures = Files.createDirectories(root.resolve("textures"));
        Files.writeString(textures.resolve("star.png"), "png");

        var resolved = VfxAssetResolver.resolveBedrockTexture(root, "textures/star", 1024);
        var ok = assertInstanceOf(VfxAssetResolver.AssetResult.Resolved.class, resolved);
        assertEquals("textures/star.png", ok.normalizedRelativePath());

        var bad = VfxAssetResolver.resolveBedrockTexture(root, "../textures/star", 1024);
        assertInstanceOf(VfxAssetResolver.AssetResult.Rejected.class, bad);
    }

    @Test void symlinkedSpecificManifestDoesNotFallBackToShared() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("pkg"));
        Path outside = Files.createDirectory(tempDir.resolve("outside"));
        Path outsideFile = Files.writeString(outside.resolve("evil.json"),
                "{\"schema_version\":1,\"sockets\":{},\"effects\":[]}");
        Files.writeString(root.resolve("actor.pmx"), "pmx");
        Files.writeString(root.resolve("vfx.json"), "{\"schema_version\":1,\"sockets\":{},\"effects\":[]}");
        try {
            Files.createSymbolicLink(root.resolve("actor.pmx.vfx.json"), outsideFile);
        } catch (IOException | UnsupportedOperationException unavailable) {
            Assumptions.assumeTrue(false, "Symlinks unavailable in environment: " + unavailable);
        }

        var discovery = VfxAssetResolver.discoverManifest(root, "actor.pmx");
        var rejected = assertInstanceOf(VfxAssetResolver.DiscoveryResult.Rejected.class, discovery);
        assertEquals("actor.pmx.vfx.json", rejected.manifestFileName());
        assertEquals(VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT, rejected.diagnostic().code());
    }

    @Test void danglingSymlinkSpecificManifestDoesNotFallBackToShared() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("pkg_dangling"));
        Files.writeString(root.resolve("actor.pmx"), "pmx");
        Files.writeString(root.resolve("vfx.json"), "{\"schema_version\":1,\"sockets\":{},\"effects\":[]}");
        try {
            Files.createSymbolicLink(root.resolve("actor.pmx.vfx.json"), tempDir.resolve("does_not_exist.json"));
        } catch (IOException | UnsupportedOperationException unavailable) {
            Assumptions.assumeTrue(false, "Symlinks unavailable in environment: " + unavailable);
        }

        var discovery = VfxAssetResolver.discoverManifest(root, "actor.pmx");
        var rejected = assertInstanceOf(VfxAssetResolver.DiscoveryResult.Rejected.class, discovery);
        assertEquals("actor.pmx.vfx.json", rejected.manifestFileName());
        assertEquals(VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT, rejected.diagnostic().code());
    }
}
