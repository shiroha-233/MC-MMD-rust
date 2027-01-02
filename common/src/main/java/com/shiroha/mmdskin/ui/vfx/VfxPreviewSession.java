package com.shiroha.mmdskin.ui.vfx;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Owns one independent VFX preview bridge and all UI-side preview state.
 * Never touches world entities, live player animation state, or shared VFX owners.
 */
public final class VfxPreviewSession implements AutoCloseable {
    public static final float MIN_ZOOM = 0.4f;
    public static final float MAX_ZOOM = 3.0f;

    private final String modelName;
    private final String pmxVariant;
    private final Supplier<VfxPreviewBridgePort> factory;
    private VfxPreviewBridgePort bridge;
    private boolean closed;
    private boolean paused;
    private boolean sprint;
    private float yaw = 20.0f;
    private float pitch = 0.0f;
    private float zoom = 1.0f;
    private int selectedMorphIndex;
    private final Map<String, Float> morphWeights = new LinkedHashMap<>();

    public VfxPreviewSession(String modelName, String pmxVariant, Supplier<VfxPreviewBridgePort> factory) {
        this.modelName = modelName == null ? "" : modelName;
        this.pmxVariant = pmxVariant == null ? "" : pmxVariant;
        this.factory = factory;
        openBridge();
    }

    public boolean ensureBridge() {
        if (closed) return false;
        if (bridge == null) openBridge();
        return bridge != null;
    }

    private void openBridge() {
        if (factory == null) return;
        try {
            bridge = factory.get();
        } catch (RuntimeException failure) {
            bridge = null;
        }
        morphWeights.clear();
        selectedMorphIndex = 0;
        syncMorphsFromBridge();
        if (bridge != null && paused) bridge.setPaused(true);
        if (bridge != null && sprint) bridge.setSprint(true);
    }

    public VfxPreviewBridgePort bridge() {
        return bridge;
    }

    public String modelName() {
        return modelName;
    }

    public String pmxVariant() {
        return pmxVariant;
    }

    public boolean isPaused() {
        return paused;
    }

    public boolean isSprint() {
        return sprint;
    }

    public void setSprint(boolean enabled) {
        this.sprint = enabled;
        if (bridge != null) bridge.setSprint(enabled);
    }

    public void toggleSprint() {
        setSprint(!sprint);
    }

    public float yaw() {
        return yaw;
    }

    public float pitch() {
        return pitch;
    }

    public float zoom() {
        return zoom;
    }

    public void rotateBy(double deltaX, double deltaY) {
        yaw = wrapDegrees(yaw + (float) (deltaX * 0.6));
        pitch = clamp(pitch - (float) (deltaY * 0.4), -60.0f, 60.0f);
    }

    public void zoomBy(double wheelAmount) {
        zoom = clamp(zoom + (float) (wheelAmount * 0.1), MIN_ZOOM, MAX_ZOOM);
    }

    public String status() {
        return bridge == null ? "preview_unavailable" : safeString(bridge::status);
    }

    public List<String> diagnostics() {
        return bridge == null ? List.of() : safeList(bridge::diagnostics);
    }

    public List<String> morphNames() {
        return bridge == null ? List.of() : safeList(bridge::morphNames);
    }

    public List<String> subscribedOrAllMorphNames() {
        return morphNames();
    }

    public int selectedMorphIndex() {
        return selectedMorphIndex;
    }

    public String selectedMorphName() {
        List<String> names = morphNames();
        if (names.isEmpty()) return "";
        selectedMorphIndex = Math.floorMod(selectedMorphIndex, names.size());
        return names.get(selectedMorphIndex);
    }

    public void cycleMorph(int direction) {
        List<String> names = morphNames();
        if (names.isEmpty()) {
            selectedMorphIndex = 0;
            return;
        }
        selectedMorphIndex = Math.floorMod(selectedMorphIndex + direction, names.size());
    }

    public float morphWeight(String name) {
        if (name == null) return 0.0f;
        return morphWeights.getOrDefault(name, 0.0f);
    }

    public void setMorphWeight(String name, float weight) {
        if (name == null || name.isEmpty()) return;
        float clamped = clamp(Float.isFinite(weight) ? weight : 0.0f, 0.0f, 1.0f);
        morphWeights.put(name, clamped);
        if (bridge != null) bridge.setMorph(name, clamped);
    }

    public void resetAllMorphs() {
        List<String> names = new ArrayList<>(morphWeights.keySet());
        morphWeights.clear();
        if (bridge != null) {
            for (String name : names) bridge.setMorph(name, 0.0f);
        }
    }

    public void cast() {
        if (bridge != null) bridge.cast();
    }

    public void bite() {
        if (bridge != null) bridge.bite();
    }

    public void reel() {
        if (bridge != null) bridge.reel();
    }

    public void attack() {
        if (bridge != null) bridge.attack();
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
        if (bridge != null) bridge.setPaused(paused);
    }

    public void togglePaused() {
        setPaused(!paused);
    }

    public void reset() {
        morphWeights.clear();
        sprint = false;
        if (bridge != null) bridge.reset();
        if (bridge != null) bridge.setPaused(paused);
    }

    public void reload() {
        morphWeights.clear();
        selectedMorphIndex = 0;
        if (bridge == null) {
            openBridge();
        } else {
            bridge.reload();
            bridge.setPaused(paused);
        }
    }

    public void render(net.minecraft.client.gui.GuiGraphics graphics, int x, int y, int width, int height) {
        if (bridge != null && width > 0 && height > 0) {
            bridge.render(graphics, x, y, width, height, yaw, pitch, zoom);
        }
    }

    private void syncMorphsFromBridge() {
        if (bridge == null) return;
        for (String name : morphNames()) {
            morphWeights.putIfAbsent(name, 0.0f);
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        VfxPreviewBridgePort current = bridge;
        bridge = null;
        morphWeights.clear();
        if (current != null) current.close();
    }

    private static float wrapDegrees(float value) {
        float wrapped = value % 360.0f;
        return wrapped < 0 ? wrapped + 360.0f : wrapped;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String safeString(Supplier<String> supplier) {
        try {
            String value = supplier.get();
            return value == null ? "" : value;
        } catch (RuntimeException failure) {
            return failure.getClass().getSimpleName();
        }
    }

    private static List<String> safeList(Supplier<List<String>> supplier) {
        try {
            List<String> value = supplier.get();
            return value == null ? List.of() : List.copyOf(value);
        } catch (RuntimeException failure) {
            return List.of();
        }
    }
}
