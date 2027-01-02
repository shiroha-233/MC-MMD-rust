package com.shiroha.mmdskin.render.backend.gpu;

/**
 * 追踪单个 GPU 蒙皮实例在同一动画修订号（revision）下的已上传状态与已蒙皮最小 LOD 等级。
 * 因为顶点满足 {@code verts(LOD2) ⊆ verts(LOD1) ⊆ verts(LOD0)}，只要本帧所需 LOD
 * 不低于已蒙皮的最小 LOD（数值上 {@code requiredLod >= lastSkinnedMinLod}），即可安全复用。
 */
public final class GpuSkinningLodTracker {
    private long lastUploadedRevision = Long.MIN_VALUE;
    private int lastSkinnedMinLod = Integer.MAX_VALUE;

    public boolean needsUpload(long currentRevision) {
        return lastUploadedRevision != currentRevision;
    }

    public boolean needsSkinning(long currentRevision, int requiredLod) {
        int clampedLod = Math.max(0, requiredLod);
        if (lastUploadedRevision != currentRevision) {
            return true;
        }
        return clampedLod < lastSkinnedMinLod;
    }

    public void markUploaded(long currentRevision) {
        if (lastUploadedRevision != currentRevision) {
            lastUploadedRevision = currentRevision;
            lastSkinnedMinLod = Integer.MAX_VALUE;
        }
    }

    public void markSkinned(long currentRevision, int skinnedLod) {
        int clampedLod = Math.max(0, skinnedLod);
        if (lastUploadedRevision != currentRevision) {
            lastUploadedRevision = currentRevision;
            lastSkinnedMinLod = clampedLod;
        } else if (clampedLod < lastSkinnedMinLod) {
            lastSkinnedMinLod = clampedLod;
        }
    }

    public void reset() {
        lastUploadedRevision = Long.MIN_VALUE;
        lastSkinnedMinLod = Integer.MAX_VALUE;
    }
}
