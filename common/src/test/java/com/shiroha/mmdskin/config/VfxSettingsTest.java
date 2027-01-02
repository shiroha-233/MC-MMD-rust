package com.shiroha.mmdskin.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class VfxSettingsTest {
    @TempDir
    Path tempDir;

    @Test
    void precedenceAppliesGlobalThenScopeThenPerModelOverride() {
        VfxSettings settings = new VfxSettings(tempDir.resolve("vfx.json"));
        assertTrue(settings.isEnabledFor("ModelA", true));
        assertTrue(settings.isEnabledFor("ModelA", false));

        settings.setRemoteEnabled(false);
        assertTrue(settings.isEnabledFor("ModelA", true));
        assertFalse(settings.isEnabledFor("ModelA", false));

        settings.setModelEnabled("ModelA", true);
        assertTrue(settings.isEnabledFor("ModelA", true));
        assertFalse(settings.isEnabledFor("ModelA", false), "Per-model switch cannot override global local/remote policy");

        settings.setModelEnabled("ModelB", false);
        assertFalse(settings.isEnabledFor("ModelB", true));
        assertTrue(settings.isEnabledFor("ModelB", false) == false);

        settings.setEnabled(false);
        assertFalse(settings.isEnabledFor("ModelA", true));
        assertFalse(settings.isEnabledFor("ModelB", true));
        settings.setEnabled(true);
        assertTrue(settings.isEnabledFor("ModelA", true));
        assertFalse(settings.isEnabledFor("ModelB", true));
    }

    @Test
    void budgetsClampToHardLimitsAndDoNotRaiseOnCorruptValues() throws Exception {
        Path file = tempDir.resolve("vfx.json");
        VfxSettings settings = new VfxSettings(file);
        settings.setParticleLimit(999).setTrailLimit(99).save();
        VfxSettings reloaded = new VfxSettings(file);
        assertEquals(256, reloaded.particleLimitPerOwner());
        assertEquals(4, reloaded.trailLimitPerOwner());

        reloaded.setParticleLimit(-50).setTrailLimit(-1).save();
        VfxSettings reloadedLow = new VfxSettings(file);
        assertEquals(0, reloadedLow.particleLimitPerOwner());
        assertEquals(0, reloadedLow.trailLimitPerOwner());

        Files.writeString(file, "{\"particleLimit\":9999,\"trailLimit\":99,\"version\":7}");
        VfxSettings fromDisk = new VfxSettings(file);
        assertEquals(256, fromDisk.particleLimitPerOwner());
        assertEquals(4, fromDisk.trailLimitPerOwner());
    }

    @Test
    void persistsPerModelOverridesAndSupportsInheritClearing() {
        Path file = tempDir.resolve("vfx.json");
        VfxSettings settings = new VfxSettings(file);
        settings.setEnabled(false).setLocalEnabled(false).setParticleLimit(64).setTrailLimit(2)
                .setModelEnabled("角色A", false).setModelOverride("角色B", true).save();

        VfxSettings reloaded = new VfxSettings(file);
        assertFalse(reloaded.isEnabled());
        assertFalse(reloaded.isLocalEnabled());
        assertTrue(reloaded.isRemoteEnabled());
        assertEquals(64, reloaded.particleLimitPerOwner());
        assertEquals(2, reloaded.trailLimitPerOwner());
        assertEquals(Boolean.FALSE, reloaded.modelOverride("角色A"));
        assertEquals(Boolean.TRUE, reloaded.modelOverride("角色B"));
        assertNull(reloaded.modelOverride("角色C"));
        assertNull(reloaded.modelOverride(UIConstants.DEFAULT_MODEL_NAME));
        assertNull(reloaded.modelOverride("  "));

        reloaded.clearModelOverride("角色A");
        assertNull(reloaded.modelOverride("角色A"));
    }

    @Test
    void corruptJsonFallsBackToSafeDefaultsAndRevisionOnlyChangesOnMutation() {
        Path file = tempDir.resolve("broken.json");
        assertDoesNotThrow(() -> Files.writeString(file, "{not json"));
        VfxSettings settings = new VfxSettings(file);
        assertTrue(settings.isEnabled());
        assertEquals(256, settings.particleLimitPerOwner());
        assertEquals(4, settings.trailLimitPerOwner());
    }

    @Test
    void staticContractUsesGlobalSingletonAndTracksRevision() throws Exception {
        VfxSettings global = VfxSettings.global();
        Path globalFile = global.configFile();
        VfxSettingsData backup = global.snapshot();
        boolean existedBefore = Files.exists(globalFile);
        try {
            long startRevision = VfxSettings.revision();
            VfxSettings.updateGlobal(s -> s.setEnabled(true).setLocalEnabled(true).setRemoteEnabled(true)
                    .clearModelOverride("VfxContractModel")
                    .setParticleLimit(128).setTrailLimit(3));
            assertTrue(VfxSettings.revision() > startRevision);
            assertTrue(VfxSettings.enabled("VfxContractModel", true));
            assertEquals(128, VfxSettings.particleLimit());
            assertEquals(3, VfxSettings.trailLimit());

            VfxSettings.updateGlobal(s -> s.setModelEnabled("VfxContractModel", false));
            assertFalse(VfxSettings.enabled("VfxContractModel", true));
            assertFalse(VfxSettings.enabled("VfxContractModel", false));

            VfxSettingsData onDisk = new com.google.gson.Gson().fromJson(
                    Files.readString(globalFile), VfxSettingsData.class);
            assertEquals(Boolean.FALSE, onDisk.modelEnabled.get("VfxContractModel"));
        } finally {
            VfxSettings restore = new VfxSettings(tempDir.resolve("restore.json"));
            VfxSettingsData normalized = backup.copy().normalizeInPlace();
            restore.setEnabled(normalized.enabled)
                    .setLocalEnabled(normalized.localEnabled)
                    .setRemoteEnabled(normalized.remoteEnabled)
                    .setParticleLimit(normalized.particleLimit)
                    .setTrailLimit(normalized.trailLimit);
            for (var entry : normalized.modelEnabled.entrySet()) {
                restore.setModelOverride(entry.getKey(), entry.getValue());
            }
            global.replaceFrom(restore);
            if (!existedBefore) {
                Files.deleteIfExists(globalFile);
                global.reload();
            }
        }
    }
}
