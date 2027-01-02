package com.shiroha.mmdskin.vfx.simulation;

import com.shiroha.mmdskin.vfx.VfxManifest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RibbonHistoryTest {
    @Test
    void writesPairsAndIndicesWithoutCrossingGenerationBreak() {
        RibbonHistory h = new RibbonHistory(8, 1f,
                new VfxManifest.Rgba(1, 1, 1, 1), new VfxManifest.Rgba(1, 1, 1, 0));
        assertTrue(h.sample(0, 0, 0, 0, 0, 1, 0, 1));
        assertTrue(h.sample(.1, .5, 0, 0, .5, 1, 0, 1));
        assertTrue(h.sample(.2, 1, 0, 0, 1, 1, 0, 2));
        h.evaluate(.2);
        assertEquals(6, h.vertexCount());
        int[] indices = new int[64];
        assertEquals(6, h.writeIndices(indices));
        assertNotEquals(indices[2], indices[3]);
        float[] vertices = new float[8 * RibbonHistory.SECTION_FLOATS];
        assertEquals(6, h.writeStripVertices(vertices, 0, 0, 0));
    }

    @Test
    void pauseAndTeleportBreakTheBand() {
        RibbonHistory h = new RibbonHistory(8, 2f,
                new VfxManifest.Rgba(1, 1, 1, 1), new VfxManifest.Rgba(1, 1, 1, 0));
        assertTrue(h.sample(0, 0, 0, 0, 0, 1, 0, 1));
        assertTrue(h.sample(.3, 4, 0, 0, 4, 1, 0, 1));
        assertTrue(h.isBreakBefore(0) || h.isBreakBefore(1));
        h.onHidden();
        // onHidden() only marks a break; the next sample still stores a section and must
        // start a new band instead of bridging the hidden gap.
        long breaksBefore = h.breakCount();
        assertTrue(h.sample(.31, 5, 0, 0, 5, 1, 0, 1));
        assertTrue(h.breakCount() > breaksBefore);
        h.evaluate(.31);
        assertTrue(h.isBreakBefore(0));
    }
}
