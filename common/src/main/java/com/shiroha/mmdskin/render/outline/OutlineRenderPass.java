package com.shiroha.mmdskin.render.outline;

import com.shiroha.mmdskin.render.shader.ToonConfig;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.material.ToonTransparencySettings;
import com.shiroha.mmdskin.render.shader.ToonShaderBase;
import com.shiroha.mmdskin.render.pipeline.transparency.WorldTransparencyPipeline;
import org.lwjgl.opengl.GL46C;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.function.IntPredicate;
import java.util.function.IntFunction;
import com.shiroha.mmdskin.render.effectpack.EffectPackRuntime;
import com.shiroha.mmdskin.render.effectpack.FxEffect;
import com.shiroha.mmdskin.render.effectpack.FxMaterialBinding;
import com.shiroha.mmdskin.render.effectpack.FxMaterialData;
import com.shiroha.mmdskin.render.vfx.VfxMaterialBinding;

/** 集中执行 CPU 与 GPU 蒙皮共用的描边绘制。 */
public final class OutlineRenderPass {
    private static final int SUB_MESH_STRIDE = 20;
    private static final int WHOLE_OUTLINE = 0;
    private static final int BODY_MASK = 1;
    private static final int OUTER_OUTLINE = 2;
    private static final int INNER_OUTLINE = 3;

    private enum DrawPhase { OCCLUSION, BODY_MASK, COLOR }

    @FunctionalInterface
    public interface AlphaResolver {
        // 返回包含材质 morph 和全局透明度的最终 alpha。
        float resolve(int materialId, float baseAlpha);
    }

    @FunctionalInterface
    public interface TextureResolver {
        int resolve(int materialId);
    }

    private OutlineRenderPass() {
    }

    public record Inputs(int positionsBuffer,
                         int normalsBuffer,
                         int uvBuffer,
                         ByteBuffer subMeshData,
                         int subMeshCount,
                         int indexElementSize,
                         int indexType,
                         FloatBuffer projection,
                         FloatBuffer modelView,
                         float modelRootScale,
                         int edgeScaleBuffer) {
        public Inputs(int positionsBuffer,
                      int normalsBuffer,
                      int uvBuffer,
                      ByteBuffer subMeshData,
                      int subMeshCount,
                      int indexElementSize,
                      int indexType,
                      FloatBuffer projection,
                      FloatBuffer modelView,
                      float modelRootScale) {
            this(positionsBuffer, normalsBuffer, uvBuffer, subMeshData, subMeshCount,
                    indexElementSize, indexType, projection, modelView, modelRootScale, 0);
        }
    }

    public static void draw(ToonShaderBase shader, Inputs inputs,
                            AlphaResolver alphaResolver, TextureResolver textureResolver) {
        draw(shader, inputs, alphaResolver, textureResolver, id -> false);
    }

    public static void draw(ToonShaderBase shader, Inputs inputs,
                            AlphaResolver alphaResolver, TextureResolver textureResolver, IntPredicate hairResolver) {
        draw(shader, inputs, alphaResolver, textureResolver, hairResolver, id -> null, false);
    }

    public static void drawModel(ToonShaderBase shader, Inputs inputs,
                                 AlphaResolver alphaResolver, IntFunction<ModelMaterial> materials) {
        drawModel(shader, inputs, alphaResolver, materials, true);
    }

    public static void drawModel(ToonShaderBase shader, Inputs inputs,
                                 AlphaResolver alphaResolver, IntFunction<ModelMaterial> materials,
                                 boolean splitOutline) {
        drawModel(shader, inputs, alphaResolver, materials, splitOutline, true);
    }

    public static void drawModel(ToonShaderBase shader, Inputs inputs,
                                 AlphaResolver alphaResolver, IntFunction<ModelMaterial> materials,
                                 boolean splitOutline, boolean allowSupersampling) {
        draw(shader, inputs, alphaResolver, id -> {
            ModelMaterial material = materials.apply(id);
            return material == null ? 0 : material.tex;
        }, id -> {
            ModelMaterial material = materials.apply(id);
            return material != null && material.isHair();
        }, materials, splitOutline, allowSupersampling);
    }

    private static void draw(ToonShaderBase shader, Inputs inputs,
                             AlphaResolver alphaResolver, TextureResolver textureResolver, IntPredicate hairResolver,
                             IntFunction<ModelMaterial> materials, boolean splitOutline) {
        draw(shader, inputs, alphaResolver, textureResolver, hairResolver, materials, splitOutline, true);
    }

    private static void draw(ToonShaderBase shader, Inputs inputs,
                             AlphaResolver alphaResolver, TextureResolver textureResolver, IntPredicate hairResolver,
                             IntFunction<ModelMaterial> materials, boolean splitOutline, boolean allowSupersampling) {
        int positionLocation = shader.getOutlinePositionLocation();
        int normalLocation = shader.getOutlineNormalLocation();
        int uvLocation = shader.getOutlineUvLocation();
        int edgeScaleLocation = shader.getOutlineEdgeScaleLocation();
        FloatBuffer projection = inputs.projection();
        int projectionStart = projection.position();
        boolean orthographic = Math.abs(projection.get(projectionStart + 11)) < 0.000001f
                && Math.abs(projection.get(projectionStart + 15) - 1.0f) < 0.000001f;
        boolean sharedWorld = WorldTransparencyPipeline.hasWorldQueue();
        boolean bypassSupersampling = sharedWorld || !allowSupersampling;
        try (OutlineCoverage pass = OutlineCoverage.begin(shader.getOutlineColorSlot(), bypassSupersampling)) {
            shader.useOutline();
            shader.setOutlineRegion(WHOLE_OUTLINE);
            shader.setOutlinePremultiplied(pass.isSampled());
            shader.setOutlineAlphaCutoff(0.1f);
            if (positionLocation != -1) {
                GL46C.glEnableVertexAttribArray(positionLocation);
                GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, inputs.positionsBuffer());
                GL46C.glVertexAttribPointer(positionLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
            }
            if (normalLocation != -1) {
                GL46C.glEnableVertexAttribArray(normalLocation);
                GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, inputs.normalsBuffer());
                GL46C.glVertexAttribPointer(normalLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
            }
            if (uvLocation != -1) {
                GL46C.glEnableVertexAttribArray(uvLocation);
                GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, inputs.uvBuffer());
                GL46C.glVertexAttribPointer(uvLocation, 2, GL46C.GL_FLOAT, false, 0, 0);
            }
            boolean edgeScaleArrayBound = edgeScaleLocation != -1 && inputs.edgeScaleBuffer() > 0;
            if (edgeScaleLocation != -1) {
                if (edgeScaleArrayBound) {
                    GL46C.glEnableVertexAttribArray(edgeScaleLocation);
                    GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, inputs.edgeScaleBuffer());
                    GL46C.glVertexAttribPointer(edgeScaleLocation, 1, GL46C.GL_FLOAT, false, 0, 0);
                } else {
                    GL46C.glDisableVertexAttribArray(edgeScaleLocation);
                    GL46C.glVertexAttrib1f(edgeScaleLocation, 1.0f);
                }
            }

            ToonConfig config = ToonConfig.getInstance();
            float width = orthographic ? orthographicWidth(config.getOutlineWidth(), inputs) : config.getOutlineWidth();
            shader.setOutlineProjectionMatrix(inputs.projection());
            shader.setOutlineModelViewMatrix(inputs.modelView());
            try (FxMaterialBinding fx = new FxMaterialBinding(false);
                 VfxMaterialBinding vfx = new VfxMaterialBinding()) {
                if (pass.isSampled() && ToonTransparencySettings.disableDepthSeal()) {
                    pass.beginOcclusion();
                    shader.setOutlineWidth(0);
                    shader.setOutlineOcclusion(true);
                    shader.setOutlineAutoMaterialColor(false);
                    try {
                        drawSubMeshes(shader, inputs, alphaResolver, textureResolver, hairResolver, materials,
                                config, DrawPhase.OCCLUSION, false, null, vfx);
                    } finally {
                        shader.setOutlineOcclusion(false);
                        pass.endOcclusion();
                    }
                }
                boolean autoColor = config.isOutlineMaterialColor();
                shader.setOutlineAutoMaterialColor(autoColor);
                shader.setOutlineColor(config.getOutlineColorR(), config.getOutlineColorG(), config.getOutlineColorB());
                GL46C.glDepthMask(false);
                // 远处外扩衰减为零，场景薄片的背面也会与主体同深度；只让外缘通过背景深度。
                GL46C.glDepthFunc(GL46C.GL_LESS);
                GL46C.glCullFace(GL46C.GL_FRONT);
                GL46C.glEnable(GL46C.GL_CULL_FACE);
                try (OutlineBodyMask mask = splitOutline ? OutlineBodyMask.open(shader) : null) {
                    float innerScale = config.getInnerOutlinePercent() / 100.0f;
                    boolean masked = false;
                    if (mask != null && innerScale < 1.0f) {
                        shader.setOutlineWidth(0);
                        shader.setOutlineRegion(BODY_MASK);
                        masked = mask.capture(shader, () -> drawSubMeshes(shader, inputs, alphaResolver,
                                textureResolver, hairResolver, materials, config, DrawPhase.BODY_MASK, false, null, vfx));
                    }
                    boolean capture = sharedWorld && WorldTransparencyPipeline.prepareModel();
                    shader.setOutlineWidth(width);
                    shader.setOutlineRegion(masked ? OUTER_OUTLINE : WHOLE_OUTLINE);
                    drawSubMeshes(shader, inputs, alphaResolver, textureResolver, hairResolver, materials,
                            config, DrawPhase.COLOR, capture, fx, vfx);
                    if (masked && innerScale > 0.0f) {
                        shader.setOutlineWidth(width * innerScale);
                        shader.setOutlineRegion(INNER_OUTLINE);
                        drawSubMeshes(shader, inputs, alphaResolver, textureResolver, hairResolver, materials,
                                config, DrawPhase.COLOR, capture, fx, vfx);
                    }
                } finally {
                    shader.setOutlineRegion(WHOLE_OUTLINE);
                    shader.setOutlineBodyMask(0, 0, 0);
                }
            } finally {
                if (edgeScaleArrayBound) {
                    GL46C.glDisableVertexAttribArray(edgeScaleLocation);
                    GL46C.glVertexAttrib1f(edgeScaleLocation, 1.0f);
                }
            }
            pass.composite();
        }
    }

    private static float orthographicWidth(float width, Inputs inputs) {
        FloatBuffer matrix = inputs.modelView();
        int start = matrix.position();
        float x = matrix.get(start), y = matrix.get(start + 1), z = matrix.get(start + 2);
        float viewScale = (float) Math.sqrt(x * x + y * y + z * z);
        float rootScale = Math.abs(inputs.modelRootScale());
        if (!Float.isFinite(viewScale) || !Float.isFinite(rootScale) || rootScale == 0.0f) return 0.0f;
        // 只补偿 GUI 额外缩放，保留世界基础宽度与人物大小的比例。
        return width * (viewScale / rootScale);
    }

    private static void drawSubMeshes(ToonShaderBase shader, Inputs inputs, AlphaResolver alphaResolver,
                                      TextureResolver textureResolver, IntPredicate hairResolver,
                                      IntFunction<ModelMaterial> materials, ToonConfig config,
                                      DrawPhase phase, boolean sharedWorld, FxMaterialBinding fx,
                                      VfxMaterialBinding vfx) {
        ByteBuffer data = inputs.subMeshData();
        boolean autoColor = phase == DrawPhase.COLOR && config.isOutlineMaterialColor();
        var runtime = EffectPackRuntime.active();
        boolean stylePackActive = phase == DrawPhase.COLOR && runtime != null && runtime.enabled() && runtime.program().hasStylePack();
        for (int i = 0; i < inputs.subMeshCount(); i++) {
            int base = i * SUB_MESH_STRIDE;
            // 私有遮挡缓冲也只能收集当前可见的子网格；offset 16 是 Rust 侧 isVisible。
            if (data.get(base + 16) == 0) continue;
            // Toon 是模型级外壳描边；部分模型的所有材质都没有 PMX edge 标志。
            if (phase == DrawPhase.OCCLUSION) {
                if (data.get(base + 17) != 0) GL46C.glDisable(GL46C.GL_CULL_FACE);
                else { GL46C.glEnable(GL46C.GL_CULL_FACE); GL46C.glCullFace(GL46C.GL_BACK); }
            }
            int materialId = data.getInt(base);
            ModelMaterial material = materials.apply(materialId);
            if (phase != DrawPhase.BODY_MASK && material != null && material.isFacialFeature()) continue;
            float alpha = alphaResolver.resolve(materialId, data.getFloat(base + 12));
            var coverage = coverage(alpha, runtime == null ? null
                    : runtime.materialEffect(materialId, material == null ? "" : material.name));
            alpha = coverage.alpha();
            if (alpha < 0.001f) continue;
            float cutoff = hairResolver.test(materialId) ? config.getHairAlphaCutoff() : config.getAlphaCutoff();
            // 主体裁掉的像素不留下描边；保留原贴图遮罩的 0.1 下限。
            shader.setOutlineAlphaCutoff(phase == DrawPhase.COLOR ? Math.max(0.1f, cutoff / alpha)
                    : Math.max(0.001f, cutoff) / alpha);
            // 无纹理材质沿用实心遮罩，不采样上一材质的残留绑定。
            int texture = coverage.textureAlpha() ? textureResolver.resolve(materialId) : 0;
            shader.setOutlineUseTextureAlpha(texture > 0);
            GL46C.glActiveTexture(GL46C.GL_TEXTURE0);
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, Math.max(0, texture));
            if (fx != null && phase == DrawPhase.COLOR) {
                fx.apply(FxMaterialData.capture(materialId, material == null ? "" : material.name));
            }
            // Dissolve cutout MUST apply across ALL 3 DrawPhases (OCCLUSION, BODY_MASK, COLOR).
            if (vfx != null) {
                vfx.apply(materialId);
            }
            if (phase == DrawPhase.COLOR) {
                shader.setOutlineSkinMaterial(material != null && material.isSkin());
            }
            if (autoColor || stylePackActive) {
                float[] diff = material == null ? null : material.diffuse;
                if (diff != null && diff.length >= 3) {
                    shader.setOutlineMaterialDiffuse(diff[0], diff[1], diff[2]);
                } else {
                    shader.setOutlineMaterialDiffuse(1.0f, 1.0f, 1.0f);
                }
            }
            shader.setOutlineAlpha(alpha);
            try (var capture = sharedWorld ? WorldTransparencyPipeline.capture() : null) {
                GL46C.glDrawElements(GL46C.GL_TRIANGLES, data.getInt(base + 8), inputs.indexType(),
                        (long) data.getInt(base + 4) * inputs.indexElementSize());
            }
        }
    }

    record Coverage(float alpha, boolean textureAlpha) { }

    static Coverage coverage(float materialAlpha, FxEffect effect) {
        var channel = effect == null ? null : effect.channels().get("ALPHA");
        if (channel != null && channel.source() == 0)
            return new Coverage(Math.max(0, Math.min(1, materialAlpha * channel.value()[0])), false);
        return new Coverage(materialAlpha, true);
    }
}
