package com.shiroha.mmdskin.render.effectpack;

import com.shiroha.mmdskin.render.scene.RenderScene;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CelLookTest {
    @TempDir Path temp;

    @Test void presetsAndExchange() throws IOException {
        assertEquals(14, CelLook.presets().size());
        assertEquals(4, CelLook.presets().stream().filter(CelLook.Preset::scene).count());
        assertEquals(17, CelLook.controls().size());
        for (var p : CelLook.presets()) {
            var look = CelLook.of(p.id());
            var custom = look.with("power", -1, 6.3f).with("fill", 1, .19f);
            var read = CelLook.read(custom.exportTo(temp));
            assertEquals(p.id(), read.id());
            assertEquals(6.3f, read.value("power"));
            assertEquals(.19f, read.component("fill", 1));
            assertNotEquals(6.3f, look.value("power"));
        }
        assertThrows(IllegalArgumentException.class, () -> CelLook.of("warm").with("channel", -1, 1.2f));
        assertThrows(IllegalArgumentException.class, () -> CelLook.of("cool").with("rotation", -1, Float.NaN));
        var file = temp.resolve("broken.cel.json");
        Files.writeString(file, "{}");
        assertThrows(IOException.class, () -> CelLook.read(file));
        Files.writeString(file, " ".repeat(16385));
        assertThrows(IOException.class, () -> CelLook.read(file));
    }

    @Test void optionalDaylightKeepsManualAndInterpolatesAtDuskAndDawn() throws IOException {
        var settings = new EffectPackSettings();
        settings.characterCel = CelLook.of("dual").with("direction", -1, 3.1f);
        var original = settings.characterCel;
        var cycle = new CelDaylight();
        assertSame(original, cycle.character(settings));
        settings.setCelDaylight(true);
        assertSame(original, settings.dayCel);
        assertEquals("cool_rim", settings.nightCel.id());
        var night = settings.nightCel.with("direction", -1, -3.1f).with("channel", -1, 3);
        var day = settings.dayCel;
        assertSame(day, cycle.at(day, night, 12000));
        assertSame(night, cycle.at(day, night, 13000));
        assertSame(night, cycle.at(day, night, 23000));
        assertSame(day, cycle.at(day, night, 24000));
        var dusk = cycle.at(day, night, 12500);
        assertSame(dusk, cycle.at(day, night, 12500));
        assertSame(dusk, cycle.at(day, night, 23500));
        assertEquals(Math.PI, dusk.value("direction"), .0001);
        assertEquals(3, dusk.value("channel"));
        assertEquals((day.value("power") + night.value("power")) / 2, dusk.value("power"), .0001);
        assertNotSame(dusk, cycle.at(day, night.with("power", -1, 6), 12500));
        settings.nightCel = night;
        Path file = temp.resolve("cycle.json");
        settings.save(file);
        var reloaded = EffectPackSettings.load(file);
        assertTrue(reloaded.celDaylight);
        assertEquals(3, reloaded.nightCel.value("channel"));
        settings.setCelDaylight(false);
        assertSame(original, cycle.character(settings));
        assertSame(night, settings.nightCel);
    }

    @Test void modelScopesAndStyleComposition() throws IOException {
        Path config = temp.resolve("settings.json");
        Files.writeString(config, "{\"characters\":\"builtin:zzz\"}");
        var runtime = new EffectPackRuntime(temp.resolve("library"), config, Runnable::run, Runnable::run);
        var s = runtime.settings();
        assertNull(s.characterCel);
        assertNull(s.sceneCel);
        s.characterCel = CelLook.of("dual");
        s.sceneCel = CelLook.of("stage_indigo");
        s.characterModel = "hero";
        s.save(config);
        var reloaded = EffectPackSettings.load(config);
        assertEquals("dual", reloaded.characterCel.id());
        assertEquals("stage_indigo", reloaded.sceneCel.id());
        try (var outer = runtime.enter(RenderScene.WORLD, "hero")) {
            assertTrue(runtime.program().hasStylePack());
            assertSame(s.characterCel, runtime.celLook());
            try (var inner = runtime.enter(RenderScene.PLACED_SCENE_NO_OUTLINE, "hall")) {
                assertSame(s.sceneCel, runtime.celLook());
                assertFalse(runtime.enabled());
                assertTrue(runtime.requiresToon());
            }
            assertSame(s.characterCel, runtime.celLook());
            try (var inner = runtime.enter(RenderScene.HELD_ITEM, "hero")) {
                assertNull(runtime.celLook());
            }
            try (var inner = runtime.enter(RenderScene.WORLD, "other")) {
                assertFalse(runtime.requiresToon());
            }
        }
        assertNull(runtime.celLook());
        assertFalse(runtime.requiresToon());
    }
}
