package com.shiroha.mmdskin.render.backend.opengl;

import com.shiroha.mmdskin.render.material.MaterialTextureLoader;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;

/** 文件职责：释放并统计 CPU/OpenGL 蒙皮模型实例资源。 */
final class OpenGlModelLifecycle {
    private OpenGlModelLifecycle() {
    }

    static void dispose(OpenGlModelInstance target) {
        target.releaseBaseResources();
        target.translucentOrders.close();
        target.currentTranslucentOrder = null;
        MaterialTextureLoader.releaseOwnedTextures(target.mats);

        if (target.posBuffer != null) {
            MemoryUtil.memFree(target.posBuffer);
            target.posBuffer = null;
        }
        if (target.colorBuffer != null) {
            MemoryUtil.memFree(target.colorBuffer);
            target.colorBuffer = null;
        }
        if (target.norBuffer != null) {
            MemoryUtil.memFree(target.norBuffer);
            target.norBuffer = null;
        }
        if (target.uv0Buffer != null) {
            MemoryUtil.memFree(target.uv0Buffer);
            target.uv0Buffer = null;
        }
        if (target.uv1Buffer != null) {
            MemoryUtil.memFree(target.uv1Buffer);
            target.uv1Buffer = null;
        }
        if (target.uv2Buffer != null) {
            MemoryUtil.memFree(target.uv2Buffer);
            target.uv2Buffer = null;
        }
        if (target.modelViewMatBuff != null) {
            MemoryUtil.memFree(target.modelViewMatBuff);
            target.modelViewMatBuff = null;
        }
        if (target.projMatBuff != null) {
            MemoryUtil.memFree(target.projMatBuff);
            target.projMatBuff = null;
        }
        if (target.light0Buff != null) {
            MemoryUtil.memFree(target.light0Buff);
            target.light0Buff = null;
        }
        if (target.light1Buff != null) {
            MemoryUtil.memFree(target.light1Buff);
            target.light1Buff = null;
        }
        if (target.subMeshDataBuf != null) {
            MemoryUtil.memFree(target.subMeshDataBuf);
            target.subMeshDataBuf = null;
        }
        if (target.outlineSubMeshDataBuf != null) {
            MemoryUtil.memFree(target.outlineSubMeshDataBuf);
            target.outlineSubMeshDataBuf = null;
        }
        if (target.lodIndexBuffers != null) {
            for (int i = 1; i < target.lodIndexBuffers.length; i++) {
                if (target.lodIndexBuffers[i] > 0) {
                    GL46C.glDeleteBuffers(target.lodIndexBuffers[i]);
                }
            }
            target.lodIndexBuffers = null;
        }
        if (target.lodIndexCpuBuffers != null) {
            for (var buf : target.lodIndexCpuBuffers) {
                if (buf != null) {
                    MemoryUtil.memFree(buf);
                }
            }
            target.lodIndexCpuBuffers = null;
        }

        if (target.lightMapMaterial != null && target.lightMapMaterial.ownsTexture && target.lightMapMaterial.tex > 0) {
            GL46C.glDeleteTextures(target.lightMapMaterial.tex);
            target.lightMapMaterial.tex = 0;
        }

        GL46C.glDeleteVertexArrays(target.vertexArrayObject);
        GL46C.glDeleteBuffers(target.indexBufferObject);
        if (target.firstPersonIndexBufferObject > 0) {
            GL46C.glDeleteBuffers(target.firstPersonIndexBufferObject);
        }
        if (target.firstPersonIndexBuffer != null) {
            MemoryUtil.memFree(target.firstPersonIndexBuffer);
            target.firstPersonIndexBuffer = null;
        }
        if (target.firstPersonMatrixBuffer != null) {
            MemoryUtil.memFree(target.firstPersonMatrixBuffer);
            target.firstPersonMatrixBuffer = null;
            target.firstPersonMatrixFloatBuffer = null;
        }
        GL46C.glDeleteBuffers(target.vertexBufferObject);
        GL46C.glDeleteBuffers(target.colorBufferObject);
        GL46C.glDeleteBuffers(target.normalBufferObject);
        GL46C.glDeleteBuffers(target.texcoordBufferObject);
        if (target.edgeScaleBufferObject > 0) GL46C.glDeleteBuffers(target.edgeScaleBufferObject);
        GL46C.glDeleteBuffers(target.uv1BufferObject);
        GL46C.glDeleteBuffers(target.uv2BufferObject);
    }

    static long getVramUsage(OpenGlModelInstance target) {
        long total = 0;
        int indexCount = (int) target.nativeBackendPort().getIndexCount(target.nativeModelHandle());
        total += (long) indexCount * target.indexElementSize;
        total += target.nativeBackendPort().getFirstPersonIndexCount(target.nativeModelHandle())
                * target.indexElementSize;
        total += (long) target.vertexCount * 12 * 2;
        total += 40L; // divisor=1 color (16B) + uv1 (16B) + uv2 (8B)
        if (target.edgeScaleBufferObject > 0) total += (long) target.vertexCount * Float.BYTES;
        total += target.getEyeEmissionVramUsage();
        total += target.translucentOrders.vramBytes();
        // 每个无主贴图材质持有一个 1×1 RGBA 默认纹理。
        for (var material : target.mats) {
            if (material != null && material.ownsTexture && material.tex > 0) total += 4;
        }
        return total;
    }

    static long getRamUsage(OpenGlModelInstance target) {
        if (target.nativeModelHandle() == 0) {
            return 0;
        }

        long rustRam = target.nativeBackendPort().getModelMemoryUsage(target.nativeModelHandle());
        long javaRam = (long) target.vertexCount * 32;
        javaRam += 192;
        if (target.materialMorphResultCountValue() > 0) {
            javaRam += (long) target.materialMorphResultCountValue() * 56 * 4 * 2;
        }
        return rustRam + javaRam + target.translucentOrders.ramBytes();
    }
}
