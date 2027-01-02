#version 430 core
layout(local_size_x = 256) in;

// 输入数据（只读）
layout(std430, binding = 0) readonly buffer OriginalPositions {
    float origPositions[];
};
layout(std430, binding = 1) readonly buffer OriginalNormals {
    float origNormals[];
};
layout(std430, binding = 2) readonly buffer BoneIndicesBuffer {
    int boneIndices[];
};
layout(std430, binding = 3) readonly buffer BoneWeightsBuffer {
    float boneWeights[];
};
layout(std430, binding = 4) readonly buffer BoneMatrices {
    mat4 boneMatrices[];
};
// 顶点 Morph 数据（只读 CSR：[ranges(vertex_count + 1), entries(morph_idx, dx_bits, dy_bits, dz_bits) * E]）
layout(std430, binding = 5) readonly buffer MorphOffsets {
    uint morphOffsets[];
};
layout(std430, binding = 6) readonly buffer MorphWeights {
    float morphWeights[];
};
// 输出数据（写入）
layout(std430, binding = 7) writeonly buffer SkinnedPositions {
    float skinnedPositions[];
};
layout(std430, binding = 8) writeonly buffer SkinnedNormals {
    float skinnedNormals[];
};
// UV Morph 数据（只读 CSR：[ranges(vertex_count + 1), entries(uv_morph_idx, du_bits, dv_bits) * E]）
layout(std430, binding = 9) readonly buffer OriginalUVs {
    float origUVs[];
};
layout(std430, binding = 10) readonly buffer UvMorphOffsets {
    uint uvMorphOffsets[];
};
layout(std430, binding = 11) readonly buffer UvMorphWeights {
    float uvMorphWeights[];
};
// 蒙皮后 UV（写入）
layout(std430, binding = 12) writeonly buffer SkinnedUVs {
    float skinnedUVs[];
};
// LOD 活跃顶点索引表（ActiveVertexCount > 0 时按稀疏子集派发）
layout(std430, binding = 13) readonly buffer ActiveVertexIndices {
    uint activeVertexIndices[];
};
uniform int VertexCount;
uniform int MorphCount;
uniform int MaxBones;
uniform int UvMorphCount;
uniform int ActiveVertexCount;

void main() {
    uint tid = gl_GlobalInvocationID.x;
    uint vid;
    if (ActiveVertexCount > 0) {
        if (tid >= uint(ActiveVertexCount)) return;
        vid = activeVertexIndices[tid];
        if (vid >= uint(VertexCount)) return;
    } else {
        if (tid >= uint(VertexCount)) return;
        vid = tid;
    }

    uint base3 = vid * 3u;
    uint base4 = vid * 4u;
    uint base2 = vid * 2u;

    // 读取原始位置和法线
    vec3 pos = vec3(origPositions[base3], origPositions[base3 + 1u], origPositions[base3 + 2u]);
    vec3 nor = vec3(origNormals[base3], origNormals[base3 + 1u], origNormals[base3 + 2u]);

    // 应用稀疏 CSR 顶点 Morph 偏移（无硬上限且同顶点多偏移正确叠加）
    if (MorphCount > 0) {
        uint headerWords = uint(VertexCount) + 1u;
        uint start = morphOffsets[vid];
        uint end = morphOffsets[vid + 1u];
        for (uint e = start; e < end; e++) {
            uint base = headerWords + e * 4u;
            uint m = morphOffsets[base];
            if (m < uint(MorphCount)) {
                float w = morphWeights[m];
                if (abs(w) > 0.001) {
                    pos.x += uintBitsToFloat(morphOffsets[base + 1u]) * w;
                    pos.y += uintBitsToFloat(morphOffsets[base + 2u]) * w;
                    pos.z += uintBitsToFloat(morphOffsets[base + 3u]) * w;
                }
            }
        }
    }

    // 读取骨骼数据
    ivec4 bi = ivec4(
            boneIndices[base4], boneIndices[base4 + 1],
            boneIndices[base4 + 2], boneIndices[base4 + 3]
    );
    vec4 bw = vec4(
            boneWeights[base4], boneWeights[base4 + 1],
            boneWeights[base4 + 2], boneWeights[base4 + 3]
    );

    // 计算蒙皮矩阵（归一化权重）
    float totalWeight = 0.0;
    for (int i = 0; i < 4; i++) {
        if (bi[i] >= 0 && bi[i] < MaxBones) {
            totalWeight += bw[i];
        }
    }

    mat4 skinMatrix = mat4(0.0);
    if (totalWeight > 0.001) {
        float invWeight = 1.0 / totalWeight;
        for (int i = 0; i < 4; i++) {
            if (bi[i] >= 0 && bi[i] < MaxBones && bw[i] > 0.0) {
                skinMatrix += boneMatrices[bi[i]] * (bw[i] * invWeight);
            }
        }
    } else {
        skinMatrix = mat4(1.0);
    }

    // 应用蒙皮变换
    vec4 skinnedPos = skinMatrix * vec4(pos, 1.0);
    mat3 normalMat = mat3(skinMatrix);
    vec3 skinnedNor = normalize(normalMat * nor);

    // 写入位置/法线输出
    skinnedPositions[base3] = skinnedPos.x;
    skinnedPositions[base3 + 1] = skinnedPos.y;
    skinnedPositions[base3 + 2] = skinnedPos.z;

    skinnedNormals[base3] = skinnedNor.x;
    skinnedNormals[base3 + 1] = skinnedNor.y;
    skinnedNormals[base3 + 2] = skinnedNor.z;

    // 应用稀疏 CSR UV Morph 偏移并写入输出（UvMorphCount < 0 表示无 UV 处理）
    if (UvMorphCount >= 0) {
        float u = origUVs[base2];
        float v = origUVs[base2 + 1u];
        if (UvMorphCount > 0) {
            uint uvHeaderWords = uint(VertexCount) + 1u;
            uint start = uvMorphOffsets[vid];
            uint end = uvMorphOffsets[vid + 1u];
            for (uint e = start; e < end; e++) {
                uint base = uvHeaderWords + e * 3u;
                uint m = uvMorphOffsets[base];
                if (m < uint(UvMorphCount)) {
                    float w = uvMorphWeights[m];
                    if (abs(w) > 0.001) {
                        u += uintBitsToFloat(uvMorphOffsets[base + 1u]) * w;
                        v += uintBitsToFloat(uvMorphOffsets[base + 2u]) * w;
                    }
                }
            }
        }
        skinnedUVs[base2] = u;
        skinnedUVs[base2 + 1u] = v;
    }
}