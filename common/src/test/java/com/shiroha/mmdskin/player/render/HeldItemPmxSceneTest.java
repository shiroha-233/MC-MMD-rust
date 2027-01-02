package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.render.pipeline.RenderPerformanceProfiler;
import com.shiroha.mmdskin.render.pipeline.transparency.WorldTransparencyPipeline;
import com.shiroha.mmdskin.render.scene.RenderScene;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HeldItemPmxSceneTest {
    @Test
    void sceneFactoryMapsVisibleHiddenWorldInventoryAndPaperDollWithPhysics() {
        assertSame(RenderScene.HELD_ITEM, HeldItemPmxRenderer.scene(true, true));
        assertSame(RenderScene.HELD_ITEM_NO_PHYSICS, HeldItemPmxRenderer.scene(true, false));
        assertSame(RenderScene.HELD_ITEM_HIDDEN, HeldItemPmxRenderer.scene(false, true));
        assertSame(RenderScene.HELD_ITEM_HIDDEN_NO_PHYSICS, HeldItemPmxRenderer.scene(false, false));

        assertSame(RenderScene.HELD_ITEM, HeldItemPmxRenderer.scene(true, true, false, false));
        assertSame(RenderScene.HELD_ITEM_NO_PHYSICS, HeldItemPmxRenderer.scene(true, false, false, false));
        assertSame(RenderScene.HELD_ITEM_INVENTORY, HeldItemPmxRenderer.scene(true, true, true, false));
        assertSame(RenderScene.HELD_ITEM_INVENTORY_NO_PHYSICS, HeldItemPmxRenderer.scene(true, false, true, false));
        assertSame(RenderScene.HELD_ITEM_PAPERDOLL, HeldItemPmxRenderer.scene(true, true, false, true));
        assertSame(RenderScene.HELD_ITEM_PAPERDOLL_NO_PHYSICS, HeldItemPmxRenderer.scene(true, false, false, true));
        assertSame(RenderScene.HELD_ITEM_PAPERDOLL, HeldItemPmxRenderer.scene(true, true, true, true));

        assertSame(RenderScene.HELD_ITEM_HIDDEN, HeldItemPmxRenderer.scene(false, true, true, false));
        assertSame(RenderScene.HELD_ITEM_HIDDEN_NO_PHYSICS, HeldItemPmxRenderer.scene(false, false, false, true));
    }

    @Test
    void heldItemScenesExposeExpectedTransparencyAndGuiFlags() {
        for (RenderScene scene : new RenderScene[]{
                RenderScene.HELD_ITEM, RenderScene.HELD_ITEM_NO_PHYSICS,
                RenderScene.HELD_ITEM_HIDDEN, RenderScene.HELD_ITEM_HIDDEN_NO_PHYSICS}) {
            assertTrue(scene.isWorldScene());
            assertTrue(scene.isHeldItem());
            assertFalse(scene.isInventoryScene());
            assertFalse(scene.isPaperDoll());
        }

        for (RenderScene scene : new RenderScene[]{
                RenderScene.HELD_ITEM_INVENTORY, RenderScene.HELD_ITEM_INVENTORY_NO_PHYSICS}) {
            assertFalse(scene.isWorldScene());
            assertTrue(scene.isHeldItem());
            assertTrue(scene.isInventoryScene());
            assertFalse(scene.isPaperDoll());
        }

        for (RenderScene scene : new RenderScene[]{
                RenderScene.HELD_ITEM_PAPERDOLL, RenderScene.HELD_ITEM_PAPERDOLL_NO_PHYSICS}) {
            assertFalse(scene.isWorldScene());
            assertTrue(scene.isHeldItem());
            assertTrue(scene.isInventoryScene());
            assertTrue(scene.isPaperDoll());
        }

        assertTrue(RenderScene.PAPERDOLL.isPaperDoll());
        assertFalse(RenderScene.PAPERDOLL.isHeldItem());
    }

    @Test
    void worldHeldItemEnablesSafeTransparencyFallbackWithoutAffectingGuiScenes() {
        try (var scope = WorldTransparencyPipeline.modelScene(RenderScene.HELD_ITEM, "prop")) {
            assertTrue(WorldTransparencyPipeline.worldFallback(false));
        }
        try (var scope = WorldTransparencyPipeline.modelScene(RenderScene.HELD_ITEM_NO_PHYSICS, "prop")) {
            assertTrue(WorldTransparencyPipeline.worldFallback(false));
        }
        try (var scope = WorldTransparencyPipeline.modelScene(RenderScene.HELD_ITEM_INVENTORY, "prop")) {
            assertFalse(WorldTransparencyPipeline.worldFallback(false));
        }
        try (var scope = WorldTransparencyPipeline.modelScene(RenderScene.HELD_ITEM_PAPERDOLL, "prop")) {
            assertFalse(WorldTransparencyPipeline.worldFallback(false));
        }
    }

    @Test
    void profilerKeepsHeldItemCategoriesDistinctFromWorld() {
        assertEquals(RenderPerformanceProfiler.Scene.ITEM, RenderPerformanceProfiler.scene(RenderScene.HELD_ITEM));
        assertEquals(RenderPerformanceProfiler.Scene.ITEM, RenderPerformanceProfiler.scene(RenderScene.HELD_ITEM_NO_PHYSICS));
        assertEquals(RenderPerformanceProfiler.Scene.INVENTORY, RenderPerformanceProfiler.scene(RenderScene.HELD_ITEM_INVENTORY));
        assertEquals(RenderPerformanceProfiler.Scene.PAPERDOLL, RenderPerformanceProfiler.scene(RenderScene.HELD_ITEM_PAPERDOLL));
        assertEquals(RenderPerformanceProfiler.Scene.WORLD, RenderPerformanceProfiler.scene(RenderScene.WORLD));
    }
}
