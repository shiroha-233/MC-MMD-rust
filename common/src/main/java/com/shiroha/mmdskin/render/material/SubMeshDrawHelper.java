package com.shiroha.mmdskin.render.material;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.render.pipeline.TranslucentDiagnostics;
import com.shiroha.mmdskin.render.pipeline.transparency.WorldTransparencyPipeline;
import org.lwjgl.opengl.GL46C;

import java.nio.ByteBuffer;

/**
 * 子网格绘制公共逻辑。
 */
public final class SubMeshDrawHelper {

    private static final int SUB_MESH_STRIDE = 20;

    private SubMeshDrawHelper() {
    }

    public static boolean hasAnySkinOrNeonGlow(ByteBuffer data, int count, ModelMaterial[] materials,
                                               AlphaResolver alphaResolver, ByteBuffer morphs) {
        DrawMaterialCache cache = new DrawMaterialCache(materials, morphs, alphaResolver, null);
        for (int submesh = 0; submesh < count; submesh++) {
            int base = submesh * SUB_MESH_STRIDE;
            int materialId = data.getInt(base);
            if (data.get(base + 16) == 0 || data.getInt(base + 8) <= 0
                    || materialId < 0 || materialId >= materials.length) continue;
            ModelMaterial material = materials[materialId];
            if (material == null) continue;
            MaterialRenderState state = cache.resolve(materialId, data.getFloat(base + 12));
            if (state.alpha < 0.001f) continue;
            if (material.isSkin()) return true;
            var style = cache.effect(materialId).resolvedStyle();
            if (style != null && style.categoryCode() == 9 && style.emissiveBoost() > 0.0f) return true;
        }
        return false;
    }

    public static boolean hasAnyStyleHair(ByteBuffer data, int count, ModelMaterial[] materials,
                                          AlphaResolver alphaResolver, ByteBuffer morphs) {
        DrawMaterialCache cache = new DrawMaterialCache(materials, morphs, alphaResolver, null);
        for (int submesh = 0; submesh < count; submesh++) {
            int base = submesh * SUB_MESH_STRIDE;
            int materialId = data.getInt(base);
            if (data.get(base + 16) == 0 || data.getInt(base + 8) <= 0
                    || materialId < 0 || materialId >= materials.length) continue;
            ModelMaterial material = materials[materialId];
            if (material == null) continue;
            MaterialRenderState state = cache.resolve(materialId, data.getFloat(base + 12));
            if (state.alpha < 0.001f) continue;
            if (material.isHair()) return true;
            var style = cache.effect(materialId).resolvedStyle();
            if (style != null && style.categoryCode() == 3) return true;
        }
        return false;
    }

    public static boolean hasAnyStyleThroughHair(ByteBuffer data, int count, ModelMaterial[] materials,
                                                 AlphaResolver alphaResolver, ByteBuffer morphs) {
        DrawMaterialCache cache = new DrawMaterialCache(materials, morphs, alphaResolver, null);
        for (int submesh = 0; submesh < count; submesh++) {
            int base = submesh * SUB_MESH_STRIDE;
            int materialId = data.getInt(base);
            if (data.get(base + 16) == 0 || data.getInt(base + 8) <= 0
                    || materialId < 0 || materialId >= materials.length) continue;
            ModelMaterial material = materials[materialId];
            if (material == null) continue;
            MaterialRenderState state = cache.resolve(materialId, data.getFloat(base + 12));
            if (state.alpha < 0.001f) continue;
            var style = cache.effect(materialId).resolvedStyle();
            if (style != null && style.throughHairAlpha() > 0.0f) return true;
        }
        return false;
    }

    public static void drawSkinGlow(ByteBuffer data, int count, int indexElementSize, int indexType,
                                    TextureResolver textures, AlphaResolver alphaResolver,
                                    ModelMaterial[] materials, ByteBuffer morphs, boolean depthOnly) {
        DrawMaterialCache cache = new DrawMaterialCache(materials, morphs, alphaResolver, textures);
        if (!depthOnly) {
            boolean anyGlow = false;
            for (int submesh = 0; submesh < count; submesh++) {
                int base = submesh * SUB_MESH_STRIDE;
                int materialId = data.getInt(base);
                if (data.get(base + 16) == 0 || data.getInt(base + 8) <= 0
                        || materialId < 0 || materialId >= materials.length) continue;
                MaterialRenderState material = cache.resolve(materialId, data.getFloat(base + 12));
                if (material.alpha < 0.001f) continue;
                var style = cache.effect(materialId).resolvedStyle();
                if (materials[materialId].isSkin()
                        || (style != null && style.categoryCode() == 9 && style.emissiveBoost() > 0.0f)) {
                    anyGlow = true;
                    break;
                }
            }
            if (!anyGlow) return;
        }
        var runtime = com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.active();
        boolean bindEffects = !depthOnly || (runtime != null && runtime.hasExternalAlpha());
        try (MaterialShaderBinding binding = new MaterialShaderBinding();
             var effects = bindEffects ? new com.shiroha.mmdskin.render.effectpack.FxMaterialBinding(false, false) : null;
             var vfx = new com.shiroha.mmdskin.render.vfx.VfxMaterialBinding()) {
            for (int submesh = 0; submesh < count; submesh++) {
                int base = submesh * SUB_MESH_STRIDE;
                int materialId = data.getInt(base);
                if (data.get(base + 16) == 0 || data.getInt(base + 8) <= 0
                        || materialId < 0 || materialId >= materials.length) continue;
                MaterialRenderState material = cache.resolve(materialId, data.getFloat(base + 12));
                if (material.alpha < 0.001f) continue;
                var effect = cache.effect(materialId);
                var style = effect.resolvedStyle();
                boolean styleNeon = style != null && style.categoryCode() == 9 && style.emissiveBoost() > 0.0f;
                // The occlusion pass needs all geometry, including hair and clothing.
                if (!depthOnly && !materials[materialId].isSkin() && !styleNeon) continue;
                binding.apply(material, 0);
                if (effects != null) effects.apply(effect);
                vfx.apply(materialId);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, cache.texture(materialId));
                if (data.get(base + 17) != 0) GL46C.glDisable(GL46C.GL_CULL_FACE);
                else {
                    GL46C.glEnable(GL46C.GL_CULL_FACE);
                    GL46C.glCullFace(GL46C.GL_BACK);
                }
                GL46C.glDrawElements(GL46C.GL_TRIANGLES, data.getInt(base + 8), indexType,
                        (long) data.getInt(base + 4) * indexElementSize);
            }
        }
    }

    public static void drawStyleHairDepth(ByteBuffer data, int count, int indexElementSize, int indexType,
                                          TextureResolver textures, AlphaResolver alphaResolver,
                                          ModelMaterial[] materials, ByteBuffer morphs) {
        DrawMaterialCache cache = new DrawMaterialCache(materials, morphs, alphaResolver, textures);
        boolean anyHair = false;
        for (int submesh = 0; submesh < count; submesh++) {
            int base = submesh * SUB_MESH_STRIDE;
            int materialId = data.getInt(base);
            if (data.get(base + 16) == 0 || data.getInt(base + 8) <= 0
                    || materialId < 0 || materialId >= materials.length) continue;
            MaterialRenderState material = cache.resolve(materialId, data.getFloat(base + 12));
            if (material.alpha < 0.001f) continue;
            var style = cache.effect(materialId).resolvedStyle();
            if (materials[materialId].isHair() || (style != null && style.categoryCode() == 3)) {
                anyHair = true;
                break;
            }
        }
        if (!anyHair) return;
        var runtime = com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.active();
        boolean bindEffects = runtime != null && runtime.hasExternalAlpha();
        try (MaterialShaderBinding binding = new MaterialShaderBinding();
             var effects = bindEffects ? new com.shiroha.mmdskin.render.effectpack.FxMaterialBinding(false, false) : null;
             var vfx = new com.shiroha.mmdskin.render.vfx.VfxMaterialBinding()) {
            for (int submesh = 0; submesh < count; submesh++) {
                int base = submesh * SUB_MESH_STRIDE;
                int materialId = data.getInt(base);
                if (data.get(base + 16) == 0 || data.getInt(base + 8) <= 0
                        || materialId < 0 || materialId >= materials.length) continue;
                MaterialRenderState material = cache.resolve(materialId, data.getFloat(base + 12));
                if (material.alpha < 0.001f) continue;
                var effect = cache.effect(materialId);
                var style = effect.resolvedStyle();
                if (!materials[materialId].isHair() && (style == null || style.categoryCode() != 3)) continue;
                binding.apply(material, 0);
                if (effects != null) effects.apply(effect);
                vfx.apply(materialId);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, cache.texture(materialId));
                if (data.get(base + 17) != 0) GL46C.glDisable(GL46C.GL_CULL_FACE);
                else {
                    GL46C.glEnable(GL46C.GL_CULL_FACE);
                    GL46C.glCullFace(GL46C.GL_BACK);
                }
                GL46C.glDrawElements(GL46C.GL_TRIANGLES, data.getInt(base + 8), indexType,
                        (long) data.getInt(base + 4) * indexElementSize);
            }
        }
    }

    public static void drawStyleThroughHair(ByteBuffer data, int count, int indexElementSize, int indexType,
                                            TextureResolver textures, AlphaResolver alphaResolver,
                                            ModelMaterial[] materials, ByteBuffer morphs) {
        var runtime = com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.active();
        if (runtime == null || !runtime.enabled() || !runtime.program().hasStyleThroughHair()
                || !com.shiroha.mmdskin.render.outline.StyleDepthPass.currentHairCapture().valid()) {
            return;
        }
        DrawMaterialCache cache = new DrawMaterialCache(materials, morphs, alphaResolver, textures);
        boolean anyThroughHair = false;
        for (int submesh = 0; submesh < count; submesh++) {
            int base = submesh * SUB_MESH_STRIDE;
            int materialId = data.getInt(base);
            if (data.get(base + 16) == 0 || data.getInt(base + 8) <= 0
                    || materialId < 0 || materialId >= materials.length) continue;
            MaterialRenderState material = cache.resolve(materialId, data.getFloat(base + 12));
            if (material.alpha < 0.001f) continue;
            var style = cache.effect(materialId).resolvedStyle();
            if (style != null && style.throughHairAlpha() > 0.0f) {
                anyThroughHair = true;
                break;
            }
        }
        if (!anyThroughHair) return;
        boolean previousDepthMask = GL46C.glGetBoolean(GL46C.GL_DEPTH_WRITEMASK);
        boolean previousBlend = GL46C.glIsEnabled(GL46C.GL_BLEND);
        GL46C.glDepthFunc(GL46C.GL_GEQUAL);
        GL46C.glDepthMask(false);
        GL46C.glEnable(GL46C.GL_BLEND);
        try (MaterialShaderBinding binding = new MaterialShaderBinding();
             var effects = new com.shiroha.mmdskin.render.effectpack.FxMaterialBinding(false);
             var vfx = new com.shiroha.mmdskin.render.vfx.VfxMaterialBinding()) {
            for (int submesh = 0; submesh < count; submesh++) {
                int base = submesh * SUB_MESH_STRIDE;
                int materialId = data.getInt(base);
                if (data.get(base + 16) == 0 || data.getInt(base + 8) <= 0
                        || materialId < 0 || materialId >= materials.length) continue;
                MaterialRenderState material = cache.resolve(materialId, data.getFloat(base + 12));
                if (material.alpha < 0.001f) continue;
                var effect = cache.effect(materialId);
                var style = effect.resolvedStyle();
                if (style == null || style.throughHairAlpha() <= 0.0f) continue;
                binding.apply(material, 0);
                effects.apply(effect);
                vfx.apply(materialId);
                effects.setThroughHairAlpha(style.throughHairAlpha());
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, cache.texture(materialId));
                if (data.get(base + 17) != 0) GL46C.glDisable(GL46C.GL_CULL_FACE);
                else {
                    GL46C.glEnable(GL46C.GL_CULL_FACE);
                    GL46C.glCullFace(GL46C.GL_BACK);
                }
                GL46C.glDrawElements(GL46C.GL_TRIANGLES, data.getInt(base + 8), indexType,
                        (long) data.getInt(base + 4) * indexElementSize);
            }
            effects.setThroughHairAlpha(0.0f);
        } finally {
            GL46C.glDepthFunc(GL46C.GL_LEQUAL);
            GL46C.glDepthMask(previousDepthMask);
            if (!previousBlend) GL46C.glDisable(GL46C.GL_BLEND);
            RenderSystem.enableCull();
        }
    }

    @FunctionalInterface
    public interface TextureResolver {
        int resolve(int materialId);
    }

    @FunctionalInterface
    public interface AlphaResolver {
        float resolve(int materialId, float baseAlpha);
    }

    public static void draw(ByteBuffer subMeshDataBuf,
                            int subMeshCount,
                            int indexElementSize,
                            int indexType,
                            TextureResolver textureResolver,
                            AlphaResolver alphaResolver,
                            ModelMaterial[] materials,
                            ByteBuffer materialMorphs,
                            boolean shadowPass,
                            java.util.function.IntConsumer beforeDraw) {
        draw(subMeshDataBuf,subMeshCount,indexElementSize,indexType,textureResolver,alphaResolver,
                materials,materialMorphs,shadowPass,beforeDraw,null,null);
    }

    /**
     * Sorted batches can merge materials with equal effective shader state. Additional
     * material-dependent callback state must also be represented in TranslucentDrawOrder's batch key.
     */
    public static void draw(ByteBuffer subMeshDataBuf, int subMeshCount, int indexElementSize, int indexType,
                            TextureResolver textureResolver, AlphaResolver alphaResolver,
                            ModelMaterial[] materials, ByteBuffer materialMorphs, boolean shadowPass,
                            java.util.function.IntConsumer beforeDraw, TranslucentDrawOrder order,
                            TranslucentDrawOrder.Inputs geometry) {
        draw(subMeshDataBuf, subMeshCount, indexElementSize, indexType, textureResolver, alphaResolver,
                materials, materialMorphs, shadowPass, beforeDraw, order, geometry, false, false);
    }

    public static void draw(ByteBuffer subMeshDataBuf, int subMeshCount, int indexElementSize, int indexType,
                            TextureResolver textureResolver, AlphaResolver alphaResolver,
                            ModelMaterial[] materials, ByteBuffer materialMorphs, boolean shadowPass,
                            java.util.function.IntConsumer beforeDraw, TranslucentDrawOrder order,
                            TranslucentDrawOrder.Inputs geometry, boolean guiScene, boolean paperDoll) {
        RenderSystem.activeTexture(GL46C.GL_TEXTURE0);
        int lastBoundTexture = -1;
        boolean previousDepthMask = GL46C.glGetBoolean(GL46C.GL_DEPTH_WRITEMASK);
        boolean hasTranslucentDraws = false;
        int originalIndices=GL46C.glGetInteger(GL46C.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        DrawMaterialCache materialCache = new DrawMaterialCache(materials, materialMorphs, alphaResolver, textureResolver);
        var fxRuntime = com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.active();
        boolean hasExternalAlpha = fxRuntime != null && fxRuntime.hasExternalAlpha();
        boolean opaqueShadow = shadowPass && ConfigManager.isShadowOpaque();
        boolean anyAlphaSource = !shadowPass && hasAnyAlphaSource(subMeshDataBuf, subMeshCount, materials, materialCache);
        try (ShadowTextureAlpha shadowAlpha = opaqueShadow ? new ShadowTextureAlpha() : null;
             EntityPixelAlphaPass pixels = (shadowPass || anyAlphaSource) ? EntityPixelAlphaPass.begin(shadowPass) : null;
             ShadowFxAlphaBinding shadowEffects = new ShadowFxAlphaBinding(shadowPass && !opaqueShadow);
             MaterialShaderBinding binding = new MaterialShaderBinding();
             SphereTextureBinding sphere = new SphereTextureBinding(shadowPass || !hasSphere(materials));
             var effects = new com.shiroha.mmdskin.render.effectpack.FxMaterialBinding(shadowPass);
             var vfxBinding = shadowPass ? null : new com.shiroha.mmdskin.render.vfx.VfxMaterialBinding()) {
            // Compute this once instead of scanning every submesh for each render-policy branch.
            boolean translucent = anyAlphaSource && !binding.disablesTransparency()
                    && hasTranslucency(subMeshDataBuf, subMeshCount, materials, materialCache);
            boolean toon = binding.isToon();
            // The program-cloning OIT queue and its per-draw uniform/readback barriers
            // must not run when the game's vanilla/Iris material shader is active.
            boolean sharedWorld = translucent && toon && WorldTransparencyPipeline.prepareModel();
            boolean classicDepthPrepass = translucent && toon && !sharedWorld
                    && WorldTransparencyPipeline.classicDepthPrepass();
            boolean worldFallback = translucent && !sharedWorld && !classicDepthPrepass
                    && WorldTransparencyPipeline.worldFallback(sharedWorld);
            try (ToonTransparencyLayers layers = !guiScene && translucent && toon && !sharedWorld
                     ? ToonTransparencyLayers.begin() : null) {
            boolean forceOpaque = !shadowPass && (binding.disablesTransparency() || !anyAlphaSource);
            // The compute renderer has no CPU positions. Without a Toon batch shader,
            // triangle sorting downloads animated vertices every frame and stalls the GPU.
            // Keep the old sorting path available when exact per-triangle ordering matters.
            boolean allowReadback = !Boolean.getBoolean("mmdskin.fastPlainShaderTransparency");
            // StylePack 禁用 TranslucentBatchShader：在 4 层像素剥离已启用或纸娃娃 HUD 上跳过 CPU 排序/GPU 回读与碎批次拆分。
            boolean batchUnavailable = com.shiroha.mmdskin.render.shader.TranslucentBatchShader.current() == null;
            boolean skipUnbatchedSort = batchUnavailable && (layers != null || paperDoll);
            boolean vfxBatchSplit = !shadowPass && com.shiroha.mmdskin.render.vfx.VfxMaterialScope.hasNonOpacityOverride();
            if (vfxBatchSplit) {
                com.shiroha.mmdskin.render.vfx.VfxRenderCoordinator.recordBatchSplit();
            }
            boolean sorted=!sharedWorld && !forceOpaque && !shadowPass && !vfxBatchSplit && order!=null && geometry!=null
                    && !skipUnbatchedSort
                    && TransparencyPassPolicy.useSortedSubmission(toon, geometry.positions() != null, allowReadback)
                    && order.prepare(geometry,subMeshDataBuf,subMeshCount,indexElementSize,materials,materialMorphs,
                    alphaResolver,textureResolver,materialCache);
            long submitTimer = TranslucentDiagnostics.startTimer();
            try {
            // 不透明部分先写深度；半透明三角形跨材质由远到近混合。
                // Toon 对同一贴图的实心与半透明像素也分开，避免黑睫毛的实心部分丢失遮挡。
                int passCount = TransparencyPassPolicy.passCount(shadowPass, forceOpaque, sharedWorld,
                        classicDepthPrepass, worldFallback, toon, ToonTransparencySettings.disableDepthSeal() || paperDoll);
                boolean previousColorMask = GL46C.glGetBoolean(GL46C.GL_COLOR_WRITEMASK);
                for (int pass = 0; pass < passCount; pass++) {
                    if (pass == 2 && !hasTranslucentDraws) break;
                    int stages = pass == 1 && layers != null ? layers.layers() * 2 + 1 : 1;
                    for (int stage = 0; stage < stages; stage++) {
                        long passDraws = 0;
                        // 保留半透明层间混合，再补覆盖深度，避免后画的云穿过模型。
                        boolean depthOnly = classicDepthPrepass && pass == 1;
                        boolean translucentColor = classicDepthPrepass && pass == 2;
                        RenderSystem.depthMask(!(!depthOnly && (pass == 1 || translucentColor)));
                        if (depthOnly) GL46C.glColorMask(false, false, false, false);
                        else GL46C.glColorMask(previousColorMask, previousColorMask, previousColorMask, previousColorMask);
                        boolean layerStageStarted = false;
                        boolean stageCompleted = false;
                        if (pass == 1 && layers != null) {
                            if (stage < layers.layers()) layers.beginPeel(stage);
                            else if (stage == layers.layers()) layers.beginTail();
                            else layers.beginLayer(stages - stage - 1);
                            layerStageStarted = true;
                        }
                        // 已选中的像素层无需三角形排序，按原材质提交以限制 draw 数。
                        boolean ordered=pass==1 && sorted
                                && (layers == null || stage == layers.layers());
                        ByteBuffer draws;
                        int drawCount;
                        // 批量材质表与排序索引必须使用同一三角形顺序。
                        GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, ordered ? order.indexBuffer() : originalIndices);
                        try (MaterialDepthSeal seal = pass == 2 && !classicDepthPrepass && !worldFallback ? new MaterialDepthSeal() : null) {
                            if (ordered) {
                                int batchDraws = order.submitBatch(materials, materialCache);
                                if (batchDraws >= 0) {
                                    passDraws = batchDraws;
                                    hasTranslucentDraws = batchDraws > 0;
                                    stageCompleted = true;
                                    continue;
                                }
                                // 保留 CPU 排序；GPU 晚期回退时补建同帧的 CPU 排序。
                                GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, originalIndices);
                                ordered = order.prepareCompatibility(geometry, subMeshDataBuf, subMeshCount,
                                        indexElementSize, materials, materialMorphs, alphaResolver, textureResolver, materialCache);
                                TranslucentDiagnostics.add(TranslucentDiagnostics.Counter.BATCH_FALLBACK, 1);
                            }
                            draws = ordered ? order.submeshes() : subMeshDataBuf;
                            drawCount = ordered ? order.drawCount() : subMeshCount;
                            GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, ordered ? order.indexBuffer() : originalIndices);
                            for (int i = 0; i < drawCount; ++i) {
                                int base = i * SUB_MESH_STRIDE;
                                int materialId = draws.getInt(base);
                                int beginIndex = draws.getInt(base + 4);
                                int vertexCount = draws.getInt(base + 8);
                                float alpha = draws.getFloat(base + 12);
                                boolean visible = draws.get(base + 16) != 0;
                                boolean bothFace = draws.get(base + 17) != 0;

                                if (!visible || vertexCount <= 0 || materialId < 0 || materialId >= materials.length) {
                                    continue;
                                }
                                ModelMaterial material = materials[materialId];
                                MaterialRenderState state = materialCache.resolve(materialId, alpha);
                                boolean fxAlpha = !shadowPass && materialCache.effect(materialId).externalAlpha();
                                if (state.alpha < 0.001f) continue;
                                // 阴影由宿主 shader 按纹理 alpha 裁切，混合贴图不能整材质排除。
                                boolean vfxPropAlpha = !shadowPass && (com.shiroha.mmdskin.render.vfx.VfxMaterialScope.isForcedAlphaProp()
                                        || com.shiroha.mmdskin.render.vfx.VfxMaterialScope.isAdditiveProp());
                                boolean vfxPropAdditive = !shadowPass && com.shiroha.mmdskin.render.vfx.VfxMaterialScope.isAdditiveProp();
                                if (vfxPropAdditive && pass != 1) continue;
                                if (vfxPropAlpha && pass == 0) continue;
                                if (!shadowPass && !forceOpaque) {
                                    if (binding.splitsTextureAlpha()) {
                                        if (pass == 0 && state.alpha < MaterialRenderState.OPAQUE_ALPHA) continue;
                                        if ((pass == 1 || pass == 2) && state.alpha >= MaterialRenderState.OPAQUE_ALPHA && !material.hasAlpha && !fxAlpha && !vfxPropAlpha) continue;
                                        if (!classicDepthPrepass && pass == 2 && state.alpha >= MaterialRenderState.OPAQUE_ALPHA && !material.hasTranslucentPixels && !fxAlpha && !vfxPropAlpha) continue;
                                    } else {
                                        boolean materialTranslucent = state.alpha < MaterialRenderState.OPAQUE_ALPHA || material.hasTranslucentPixels || vfxPropAlpha;
                                        if (materialTranslucent != (pass != 0)) continue;
                                    }
                                }
                                // 混合结束后为可见半透明像素补深度，阻挡后画的描边与云；
                                // 透明孔洞仍由当前 shader 的 alpha 裁切保留。
                                int alphaPass = shadowPass ? 0
                                        : pass == 0 ? 1
                                        : pass == 2 && !classicDepthPrepass && !sharedWorld && !worldFallback ? 0 : 2;
                                boolean peelStage = pass == 1 && layers != null && stage < layers.layers();
                                binding.apply(state, alphaPass, opaqueShadow ? 1.0f : state.alpha);
                                if (!peelStage) {
                                    sphere.apply(material, state);
                                    if (!shadowPass) {
                                        effects.apply(materialCache.effect(materialId));
                                        if (vfxBinding != null) vfxBinding.apply(materialId);
                                    }
                                } else if (!shadowPass && (hasExternalAlpha || vfxBinding != null)) {
                                    if (hasExternalAlpha) effects.apply(materialCache.effect(materialId));
                                    if (vfxBinding != null) vfxBinding.apply(materialId);
                                }

                                if (bothFace) {
                                    RenderSystem.disableCull();
                                } else {
                                    RenderSystem.enableCull();
                                }

                                int textureId = materialCache.texture(materialId);
                                if (textureId != lastBoundTexture) {
                                    RenderSystem.setShaderTexture(0, textureId);
                                    RenderSystem.bindTexture(0);
                                    RenderSystem.bindTexture(textureId);
                                    lastBoundTexture = textureId;
                                }
                                if (shadowAlpha != null) shadowAlpha.apply(textureId);
                                if (shadowPass && !opaqueShadow) shadowEffects.apply(materialId, material.name);

                                beforeDraw.accept(materialId);
                                if (pass == 1 || (pass == 2 && classicDepthPrepass)) hasTranslucentDraws = true;
                                long startPos = (long) beginIndex * (ordered?4:indexElementSize);
                                // Upload all material uniforms to their owning program before binding its capture clone.
                                boolean useImmediateAdditive = vfxPropAdditive && pass == 1 && !sharedWorld;
                                if (useImmediateAdditive) {
                                    int drawBuf0 = GL46C.glGetInteger(GL46C.GL_DRAW_BUFFER0);
                                    if (drawBuf0 == GL46C.GL_NONE) {
                                        com.shiroha.mmdskin.render.vfx.VfxRenderCoordinator.recordUnverifiedTarget("additive_prop");
                                        continue;
                                    }
                                    try (var guard = com.shiroha.mmdskin.render.vfx.VfxGlStateGuard.push(1, 0, 1)) {
                                        GL46C.glDepthMask(false);
                                        GL46C.glEnablei(GL46C.GL_BLEND, 0);
                                        GL46C.glBlendEquationSeparatei(0, GL46C.GL_FUNC_ADD, GL46C.GL_FUNC_ADD);
                                        GL46C.glBlendFuncSeparatei(0, GL46C.GL_SRC_ALPHA, GL46C.GL_ONE, GL46C.GL_ZERO, GL46C.GL_ONE);
                                        GL46C.glColorMaski(0, true, true, true, false);
                                        GL46C.glDrawElements(GL46C.GL_TRIANGLES, vertexCount, ordered?GL46C.GL_UNSIGNED_INT:indexType, startPos);
                                    }
                                } else {
                                    try (WorldTransparencyPipeline.Capture capture = sharedWorld && pass == 1
                                            ? (vfxPropAdditive
                                                    ? WorldTransparencyPipeline.captureAdditive()
                                                    : WorldTransparencyPipeline.capture())
                                            : null) {
                                        GL46C.glDrawElements(GL46C.GL_TRIANGLES, vertexCount, ordered?GL46C.GL_UNSIGNED_INT:indexType, startPos);
                                    }
                                }
                                passDraws++;
                            }
                            stageCompleted = true;
                        } finally {
                            if (layerStageStarted) {
                                if (stage < layers.layers()) layers.endPeel();
                                else layers.endStage(stageCompleted);
                            }
                            TranslucentDiagnostics.add(
                                    shadowPass ? TranslucentDiagnostics.Counter.DRAW_SHADOW
                                            : pass == 0 ? TranslucentDiagnostics.Counter.DRAW_OPAQUE
                                            : pass == 1 ? TranslucentDiagnostics.Counter.DRAW_TRANSLUCENT
                                            : TranslucentDiagnostics.Counter.DRAW_DEPTH_SEAL,
                                    passDraws);
                        }
                        }
                }
                GL46C.glColorMask(previousColorMask, previousColorMask, previousColorMask, previousColorMask);
            } finally {
                TranslucentDiagnostics.endTimer(TranslucentDiagnostics.Stage.SUBMIT, submitTimer);
            }
            }
        } finally {
            GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER,originalIndices);
            RenderSystem.depthMask(previousDepthMask);
            // 恢复默认的面剔除状态，防止污染后续实体渲染。
            RenderSystem.enableCull();
        }
    }

    static boolean hasAnyAlphaSource(ByteBuffer source, int count, ModelMaterial[] materials,
                                     DrawMaterialCache cache) {
        for (int i = 0; i < count; i++) {
            int base = i * SUB_MESH_STRIDE, id = source.getInt(base);
            if (source.get(base + 16) == 0 || source.getInt(base + 8) <= 0
                    || id < 0 || id >= materials.length) continue;
            ModelMaterial material = materials[id];
            if (material == null) continue;
            float alpha = cache.resolve(id, source.getFloat(base + 12)).alpha;
            if (alpha < 0.001f) continue;
            if (alpha < MaterialRenderState.OPAQUE_ALPHA || material.hasAlpha
                    || material.hasTranslucentPixels || cache.effect(id).externalAlpha()
                    || vfxForcesAlpha(id)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasTranslucency(ByteBuffer source, int count, ModelMaterial[] materials,
                                           DrawMaterialCache cache) {
        for (int i = 0; i < count; i++) {
            int base = i * SUB_MESH_STRIDE, id = source.getInt(base);
            if (source.get(base + 16) == 0 || source.getInt(base + 8) <= 0
                    || id < 0 || id >= materials.length) continue;
            float alpha = cache.resolve(id, source.getFloat(base + 12)).alpha;
            if (alpha >= 0.001f && (alpha < MaterialRenderState.OPAQUE_ALPHA
                    || materials[id].hasTranslucentPixels || cache.effect(id).externalAlpha()
                    || com.shiroha.mmdskin.render.vfx.VfxMaterialScope.isForcedAlphaProp()
                    || com.shiroha.mmdskin.render.vfx.VfxMaterialScope.isAdditiveProp())) return true;
        }
        return false;
    }

    private static boolean vfxForcesAlpha(int materialId) {
        if (com.shiroha.mmdskin.render.vfx.VfxMaterialScope.isForcedAlphaProp()
                || com.shiroha.mmdskin.render.vfx.VfxMaterialScope.isAdditiveProp()) {
            return true;
        }
        var vfx = com.shiroha.mmdskin.render.vfx.VfxMaterialScope.resolve(materialId);
        return vfx != null && vfx.forcesAlphaSource();
    }

    private static boolean hasSphere(ModelMaterial[] materials) {
        // 没有球面层的模型不做额外的采样器枚举和纹理状态查询。
        for (ModelMaterial material : materials) {
            if (material != null && material.sphereTex > 0
                    && (material.sphereMode == 1 || material.sphereMode == 2)) return true;
        }
        return false;
    }

}
