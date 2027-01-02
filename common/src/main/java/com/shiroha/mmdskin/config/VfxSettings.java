package com.shiroha.mmdskin.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Thread-safe VFX user settings with atomic JSON persistence and a monotonic change revision.
 * Precedence is global switch -> local/remote switch -> per-model switch; budgets are user caps only.
 */
public final class VfxSettings {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final AtomicLong REVISION = new AtomicLong(1L);
    public static final int MAX_PARTICLES_PER_OWNER = 256;
    public static final int MAX_TRAILS_PER_OWNER = 4;
    public static final String FILE_NAME = "vfx_settings.json";

    private final Object lock = new Object();
    private final Path configFile;
    private VfxSettingsData data;
    private boolean dirty;
    private String lastSaveError = "";

    public VfxSettings(Path configFile) {
        if (configFile == null) throw new IllegalArgumentException("configFile must not be null");
        this.configFile = configFile;
        this.data = readFromDisk(configFile);
    }

    public static VfxSettings global() {
        return GlobalHolder.INSTANCE;
    }

    private static final class GlobalHolder {
        private static final VfxSettings INSTANCE = new VfxSettings(
                defaultConfigFile());
    }

    private static Path defaultConfigFile() {
        try {
            if (net.minecraft.client.Minecraft.getInstance() != null) {
                return PathConstants.getConfigRootPath().resolve(FILE_NAME);
            }
        } catch (Throwable ignored) {
            // Unit tests and early bootstrap can run without a Minecraft client.
        }
        return Path.of(System.getProperty("java.io.tmpdir", "."), "mmdskin", FILE_NAME);
    }

    public static boolean enabled(String ownerModelName, boolean local) {
        return global().isEnabledFor(ownerModelName, local);
    }

    public static int particleLimit() {
        return global().particleLimitPerOwner();
    }

    public static int trailLimit() {
        return global().trailLimitPerOwner();
    }

    public static long revision() {
        return REVISION.get();
    }

    public static void updateGlobal(Consumer<VfxSettings> editor) {
        VfxSettings settings = global();
        editor.accept(settings);
        settings.save();
    }

    public Path configFile() {
        return configFile;
    }

    public boolean isEnabled() {
        synchronized (lock) {
            return data.enabled;
        }
    }

    public boolean isLocalEnabled() {
        synchronized (lock) {
            return data.localEnabled;
        }
    }

    public boolean isRemoteEnabled() {
        synchronized (lock) {
            return data.remoteEnabled;
        }
    }

    public int particleLimitPerOwner() {
        synchronized (lock) {
            return data.particleLimit;
        }
    }

    public int trailLimitPerOwner() {
        synchronized (lock) {
            return data.trailLimit;
        }
    }

    public Boolean modelOverride(String modelName) {
        String key = VfxSettingsData.normalizeModelKey(modelName);
        if (key == null) return null;
        synchronized (lock) {
            return data.modelEnabled.get(key);
        }
    }

    public boolean isEnabledFor(String ownerModelName, boolean local) {
        String key = VfxSettingsData.normalizeModelKey(ownerModelName);
        synchronized (lock) {
            if (!data.enabled) return false;
            if (!(local ? data.localEnabled : data.remoteEnabled)) return false;
            Boolean modelValue = key == null ? null : data.modelEnabled.get(key);
            return modelValue == null || modelValue;
        }
    }

    public boolean isDirty() {
        synchronized (lock) {
            return dirty;
        }
    }

    public String lastSaveError() {
        synchronized (lock) {
            return lastSaveError;
        }
    }

    public VfxSettingsData snapshot() {
        synchronized (lock) {
            return data.copy();
        }
    }

    public VfxSettings setEnabled(boolean enabled) {
        synchronized (lock) {
            if (data.enabled != enabled) {
                data.enabled = enabled;
                markChangedLocked();
            }
        }
        return this;
    }

    public VfxSettings setLocalEnabled(boolean localEnabled) {
        synchronized (lock) {
            if (data.localEnabled != localEnabled) {
                data.localEnabled = localEnabled;
                markChangedLocked();
            }
        }
        return this;
    }

    public VfxSettings setRemoteEnabled(boolean remoteEnabled) {
        synchronized (lock) {
            if (data.remoteEnabled != remoteEnabled) {
                data.remoteEnabled = remoteEnabled;
                markChangedLocked();
            }
        }
        return this;
    }

    public VfxSettings setParticleLimit(int particleLimit) {
        int clamped = Math.max(0, Math.min(MAX_PARTICLES_PER_OWNER, particleLimit));
        synchronized (lock) {
            if (data.particleLimit != clamped) {
                data.particleLimit = clamped;
                markChangedLocked();
            }
        }
        return this;
    }

    public VfxSettings setTrailLimit(int trailLimit) {
        int clamped = Math.max(0, Math.min(MAX_TRAILS_PER_OWNER, trailLimit));
        synchronized (lock) {
            if (data.trailLimit != clamped) {
                data.trailLimit = clamped;
                markChangedLocked();
            }
        }
        return this;
    }

    public VfxSettings setModelEnabled(String modelName, boolean enabled) {
        return setModelOverride(modelName, Boolean.valueOf(enabled));
    }

    /** Pass {@code null} to inherit the global switch. */
    public VfxSettings setModelOverride(String modelName, Boolean enabled) {
        String key = VfxSettingsData.normalizeModelKey(modelName);
        if (key == null) return this;
        synchronized (lock) {
            if (enabled == null) {
                if (data.modelEnabled.remove(key) != null) markChangedLocked();
            } else if (!enabled.equals(data.modelEnabled.get(key))) {
                data.modelEnabled.put(key, enabled);
                markChangedLocked();
            }
        }
        return this;
    }

    public VfxSettings clearModelOverride(String modelName) {
        return setModelOverride(modelName, null);
    }

    public void save() {
        synchronized (lock) {
            VfxSettingsData toWrite = data.copy();
            try {
                writeAtomically(configFile, toWrite);
                dirty = false;
                lastSaveError = "";
            } catch (Exception failure) {
                lastSaveError = failure.getClass().getSimpleName() + ": " + failure.getMessage();
                LOGGER.warn("[VFX] Failed to save VFX settings to {}: {}", configFile, failure.getMessage());
            }
        }
    }

    public void reload() {
        synchronized (lock) {
            data = readFromDisk(configFile);
            dirty = false;
            lastSaveError = "";
            REVISION.incrementAndGet();
        }
    }

    /** Atomically replaces persisted data from another settings instance (used for config import and tests). */
    public void replaceFrom(VfxSettings other) {
        VfxSettingsData snapshot = other.snapshot();
        synchronized (lock) {
            data = snapshot.normalizeInPlace();
            markChangedLocked();
            save();
        }
    }

    private void markChangedLocked() {
        dirty = true;
        REVISION.incrementAndGet();
    }

    private static VfxSettingsData readFromDisk(Path file) {
        if (!Files.isRegularFile(file)) return new VfxSettingsData();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            VfxSettingsData loaded = GSON.fromJson(reader, VfxSettingsData.class);
            return (loaded == null ? new VfxSettingsData() : loaded).normalizeInPlace();
        } catch (Exception failure) {
            LOGGER.warn("[VFX] Failed to read VFX settings from {}, using defaults: {}", file, failure.getMessage());
            return new VfxSettingsData();
        }
    }

    private static void writeAtomically(Path target, VfxSettingsData value) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, target.getFileName().toString(), ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                GSON.toJson(value, writer);
            }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
            }
        }
    }
}
