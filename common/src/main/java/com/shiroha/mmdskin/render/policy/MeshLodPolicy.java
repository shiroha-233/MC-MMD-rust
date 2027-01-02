package com.shiroha.mmdskin.render.policy;

/**
 * 纯函数式高面数模型 LOD 调度策略：仅在基础顶点数超过 15,000 时启用 LOD 降载。
 */
public final class MeshLodPolicy {
    public static final int LOD_MIN_VERTICES = 15_000;
    public static final int HIGH_POLY_VERTICES = 30_000;

    public static final double NEAR_DISTANCE_SQ = 8.0 * 8.0;
    public static final double SPLIT_OUTLINE_MAX_DISTANCE_SQ = 12.0 * 12.0;
    public static final double OUTLINE_MED_DISTANCE_SQ = 14.0 * 14.0;
    public static final double SHADER_PACK_SKIP_OUTLINE_DISTANCE_SQ = 16.0 * 16.0;
    public static final double FAR_DISTANCE_SQ = 18.0 * 18.0;
    public static final double SKIP_OUTLINE_DISTANCE_SQ = 22.0 * 22.0;

    public static final int OUTLINE_LOD_TRIS_THRESHOLD = 80_000;
    public static final int GUI_LOD_TRIS_THRESHOLD = 120_000;
    public static final int SHADER_PACK_HIGH_POLY_TRIS = 120_000;
    public static final int SINGLE_PASS_OUTLINE_TRIS_THRESHOLD = 150_000;
    public static final int ULTRA_HIGH_POLY_TRIS = 220_000;

    public record Decision(int mainLod, int outlineLod, boolean skipOutline,
                           boolean allowSplitOutline, boolean allowOutlineSupersampling) {
        public Decision(int mainLod, int outlineLod, boolean skipOutline, boolean allowSplitOutline) {
            this(mainLod, outlineLod, skipOutline, allowSplitOutline, true);
        }
    }

    private MeshLodPolicy() {
    }

    /** 基于基础顶点数（15,000 阈值）的 LOD 调度入口。 */
    public static Decision resolveForVertices(
            int availableLodCount,
            int vertexCount,
            double distanceSq,
            boolean localPlayer,
            boolean firstPerson,
            boolean guiScene,
            boolean shadowPass,
            boolean shaderPackActive) {
        if ("off".equalsIgnoreCase(System.getProperty("mmdskin.meshLodMode"))) {
            return new Decision(0, 0, shadowPass, !shadowPass, !shadowPass);
        }

        int maxLod = Math.max(0, availableLodCount - 1);
        double safeDistanceSq = Double.isFinite(distanceSq) && distanceSq >= 0.0 ? distanceSq : 0.0;

        // 15,000 顶点及以下：完全不启用 LOD，保持原网格与原描边策略
        if (vertexCount <= LOD_MIN_VERTICES || maxLod == 0) {
            boolean skipOutline = shadowPass || (!localPlayer && !guiScene && !firstPerson
                    && safeDistanceSq >= (shaderPackActive ? SHADER_PACK_SKIP_OUTLINE_DISTANCE_SQ : SKIP_OUTLINE_DISTANCE_SQ));
            return new Decision(0, 0, skipOutline, !shadowPass, !shadowPass);
        }

        if (shadowPass) {
            return new Decision(maxLod, maxLod, true, false, false);
        }

        boolean heavy = vertexCount > HIGH_POLY_VERTICES;

        if (firstPerson) {
            return new Decision(0, 0, false, !heavy, !(shaderPackActive && heavy));
        }

        if (guiScene) {
            int guiLod = (heavy && maxLod >= 1) ? 1 : 0;
            return new Decision(guiLod, guiLod, false, !heavy, !(shaderPackActive && heavy));
        }

        // 近景：因为超高模加载期已无损感压缩基础顶点，近景主模保持 LOD0 画质，仅对描边降一档并关闭光影 2x2 超采样
        if (localPlayer || safeDistanceSq < NEAR_DISTANCE_SQ) {
            int outlineLod = Math.min(1, maxLod);
            boolean allowSupersampling = !(shaderPackActive && heavy);
            return new Decision(0, outlineLod, false, !heavy, allowSupersampling);
        }

        // 中景
        if (safeDistanceSq < FAR_DISTANCE_SQ) {
            int mainLod = Math.min(1, maxLod);
            int outlineLod = Math.min((shaderPackActive || safeDistanceSq >= OUTLINE_MED_DISTANCE_SQ) ? 2 : 1, maxLod);
            outlineLod = Math.max(mainLod, outlineLod);
            boolean skipOutline = shaderPackActive && safeDistanceSq >= SHADER_PACK_SKIP_OUTLINE_DISTANCE_SQ;
            return new Decision(mainLod, outlineLod, skipOutline, false, false);
        }

        // 远景
        boolean skipOutline = safeDistanceSq >= (shaderPackActive ? SHADER_PACK_SKIP_OUTLINE_DISTANCE_SQ : SKIP_OUTLINE_DISTANCE_SQ);
        return new Decision(maxLod, maxLod, skipOutline, false, false);
    }

    public static Decision resolve(
            int availableLodCount,
            int originalTriangleCount,
            double distanceSq,
            boolean localPlayer,
            boolean firstPerson,
            boolean guiScene,
            boolean shadowPass) {
        return resolve(availableLodCount, originalTriangleCount, distanceSq,
                localPlayer, firstPerson, guiScene, shadowPass, false);
    }

    public static Decision resolve(
            int availableLodCount,
            int originalTriangleCount,
            double distanceSq,
            boolean localPlayer,
            boolean firstPerson,
            boolean guiScene,
            boolean shadowPass,
            boolean shaderPackActive) {
        int approxVertices = originalTriangleCount / 2 + 1;
        return resolveForVertices(availableLodCount, approxVertices, distanceSq,
                localPlayer, firstPerson, guiScene, shadowPass, shaderPackActive);
    }
}
