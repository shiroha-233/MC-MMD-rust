package com.shiroha.mmdskin.vfx;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java name catalog port supplying exact bone, material, and morph names for a loaded model.
 * Preserves index ordering so duplicate names can be detected and rejected without guessing.
 */
public record VfxModelCatalog(
        List<String> bones,
        List<String> materials,
        List<String> morphs
) {
    public VfxModelCatalog {
        bones = List.copyOf(bones);
        materials = List.copyOf(materials);
        morphs = List.copyOf(morphs);
    }

    public static VfxModelCatalog empty() {
        return new VfxModelCatalog(List.of(), List.of(), List.of());
    }

    public List<Integer> findBoneIndices(String exactName) {
        return findExactIndices(bones, exactName);
    }

    public List<Integer> findMaterialIndices(String exactName) {
        return findExactIndices(materials, exactName);
    }

    public List<Integer> findMorphIndices(String exactName) {
        return findExactIndices(morphs, exactName);
    }

    private static List<Integer> findExactIndices(List<String> names, String exactName) {
        if (exactName == null || exactName.isEmpty()) {
            return List.of();
        }
        List<Integer> matches = new ArrayList<>(2);
        for (int i = 0; i < names.size(); i++) {
            if (exactName.equals(names.get(i))) {
                matches.add(i);
            }
        }
        return matches;
    }
}
