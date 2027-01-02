package com.shiroha.mmdskin.vfx;

import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonArray;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonBool;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonNull;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonNumber;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonObject;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonString;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonValue;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Replays {@code plans/model-vfx/fixtures/fishing-replay.json} row-by-row against the pure-Java runtime (B1). */
class VfxFishingReplayTest {
    private static final double EPS = 1e-4;

    private static Path resolveRepoFile(String relative) {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        if (Files.exists(cwd.resolve(relative))) {
            return cwd.resolve(relative);
        }
        Path parent = cwd.getParent();
        if (parent != null && Files.exists(parent.resolve(relative))) {
            return parent.resolve(relative);
        }
        throw new IllegalStateException("Cannot locate fixture file: " + relative + " from " + cwd);
    }

    @Test void replaysAll19FishingFixtureRowsWithDuplicateSeqAndRepeatedDraws() throws Exception {
        byte[] manifestBytes = Files.readAllBytes(resolveRepoFile("plans/model-vfx/examples/fishing/vfx.json"));
        var loaded = VfxManifestLoader.loadFromBytes(manifestBytes, "model.pmx", "vfx.json");
        var manifest = assertInstanceOf(VfxManifest.LoadResult.Valid.class, loaded).manifest();

        var ownerCatalog = new VfxModelCatalog(List.of("上半身2"), List.of(), List.of());
        var boundPlan = VfxPlanBinder.bind(manifest, ownerCatalog, null, VfxFeatureGate.PHASE_1, List.of());
        assertEquals(VfxPlanBinder.BindingStatus.BOUND, boundPlan.effect("box").status());

        byte[] fixtureBytes = Files.readAllBytes(resolveRepoFile("plans/model-vfx/fixtures/fishing-replay.json"));
        var root = (JsonObject) StrictJsonParser.parseUtf8(fixtureBytes, 64 * 1024, 16);
        double endFrame = ((JsonNumber) root.get("motion_end_frame")).value();
        boolean ready = ((JsonBool) root.get("ready")).value();
        var rows = (JsonArray) root.get("rows");
        assertEquals(19, rows.size(), "Fixture must contain all 19 rows");

        OwnerKey owner = new OwnerKey(1L, UUID.fromString("00000000-0000-0000-0000-000000000001"), 1L);
        List<VfxPropCommand> commands = new ArrayList<>();
        VfxInstance instance = new VfxInstance(owner, boundPlan, commands::add, ready, endFrame);
        VfxClock clock = new VfxClock();

        long currentTick = 0;
        String currentHook = null;
        boolean currentBiting = false;

        for (int i = 0; i < rows.size(); i++) {
            var row = (JsonArray) rows.get(i);
            long targetTick = ((JsonNumber) row.get(0)).intValueExact();
            String hookId = row.get(1) instanceof JsonNull ? null : ((JsonString) row.get(1)).value();
            boolean biting = ((JsonBool) row.get(2)).value();
            int worldDraws = ((JsonNumber) row.get(3)).intValueExact();

            long expBiteTotal = ((JsonNumber) row.get(4)).intValueExact();
            long expPlayTotal = ((JsonNumber) row.get(5)).intValueExact();
            Double expBoxFrame = row.get(6) instanceof JsonNull ? null : ((JsonNumber) row.get(6)).value();
            double expBoxAlpha = ((JsonNumber) row.get(7)).value();
            boolean expBoxVisible = ((JsonBool) row.get(8)).value();

            // Advance intermediate ticks while keeping previous hook state.
            while (currentTick < targetTick) {
                if (i == 0 && currentTick == 0) {
                    break;
                }
                double t = clock.advanceToTick(currentTick);
                instance.updateState(VfxStateSnapshot.idleFishing(currentHook, currentBiting), t, false);
                currentTick++;
            }

            currentTick = targetTick;
            currentHook = hookId;
            currentBiting = biting;
            double now = clock.advanceToTick(targetTick);
            var pulses = instance.updateState(VfxStateSnapshot.idleFishing(currentHook, currentBiting), now, false);

            // Duplicate event sequence number must be ignored without double-firing.
            for (VfxEventPulse pulse : pulses) {
                assertFalse(instance.submitEventPulse(pulse, false),
                        "Duplicate pulse seq=" + pulse.seq() + " at tick " + targetTick + " must be rejected");
            }

            // Simulate exact world_draws count plus 10x idempotent evaluations on the same timestamp.
            int evalCalls = Math.max(worldDraws, 10);
            VfxRuntimePorts.FrameState frameState = null;
            for (int d = 0; d < evalCalls; d++) {
                frameState = instance.evaluate(now);
            }
            assertNotNull(frameState);
            var box = frameState.effect("box");
            assertNotNull(box);

            String ctx = "row " + i + " (tick=" + targetTick + ", hook=" + hookId + ", biting=" + biting + ")";
            assertEquals(expBiteTotal, frameState.biteTotal(), "bite_total mismatch at " + ctx);
            assertEquals(expPlayTotal, frameState.playTotal(), "play_total mismatch at " + ctx);
            assertEquals(expBoxVisible, box.visible(), "box_visible mismatch at " + ctx);
            assertEquals(expBoxAlpha, box.alpha(), EPS, "box_alpha mismatch at " + ctx);
            if (expBoxFrame == null) {
                assertNull(box.animFrame(), "box_frame should be null at " + ctx);
            } else {
                assertNotNull(box.animFrame(), "box_frame should not be null at " + ctx);
                assertEquals(expBoxFrame, box.animFrame(), EPS, "box_frame mismatch at " + ctx);
            }

            currentTick++;
        }

        // Confirm hook switch disposed old instance and natural fade_out released cleanly.
        assertTrue(commands.stream().anyMatch(c -> c instanceof VfxPropCommand.DisposeProp));
        assertTrue(commands.stream().anyMatch(c -> c instanceof VfxPropCommand.ReleaseProp));
    }
}
