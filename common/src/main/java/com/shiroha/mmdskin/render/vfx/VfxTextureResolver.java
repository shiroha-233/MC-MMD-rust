package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.texture.runtime.TextureRepository;
import com.shiroha.mmdskin.vfx.OwnerKey;
import com.shiroha.mmdskin.vfx.VfxAssetResolver;
import com.shiroha.mmdskin.vfx.VfxLimits;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Resolves validated package-relative VFX PNG textures through {@link TextureRepository}
 * with root-boundary verification, pre-decode IHDR dimension checks, package pixel and
 * global VRAM budgets, bounded positive/negative caching and per-owner release.
 */
public final class VfxTextureResolver {
    private static final VfxTextureBudget BUDGET = new VfxTextureBudget(
            VfxLimits.MAX_PACKAGE_TEXTURE_PIXELS,
            VfxLimits.MAX_GLOBAL_TEXTURE_BYTES,
            VfxTextureBudget.MAX_DISTINCT_PER_PACKAGE,
            VfxTextureBudget.MAX_DISTINCT_GLOBAL,
            VfxTextureBudget.MAX_NEGATIVE_ENTRIES,
            VfxTextureResolver::inspectAsset,
            VfxTextureResolver::loadTexture,
            TextureRepository::release);

    private VfxTextureResolver() {
    }

    public static int resolve(Path actorRoot, String ownerModelName, String relativePath) {
        return BUDGET.resolveLegacy(actorRoot, ownerModelName, relativePath);
    }

    public static int resolve(OwnerKey owner, Path actorRoot, String ownerModelName, String relativePath) {
        return BUDGET.resolve(owner, actorRoot, ownerModelName, relativePath);
    }

    public static void releaseOwner(OwnerKey owner) {
        BUDGET.releaseOwner(owner);
    }

    public static void clear() {
        BUDGET.clear();
    }

    private static VfxTextureBudget.InspectedAsset inspectAsset(Path actorRoot, String relativePath) {
        VfxAssetResolver.AssetResult checked = VfxAssetResolver.resolveAsset(
                actorRoot, relativePath, VfxAssetResolver.PNG_EXTENSION, VfxLimits.MAX_GLOBAL_TEXTURE_BYTES);
        if (!(checked instanceof VfxAssetResolver.AssetResult.Resolved resolved)) {
            return null;
        }
        if (!VfxAssetResolver.verifyBeforeRead(actorRoot, resolved.realPath())) {
            return null;
        }
        VfxTexturePngHeader.Dimensions dims = VfxTexturePngHeader.read(resolved.realPath());
        if (dims == null) {
            return null;
        }
        try {
            String packageKey = actorRoot.toRealPath().toString();
            return new VfxTextureBudget.InspectedAsset(
                    resolved.realPath().toString(), packageKey, dims.width(), dims.height());
        } catch (IOException e) {
            return null;
        }
    }

    private static VfxTextureBudget.LoadedTexture loadTexture(String absPath, String context, int maxPixels) {
        var tex = TextureRepository.getEffectTexture(absPath, context, maxPixels);
        if (tex == null || tex.tex <= 0) {
            return null;
        }
        TextureRepository.addRef(absPath);
        return new VfxTextureBudget.LoadedTexture(tex.tex, tex.width, tex.height, tex.vramSize);
    }
}
