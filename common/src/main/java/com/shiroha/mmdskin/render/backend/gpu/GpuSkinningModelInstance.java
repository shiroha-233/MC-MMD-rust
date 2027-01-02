package com.shiroha.mmdskin.render.backend.gpu;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.material.TranslucentDrawOrder;
import com.shiroha.mmdskin.render.material.ViewTranslucentOrders;
import com.shiroha.mmdskin.render.material.MaterialTextureLoader;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.render.shader.ShaderConstants;
import com.shiroha.mmdskin.render.shader.SkinningComputeShader;
import com.shiroha.mmdskin.render.shader.ToonConfig;
import com.shiroha.mmdskin.render.shader.ToonShaderCpu;
import com.shiroha.mmdskin.texture.runtime.TextureRepository;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.entity.Entity;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;

/** 文件职责：承载 GPU skinning 模型实例状态。 */
public class GpuSkinningModelInstance extends BaseModelInstance {
    final ViewTranslucentOrders translucentOrders = new ViewTranslucentOrders();
    TranslucentDrawOrder currentTranslucentOrder;
    com.shiroha.mmdskin.render.pipeline.RenderPerformanceProfiler.Scene currentProfileScene;
    static volatile SkinningComputeShader computeShader;
    static volatile ToonShaderCpu toonShaderCpu;
    static final ToonConfig toonConfig = ToonConfig.getInstance();

    final List<ImmutableGpuBufferPool.Lease> staticBuffers = new ArrayList<>();
    int vertexCount;

    int vertexArrayObject;
    int indexBufferObject;
    ByteBuffer originalIndices;
    int lodLevelCount = 1;
    int[] lodIndexBuffers;
    ByteBuffer[] lodIndexCpuBuffers;
    int[] lodActiveVertexBuffers;
    int[] lodActiveVertexCounts;
    int currentMainLod = 0;
    com.shiroha.mmdskin.render.policy.MeshLodPolicy.Decision currentLodDecision;
    final GpuSkinningLodTracker lodTracker = new GpuSkinningLodTracker();
    long firstPersonIndexRevision;
    int firstPersonIndexBufferObject;
    ByteBuffer firstPersonIndexBuffer;
    ByteBuffer firstPersonMatrixBuffer;
    FloatBuffer firstPersonMatrixFloatBuffer;

    int positionBufferObject;
    int normalBufferObject;
    int uv0BufferObject;
    int edgeScaleBufferObject;
    int boneIndicesBufferObject;
    int boneWeightsBufferObject;

    int colorBufferObject;
    int uv1BufferObject;
    int uv2BufferObject;

    int skinnedPositionsBuffer;
    int skinnedNormalsBuffer;
    int modelViewLocation = -1;
    int projMatLocation = -1;

    int boneMatrixSSBO;

    @SuppressWarnings("unused")
    ByteBuffer posBuffer;
    @SuppressWarnings("unused")
    ByteBuffer norBuffer;
    @SuppressWarnings("unused")
    ByteBuffer uv0Buffer;
    @SuppressWarnings("unused")
    ByteBuffer colorBuffer;
    @SuppressWarnings("unused")
    ByteBuffer uv1Buffer;
    ByteBuffer uv2Buffer;
    FloatBuffer boneMatricesBuffer;
    FloatBuffer modelViewMatBuff;
    FloatBuffer projMatBuff;

    ByteBuffer boneMatricesByteBuffer;

    int vertexMorphCount;
    boolean morphDataUploaded;
    FloatBuffer morphWeightsBuffer;
    ByteBuffer morphWeightsByteBuffer;
    int morphOffsetsSSBO;
    int morphWeightsSSBO;

    int uvMorphCount;
    boolean uvMorphDataUploaded;
    FloatBuffer uvMorphWeightsBuffer;
    ByteBuffer uvMorphWeightsByteBuffer;
    int uvMorphOffsetsSSBO;
    int uvMorphWeightsSSBO;
    int skinnedUvBuffer;

    int indexElementSize;
    int indexType;
    ModelMaterial[] mats;
    ModelMaterial lightMapMaterial;

    final Vector3f light0Direction = new Vector3f();
    final Vector3f light1Direction = new Vector3f();

    int shaderProgram;
    int cachedShaderProgram = -1;
    int positionLocation;
    int normalLocation;
    int uv0Location;
    int uv1Location;
    int uv2Location;
    int colorLocation;

    int I_positionLocation;
    int I_normalLocation;
    int I_uv0Location;
    int I_uv1Location;
    int I_uv2Location;
    int I_colorLocation;

    int subMeshCount;
    ByteBuffer subMeshDataBuf;
    ByteBuffer outlineSubMeshDataBuf;
    PoseStack currentDeliverStack;
    SkinningComputeShader.DispatchParams cachedDispatchParams;

    volatile boolean initialized;
    long lastBoneUploadBytes;
    long lastVertexMorphUploadBytes;
    long lastUvMorphUploadBytes;
    long lastMaterialMorphTransferBytes;
    int lastBlockBrightness = Integer.MIN_VALUE;
    int lastSkyBrightness = Integer.MIN_VALUE;

    private GpuSkinningModelInstance() {
    }

    public static GpuSkinningModelInstance create(NativeRenderBackendPort nativeBackend,
                                                  String modelFilename,
                                                  String modelDir,
                                                  boolean isPMD,
                                                  long layerCount) {
        if (!ensureComputeShaderInitialized()) {
            return null;
        }

        long model = isPMD
                ? nativeBackend.loadPmdModel(modelFilename, modelDir, layerCount)
                : nativeBackend.loadPmxModel(modelFilename, modelDir, layerCount);
        if (model == 0) {
            logger.warn("Cannot open model: '{}'", modelFilename);
            return null;
        }

        GpuSkinningModelInstance result = createFromHandle(nativeBackend, model, modelDir);
        if (result == null) {
            nativeBackend.deleteModel(model);
        }
        return result;
    }

    public static GpuSkinningModelInstance createFromHandle(NativeRenderBackendPort nativeBackend,
                                                            long model,
                                                            String modelDir) {
        if (!ensureComputeShaderInitialized()) {
            return null;
        }

        int vao = 0;
        int indexVbo = 0;
        int firstPersonIndexVbo = 0;
        int posVbo = 0;
        int norVbo = 0;
        int uv0Vbo = 0;
        int edgeScaleVbo = 0;
        int boneIdxVbo = 0;
        int boneWgtVbo = 0;
        int colorVbo = 0;
        int uv1Vbo = 0;
        int uv2Vbo = 0;
        int[] outputBuffers = null;
        int boneMatrixSsbo = 0;
        int[] morphBuffers = null;
        FloatBuffer boneMatricesBuffer = null;
        ByteBuffer boneMatricesByteBuffer = null;
        FloatBuffer modelViewMatBuff = null;
        FloatBuffer projMatBuff = null;
        FloatBuffer morphWeightsBuffer = null;
        int[] uvMorphBuffers = null;
        FloatBuffer uvMorphWeightsBuf = null;
        int skinnedUvBuf = 0;
        ByteBuffer matMorphResultsByteBuf = null;
        ByteBuffer subMeshDataBufLocal = null;
        ByteBuffer outlineSubMeshDataBufLocal = null;
        ByteBuffer firstPersonIndexBuffer = null;
        ByteBuffer firstPersonMatrixBuffer = null;
        ModelMaterial lightMapMaterial = null;
        ModelMaterial[] mats = null;
        List<String> textureKeys = new ArrayList<>();
        List<ImmutableGpuBufferPool.Lease> staticBuffers = new ArrayList<>();

        try {
            nativeBackend.initGpuSkinningData(model);
            BufferUploader.reset();

            int vertexCount = (int) nativeBackend.getVertexCount(model);
            int boneCount = nativeBackend.getBoneCount(model);
            if (boneCount > ShaderConstants.MAX_BONES) {
                logger.warn("Bone count ({}) exceeds max supported ({}); rendering may degrade",
                        boneCount, ShaderConstants.MAX_BONES);
            }

            vao = GL46C.glGenVertexArrays();
            uv2Vbo = GL46C.glGenBuffers();

            GL46C.glBindVertexArray(vao);

            int indexElementSize = nativeBackend.getIndexElementSize(model);
            int indexCount = (int) nativeBackend.getIndexCount(model);
            int indexSize = indexCount * indexElementSize;
            long indexData = nativeBackend.getIndexDataAddress(model);
            ByteBuffer indexBuffer = ByteBuffer.allocateDirect(indexSize);
            nativeBackend.copyNativeDataToBuffer(indexBuffer, indexData, indexSize);
            indexBuffer.position(0);
            var indexLease = share(staticBuffers, "index" + indexElementSize, indexBuffer);
            indexVbo = indexLease.buffer();
            GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, indexVbo);

            long firstPersonIndexCount = nativeBackend.getFirstPersonIndexCount(model);
            if (firstPersonIndexCount > 0) {
                // GPU 后端同样只预分配原始索引容量，不从 compute 输出回读顶点。
                firstPersonIndexBuffer = MemoryUtil.memAlloc(indexSize);
                firstPersonIndexBuffer.order(ByteOrder.nativeOrder());
                firstPersonMatrixBuffer = MemoryUtil.memAlloc(32 * Float.BYTES);
                firstPersonMatrixBuffer.order(ByteOrder.nativeOrder());
                firstPersonIndexVbo = GL46C.glGenBuffers();
                GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, firstPersonIndexVbo);
                GL46C.glBufferData(GL46C.GL_ELEMENT_ARRAY_BUFFER, indexSize, GL46C.GL_DYNAMIC_DRAW);
            }

            int indexType = switch (indexElementSize) {
                case 1 -> GL46C.GL_UNSIGNED_BYTE;
                case 2 -> GL46C.GL_UNSIGNED_SHORT;
                case 4 -> GL46C.GL_UNSIGNED_INT;
                default -> 0;
            };

            ByteBuffer posBuffer = ByteBuffer.allocateDirect(vertexCount * 12);
            posBuffer.order(ByteOrder.LITTLE_ENDIAN);
            if (nativeBackend.copyOriginalPositionsToBuffer(model, posBuffer, vertexCount) == 0) {
                logger.warn("Failed to copy original vertex positions");
            }
            var posBufferLease = share(staticBuffers, "posBuffer", posBuffer);
            posVbo = posBufferLease.buffer();
            posBuffer = posBufferLease.data();

            ByteBuffer norBuffer = ByteBuffer.allocateDirect(vertexCount * 12);
            norBuffer.order(ByteOrder.LITTLE_ENDIAN);
            if (nativeBackend.copyOriginalNormalsToBuffer(model, norBuffer, vertexCount) == 0) {
                logger.warn("Failed to copy original normals");
            }
            var norBufferLease = share(staticBuffers, "norBuffer", norBuffer);
            norVbo = norBufferLease.buffer();
            norBuffer = norBufferLease.data();

            ByteBuffer uv0Buffer = ByteBuffer.allocateDirect(vertexCount * 8);
            uv0Buffer.order(ByteOrder.LITTLE_ENDIAN);
            long uvData = nativeBackend.getUvDataAddress(model);
            nativeBackend.copyNativeDataToBuffer(uv0Buffer, uvData, vertexCount * 8);
            var uv0BufferLease = share(staticBuffers, "uv0Buffer", uv0Buffer);
            uv0Vbo = uv0BufferLease.buffer();
            uv0Buffer = uv0BufferLease.data();

            ByteBuffer edgeScaleBuffer = com.shiroha.mmdskin.render.outline.EdgeScaleBufferHelper.loadHeapDirect(
                    nativeBackend, model, vertexCount);
            edgeScaleVbo = share(staticBuffers, "edgeScaleBuffer", edgeScaleBuffer).buffer();

            ByteBuffer boneIndicesByteBuffer = ByteBuffer.allocateDirect(vertexCount * 16);
            boneIndicesByteBuffer.order(ByteOrder.LITTLE_ENDIAN);
            if (nativeBackend.copyBoneIndicesToBuffer(model, boneIndicesByteBuffer, vertexCount) == 0) {
                logger.warn("Failed to copy bone indices");
            }
            boneIdxVbo = share(staticBuffers, "boneIndicesByteBuffer", boneIndicesByteBuffer).buffer();

            ByteBuffer boneWeightsByteBuffer = ByteBuffer.allocateDirect(vertexCount * 16);
            boneWeightsByteBuffer.order(ByteOrder.LITTLE_ENDIAN);
            if (nativeBackend.copyBoneWeightsToBuffer(model, boneWeightsByteBuffer, vertexCount) == 0) {
                logger.warn("Failed to copy bone weights");
            }
            boneWgtVbo = share(staticBuffers, "boneWeightsByteBuffer", boneWeightsByteBuffer).buffer();

            ByteBuffer colorBuffer = ByteBuffer.allocateDirect(16);
            colorBuffer.order(ByteOrder.LITTLE_ENDIAN);
            colorBuffer.putFloat(1.0f);
            colorBuffer.putFloat(1.0f);
            colorBuffer.putFloat(1.0f);
            colorBuffer.putFloat(1.0f);
            colorBuffer.flip();

            // [0..8): 普通/自定义着色器 (15, 15); [8..16): Iris 中性覆盖坐标 (0, 10)
            ByteBuffer uv1Buffer = ByteBuffer.allocateDirect(16);
            uv1Buffer.order(ByteOrder.LITTLE_ENDIAN);
            uv1Buffer.putInt(15).putInt(15);
            uv1Buffer.putInt(0).putInt(10);
            uv1Buffer.flip();
            var uv1BufferLease = share(staticBuffers, "uv1Buffer", uv1Buffer);
            uv1Vbo = uv1BufferLease.buffer();
            uv1Buffer = uv1BufferLease.data();

            ByteBuffer uv2Buffer = ByteBuffer.allocateDirect(8);
            uv2Buffer.order(ByteOrder.LITTLE_ENDIAN);

            var colorBufferLease = share(staticBuffers, "colorBuffer", colorBuffer);
            colorVbo = colorBufferLease.buffer();
            colorBuffer = colorBufferLease.data();

            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, uv2Vbo);
            GL46C.glBufferData(GL46C.GL_ARRAY_BUFFER, 8, GL46C.GL_DYNAMIC_DRAW);

            mats = new ModelMaterial[nativeBackend.getMaterialCount(model)];
            for (int i = 0; i < mats.length; ++i) {
                mats[i] = MaterialTextureLoader.loadMaterial(nativeBackend, model, i, textureKeys);
                mats[i].name = nativeBackend.getMaterialName(model, i);
            }

            lightMapMaterial = new ModelMaterial();
            String lightMapPath = modelDir + "/lightMap.png";
            TextureRepository.Texture lightMapTexture = TextureRepository.GetTexture(lightMapPath, "light-map",
                    "render modelHandle=" + model);
            if (lightMapTexture != null) {
                lightMapMaterial.tex = lightMapTexture.tex;
                lightMapMaterial.hasAlpha = lightMapTexture.hasAlpha;
                TextureRepository.addRef(lightMapPath);
                textureKeys.add(lightMapPath);
            } else {
                lightMapMaterial.tex = GL46C.glGenTextures();
                lightMapMaterial.ownsTexture = true;
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, lightMapMaterial.tex);
                ByteBuffer texBuffer = ByteBuffer.allocateDirect(16 * 16 * 4);
                texBuffer.order(ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < 16 * 16; i++) {
                    texBuffer.put((byte) 255);
                    texBuffer.put((byte) 255);
                    texBuffer.put((byte) 255);
                    texBuffer.put((byte) 255);
                }
                texBuffer.flip();
                GL46C.glTexImage2D(GL46C.GL_TEXTURE_2D, 0, GL46C.GL_RGBA, 16, 16, 0, GL46C.GL_RGBA, GL46C.GL_UNSIGNED_BYTE, texBuffer);
                GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MAX_LEVEL, 0);
                GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MIN_FILTER, GL46C.GL_LINEAR);
                GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MAG_FILTER, GL46C.GL_LINEAR);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, 0);
                lightMapMaterial.hasAlpha = true;
            }

            boneMatricesBuffer = MemoryUtil.memAllocFloat(boneCount * 16);
            boneMatricesByteBuffer = MemoryUtil.memAlloc(boneCount * 64);
            boneMatricesByteBuffer.order(ByteOrder.LITTLE_ENDIAN);

            outputBuffers = SkinningComputeShader.createOutputBuffers(vertexCount);
            boneMatrixSsbo = SkinningComputeShader.createBoneMatrixBuffer();

            modelViewMatBuff = MemoryUtil.memAllocFloat(16);
            projMatBuff = MemoryUtil.memAllocFloat(16);

            nativeBackend.initGpuMorphData(model);
            int morphCount = nativeBackend.getVertexMorphCount(model);
            if (morphCount > 0) {
                morphWeightsBuffer = MemoryUtil.memAllocFloat(morphCount);
                morphBuffers = SkinningComputeShader.createMorphBuffers(morphCount);
                int previousOffset = morphBuffers[0];
                morphBuffers[0] = 0;
                GL46C.glDeleteBuffers(previousOffset);
                long size = nativeBackend.getGpuMorphOffsetsSize(model);
                if (size <= 0 || size > Integer.MAX_VALUE) throw new IllegalStateException("Invalid vertex morph size: " + size);
                ByteBuffer offsets = ByteBuffer.allocateDirect((int) size).order(ByteOrder.nativeOrder());
                nativeBackend.copyGpuMorphOffsetsToBuffer(model, offsets);
                offsets.clear();
                morphBuffers[0] = share(staticBuffers, "vertexMorphOffsetsCsr", offsets).buffer();
            }

            nativeBackend.initGpuUvMorphData(model);
            int uvMorphCount = nativeBackend.getUvMorphCount(model);
            if (uvMorphCount > 0) {
                uvMorphWeightsBuf = MemoryUtil.memAllocFloat(uvMorphCount);
                uvMorphBuffers = SkinningComputeShader.createUvMorphBuffers(uvMorphCount);
                int previousOffset = uvMorphBuffers[0];
                uvMorphBuffers[0] = 0;
                GL46C.glDeleteBuffers(previousOffset);
                long size = nativeBackend.getGpuUvMorphOffsetsSize(model);
                if (size <= 0 || size > Integer.MAX_VALUE) throw new IllegalStateException("Invalid UV morph size: " + size);
                ByteBuffer offsets = ByteBuffer.allocateDirect((int) size).order(ByteOrder.nativeOrder());
                nativeBackend.copyGpuUvMorphOffsetsToBuffer(model, offsets);
                offsets.clear();
                uvMorphBuffers[0] = share(staticBuffers, "uvMorphOffsetsCsr", offsets).buffer();
                skinnedUvBuf = SkinningComputeShader.createSkinnedUvBuffer(vertexCount);
            } else {
                skinnedUvBuf = SkinningComputeShader.createSkinnedUvBuffer(vertexCount);
            }

            int materialMorphCount = nativeBackend.getMaterialMorphResultCount(model);
            if (materialMorphCount > 0) {
                int floatCount = materialMorphCount * 56;
                matMorphResultsByteBuf = MemoryUtil.memAlloc(floatCount * 4);
                matMorphResultsByteBuf.order(ByteOrder.LITTLE_ENDIAN);
            }

            GpuSkinningModelInstance result = new GpuSkinningModelInstance();
            result.staticBuffers.addAll(staticBuffers);
            result.morphDataUploaded = true;
            result.uvMorphDataUploaded = true;
            result.nativeRenderBackendPort = nativeBackend;
            result.model = model;
            result.modelDir = modelDir;
            result.vertexCount = vertexCount;
            result.vertexArrayObject = vao;
            result.indexBufferObject = indexVbo;
            result.originalIndices = indexLease.data();

            int lodCount = Math.max(1, nativeBackend.getLodLevelCount(model));
            int[] lodIndexBuffers = new int[lodCount];
            ByteBuffer[] lodIndexCpuBuffers = new ByteBuffer[lodCount];
            int[] lodActiveVertexBuffers = new int[lodCount];
            int[] lodActiveVertexCounts = new int[lodCount];
            lodIndexBuffers[0] = indexVbo;
            lodIndexCpuBuffers[0] = result.originalIndices;
            lodActiveVertexBuffers[0] = 0;
            lodActiveVertexCounts[0] = vertexCount;
            int validLodCount = 1;
            for (int lvl = 1; lvl < lodCount; lvl++) {
                int lodIdxCnt = nativeBackend.getLodIndexCount(model, lvl);
                int lodActCnt = nativeBackend.getLodActiveVertexCount(model, lvl);
                if (lodIdxCnt <= 0 || lodActCnt <= 0 || indexElementSize != 4) {
                    break;
                }
                ByteBuffer lodIdxBuf = ByteBuffer.allocateDirect(lodIdxCnt * 4).order(ByteOrder.nativeOrder());
                int copiedIdx = nativeBackend.copyLodIndicesToBuffer(model, lvl, lodIdxBuf);
                ByteBuffer lodActBuf = ByteBuffer.allocateDirect(lodActCnt * 4).order(ByteOrder.nativeOrder());
                int copiedAct = nativeBackend.copyLodActiveVerticesToBuffer(model, lvl, lodActBuf);
                if (copiedIdx != lodIdxCnt || copiedAct != lodActCnt) {
                    break;
                }
                var lodIdxLease = share(staticBuffers, "lodIndex" + lvl, lodIdxBuf);
                var lodActLease = share(staticBuffers, "lodActiveVerts" + lvl, lodActBuf);
                lodIndexBuffers[validLodCount] = lodIdxLease.buffer();
                lodIndexCpuBuffers[validLodCount] = lodIdxLease.data();
                lodActiveVertexBuffers[validLodCount] = lodActLease.buffer();
                lodActiveVertexCounts[validLodCount] = lodActCnt;
                validLodCount++;
            }
            result.lodLevelCount = validLodCount;
            result.lodIndexBuffers = java.util.Arrays.copyOf(lodIndexBuffers, validLodCount);
            result.lodIndexCpuBuffers = java.util.Arrays.copyOf(lodIndexCpuBuffers, validLodCount);
            result.lodActiveVertexBuffers = java.util.Arrays.copyOf(lodActiveVertexBuffers, validLodCount);
            result.lodActiveVertexCounts = java.util.Arrays.copyOf(lodActiveVertexCounts, validLodCount);
            result.firstPersonIndexBufferObject = firstPersonIndexVbo;
            result.firstPersonIndexBuffer = firstPersonIndexBuffer;
            result.firstPersonMatrixBuffer = firstPersonMatrixBuffer;
            result.firstPersonMatrixFloatBuffer = firstPersonMatrixBuffer != null
                    ? firstPersonMatrixBuffer.asFloatBuffer() : null;
            result.positionBufferObject = posVbo;
            result.normalBufferObject = norVbo;
            result.uv0BufferObject = uv0Vbo;
            result.edgeScaleBufferObject = edgeScaleVbo;
            result.boneIndicesBufferObject = boneIdxVbo;
            result.boneWeightsBufferObject = boneWgtVbo;
            result.colorBufferObject = colorVbo;
            result.uv1BufferObject = uv1Vbo;
            result.uv2BufferObject = uv2Vbo;
            result.skinnedPositionsBuffer = outputBuffers[0];
            result.skinnedNormalsBuffer = outputBuffers[1];
            result.boneMatrixSSBO = boneMatrixSsbo;
            result.posBuffer = posBuffer;
            result.norBuffer = norBuffer;
            result.uv0Buffer = uv0Buffer;
            result.colorBuffer = colorBuffer;
            result.uv1Buffer = uv1Buffer;
            result.uv2Buffer = uv2Buffer;
            result.boneMatricesBuffer = boneMatricesBuffer;
            result.boneMatricesByteBuffer = boneMatricesByteBuffer;
            result.indexElementSize = indexElementSize;
            result.indexType = indexType;
            result.mats = mats;
            result.lightMapMaterial = lightMapMaterial;
            result.textureKeys = textureKeys;
            result.modelViewMatBuff = modelViewMatBuff;
            result.projMatBuff = projMatBuff;
            result.vertexMorphCount = morphCount;
            if (morphCount > 0) {
                result.morphWeightsBuffer = morphWeightsBuffer;
                result.morphWeightsByteBuffer = ByteBuffer.allocateDirect(morphCount * 4);
                result.morphWeightsByteBuffer.order(ByteOrder.LITTLE_ENDIAN);
                result.morphOffsetsSSBO = morphBuffers[0];
                result.morphWeightsSSBO = morphBuffers[1];
            }

            result.uvMorphCount = uvMorphCount;
            result.skinnedUvBuffer = skinnedUvBuf;
            if (uvMorphCount > 0) {
                result.uvMorphWeightsBuffer = uvMorphWeightsBuf;
                result.uvMorphWeightsByteBuffer = ByteBuffer.allocateDirect(uvMorphCount * 4);
                result.uvMorphWeightsByteBuffer.order(ByteOrder.LITTLE_ENDIAN);
                result.uvMorphOffsetsSSBO = uvMorphBuffers[0];
                result.uvMorphWeightsSSBO = uvMorphBuffers[1];
            }

            result.materialMorphResultCount = materialMorphCount;
            result.materialMorphResultsByteBuffer = matMorphResultsByteBuf;
            result.subMeshCount = nativeBackend.getSubMeshCount(model);
            subMeshDataBufLocal = MemoryUtil.memAlloc(result.subMeshCount * 20);
            subMeshDataBufLocal.order(ByteOrder.LITTLE_ENDIAN);
            result.subMeshDataBuf = subMeshDataBufLocal;
            outlineSubMeshDataBufLocal = MemoryUtil.memAlloc(result.subMeshCount * 20);
            outlineSubMeshDataBufLocal.order(ByteOrder.LITTLE_ENDIAN);
            result.outlineSubMeshDataBuf = outlineSubMeshDataBufLocal;

            result.cachedDispatchParams = new SkinningComputeShader.DispatchParams(
                    result.positionBufferObject,
                    result.normalBufferObject,
                    result.boneIndicesBufferObject,
                    result.boneWeightsBufferObject,
                    result.uv0BufferObject,
                    result.skinnedPositionsBuffer,
                    result.skinnedNormalsBuffer,
                    result.skinnedUvBuffer,
                    result.boneMatrixSSBO,
                    result.morphOffsetsSSBO,
                    result.morphWeightsSSBO,
                    result.vertexMorphCount,
                    result.uvMorphOffsetsSSBO,
                    result.uvMorphWeightsSSBO,
                    result.uvMorphCount,
                    result.vertexCount
            );

            result.initialized = true;

            nativeBackend.setAutoBlinkEnabled(model, true);
            GL46C.glBindVertexArray(0);
            return result;
        } catch (Exception e) {
            logger.error("GPU skinning model creation failed, cleaning resources: {}", e.getMessage());

            if (vao > 0) GL46C.glDeleteVertexArrays(vao);
            if (firstPersonIndexVbo > 0) GL46C.glDeleteBuffers(firstPersonIndexVbo);
            staticBuffers.forEach(ImmutableGpuBufferPool.Lease::close);
            if (uv2Vbo > 0) GL46C.glDeleteBuffers(uv2Vbo);
            if (outputBuffers != null) {
                GL46C.glDeleteBuffers(outputBuffers[0]);
                GL46C.glDeleteBuffers(outputBuffers[1]);
            }
            if (boneMatrixSsbo > 0) GL46C.glDeleteBuffers(boneMatrixSsbo);
            if (morphBuffers != null) {
                GL46C.glDeleteBuffers(morphBuffers[1]);
            }
            if (uvMorphBuffers != null) {
                GL46C.glDeleteBuffers(uvMorphBuffers[1]);
            }
            if (skinnedUvBuf > 0) GL46C.glDeleteBuffers(skinnedUvBuf);
            if (lightMapMaterial != null && lightMapMaterial.ownsTexture && lightMapMaterial.tex > 0) {
                GL46C.glDeleteTextures(lightMapMaterial.tex);
            }
            MaterialTextureLoader.releaseOwnedTextures(mats);

            if (boneMatricesBuffer != null) MemoryUtil.memFree(boneMatricesBuffer);
            if (boneMatricesByteBuffer != null) MemoryUtil.memFree(boneMatricesByteBuffer);
            if (modelViewMatBuff != null) MemoryUtil.memFree(modelViewMatBuff);
            if (projMatBuff != null) MemoryUtil.memFree(projMatBuff);
            if (morphWeightsBuffer != null) MemoryUtil.memFree(morphWeightsBuffer);
            if (uvMorphWeightsBuf != null) MemoryUtil.memFree(uvMorphWeightsBuf);
            if (matMorphResultsByteBuf != null) MemoryUtil.memFree(matMorphResultsByteBuf);
            if (subMeshDataBufLocal != null) MemoryUtil.memFree(subMeshDataBufLocal);
            if (outlineSubMeshDataBufLocal != null) MemoryUtil.memFree(outlineSubMeshDataBufLocal);
            if (firstPersonIndexBuffer != null) MemoryUtil.memFree(firstPersonIndexBuffer);
            if (firstPersonMatrixBuffer != null) MemoryUtil.memFree(firstPersonMatrixBuffer);
            if (!textureKeys.isEmpty()) TextureRepository.releaseAll(textureKeys);
            return null;
        }
    }

    private static ImmutableGpuBufferPool.Lease share(List<ImmutableGpuBufferPool.Lease> leases,
                                                       String kind, ByteBuffer data) {
        // Native copy methods use absolute addresses; keep the complete immutable payload.
        data.position(0);
        var lease = ImmutableGpuBufferPool.acquire(kind, data);
        leases.add(lease);
        return lease;
    }

    private static boolean ensureComputeShaderInitialized() {
        if (computeShader != null) {
            return true;
        }
        synchronized (GpuSkinningModelInstance.class) {
            if (computeShader != null) {
                return true;
            }
            SkinningComputeShader shader = new SkinningComputeShader();
            if (!shader.init()) {
                logger.error("Skinning compute shader init failed, falling back to CPU skinning");
                return false;
            }
            computeShader = shader;
            return true;
        }
    }

    @Override
    protected boolean isReady() {
        return initialized;
    }

    @Override
    protected boolean supportsPaperDollPoseReuse(boolean firstPerson) {
        // With a dedicated view mesh, native material visibility still retains all full-body parts.
        return !firstPerson || firstPersonIndexBufferObject > 0;
    }

    @Override
    protected void onUpdate(float deltaTime) {
        backendPort().updateAnimationOnly(model, deltaTime);
    }

    @Override protected boolean usesCpuSkinning() { return false; }
    @Override protected boolean supportsParallelEvaluation() { return true; }

    @Override
    protected void doRenderModel(Entity entityIn,
                                 float entityYaw,
                                 float entityPitch,
                                 Vector3f entityTrans,
                                 PoseStack deliverStack,
                                 int packedLight,
                                 RenderScene context) {
        GpuSkinningModelRenderer.render(this, entityIn, entityYaw, entityPitch, entityTrans, deliverStack, context);
    }

    void updateLocation(int program) {
        if (program == cachedShaderProgram) {
            return;
        }
        cachedShaderProgram = program;

        positionLocation = GlStateManager._glGetAttribLocation(program, "Position");
        normalLocation = GlStateManager._glGetAttribLocation(program, "Normal");
        uv0Location = GlStateManager._glGetAttribLocation(program, "UV0");
        uv1Location = GlStateManager._glGetAttribLocation(program, "UV1");
        uv2Location = GlStateManager._glGetAttribLocation(program, "UV2");
        colorLocation = GlStateManager._glGetAttribLocation(program, "Color");
        modelViewLocation = GlStateManager._glGetUniformLocation(program, "ModelViewMat");
        projMatLocation = GlStateManager._glGetUniformLocation(program, "ProjMat");

        I_positionLocation = GlStateManager._glGetAttribLocation(program, "iris_Position");
        I_normalLocation = GlStateManager._glGetAttribLocation(program, "iris_Normal");
        I_uv0Location = GlStateManager._glGetAttribLocation(program, "iris_UV0");
        I_uv1Location = GlStateManager._glGetAttribLocation(program, "iris_UV1");
        I_uv2Location = GlStateManager._glGetAttribLocation(program, "iris_UV2");
        I_colorLocation = GlStateManager._glGetAttribLocation(program, "iris_Color");
    }

    void setUniforms(ShaderInstance shader, PoseStack deliverStack) {
        setupShaderUniforms(shader, deliverStack, light0Direction, light1Direction, lightMapMaterial.tex);
    }

    NativeRenderBackendPort nativeBackendPort() {
        return backendPort();
    }

    long nativeModelHandle() {
        return model;
    }

    long nativeUpdateRevisionValue() {
        return getNativeUpdateRevision();
    }

    Quaternionf workingQuaternion() {
        return tempQuat;
    }

    float modelScaleValue() {
        return getModelScale();
    }

    int materialMorphResultCountValue() {
        return materialMorphResultCount;
    }

    void loadMaterialMorphResults() {
        fetchMaterialMorphResults();
    }

    float effectiveMaterialAlpha(int materialIndex, float baseAlpha) {
        return getEffectiveMaterialAlpha(materialIndex, baseAlpha);
    }

    void releaseBaseResources() {
        releaseTextures();
        disposeModelHandle();
        disposeMaterialMorphBuffers();
    }

    @Override
    public long getVramUsage() {
        return GpuSkinningModelLifecycle.getVramUsage(this);
    }

    @Override
    public long getRamUsage() {
        return GpuSkinningModelLifecycle.getRamUsage(this);
    }

    @Override
    public String getRenderBackendName() {
        return "GPU_COMPUTE";
    }

    @Override
    public void dispose() {
        GpuSkinningModelLifecycle.dispose(this);
    }
}
