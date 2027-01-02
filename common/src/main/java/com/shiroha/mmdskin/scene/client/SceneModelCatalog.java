package com.shiroha.mmdskin.scene.client;

import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.config.PathConstants;

import java.io.File;
import java.io.FileFilter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * 场景资源目录扫描与短期缓存。
 */
public final class SceneModelCatalog {
    private static final long CACHE_TTL_MILLIS = 5000L;
    private static final SceneModelCatalog INSTANCE = new SceneModelCatalog();

    private volatile List<ModelCatalogEntry> cachedModels;
    private volatile long cacheTimestamp;

    private SceneModelCatalog() {
    }

    public static SceneModelCatalog getInstance() {
        return INSTANCE;
    }

    public List<ModelCatalogEntry> listModels() {
        long now = System.currentTimeMillis();
        List<ModelCatalogEntry> snapshot = cachedModels;
        if (snapshot != null && (now - cacheTimestamp) < CACHE_TTL_MILLIS) {
            return snapshot;
        }

        List<ModelCatalogEntry> loadedModels = scanSceneModelDirectory();
        List<ModelCatalogEntry> immutableModels = List.copyOf(loadedModels);
        cachedModels = immutableModels;
        cacheTimestamp = now;
        return immutableModels;
    }

    public Optional<ModelCatalogEntry> findByFolderName(String folderName) {
        return listModels().stream()
                .filter(info -> info.getFolderName().equals(folderName))
                .findFirst();
    }

    public void invalidate() {
        cachedModels = null;
        cacheTimestamp = 0L;
    }

    private List<ModelCatalogEntry> scanSceneModelDirectory() {
        PathConstants.ensureSceneModelDir();
        File sceneDir = PathConstants.getSceneModelDir();
        if (!sceneDir.exists() || !sceneDir.isDirectory()) {
            return List.of();
        }

        File[] sceneFolders = sceneDir.listFiles(File::isDirectory);
        if (sceneFolders == null || sceneFolders.length == 0) {
            return List.of();
        }

        List<ModelCatalogEntry> models = new ArrayList<>();
        for (File sceneFolder : sceneFolders) {
            ModelCatalogEntry modelInfo = scanFolder(sceneFolder);
            if (modelInfo != null) {
                models.add(modelInfo);
            }
        }

        models.sort((left, right) -> left.getFolderName().compareToIgnoreCase(right.getFolderName()));
        return models;
    }

    private ModelCatalogEntry scanFolder(File dir) {
        FileFilter pmxFilter = file -> file.isFile() && file.getName().toLowerCase().endsWith(".pmx");
        FileFilter pmdFilter = file -> file.isFile() && file.getName().toLowerCase().endsWith(".pmd");
        FileFilter vrmFilter = file -> file.isFile() && file.getName().toLowerCase().endsWith(".vrm");
        FileFilter glbFilter = file -> file.isFile() && file.getName().toLowerCase().endsWith(".glb");
        FileFilter gltfFilter = file -> file.isFile() && file.getName().toLowerCase().endsWith(".gltf");

        File[] pmxFiles = dir.listFiles(pmxFilter);
        if (pmxFiles != null && pmxFiles.length > 0) {
            File selectedFile = pickPreferredModelFile(pmxFiles);
            return buildModelInfo(dir, selectedFile, false, false, false);
        }

        File[] pmdFiles = dir.listFiles(pmdFilter);
        if (pmdFiles != null && pmdFiles.length > 0) {
            File selectedFile = pickPreferredModelFile(pmdFiles);
            return buildModelInfo(dir, selectedFile, true, false, false);
        }

        File[] vrmFiles = dir.listFiles(vrmFilter);
        if (vrmFiles != null && vrmFiles.length > 0) {
            File selectedFile = pickPreferredModelFile(vrmFiles);
            return buildModelInfo(dir, selectedFile, false, true, false);
        }

        File[] glbFiles = dir.listFiles(glbFilter);
        if (glbFiles != null && glbFiles.length > 0) {
            File selectedFile = pickPreferredModelFile(glbFiles);
            return buildModelInfo(dir, selectedFile, false, false, true);
        }

        File[] gltfFiles = dir.listFiles(gltfFilter);
        if (gltfFiles != null && gltfFiles.length > 0) {
            File selectedFile = pickPreferredModelFile(gltfFiles);
            return buildModelInfo(dir, selectedFile, false, false, true);
        }

        return null;
    }

    private ModelCatalogEntry buildModelInfo(File folder, File modelFile, boolean isPmd, boolean isVrm, boolean isGltf) {
        return new ModelCatalogEntry(folder.getName(), folder.getAbsolutePath(),
                modelFile.getAbsolutePath(), modelFile.getName(), isPmd, isVrm, isGltf, modelFile.length());
    }

    private File pickPreferredModelFile(File[] files) {
        if (files.length == 1) {
            return files[0];
        }

        for (File file : files) {
            String name = file.getName().toLowerCase();
            if (name.equals("model.pmx") || name.equals("model.pmd")
                    || name.equals("model.vrm") || name.equals("model.glb")
                    || name.equals("model.gltf")) {
                return file;
            }
        }

        Arrays.sort(files, (left, right) -> left.getName().compareToIgnoreCase(right.getName()));
        return files[0];
    }
}
