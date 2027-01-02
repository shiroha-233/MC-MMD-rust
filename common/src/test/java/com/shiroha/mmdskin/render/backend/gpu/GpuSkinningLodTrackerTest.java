package com.shiroha.mmdskin.render.backend.gpu;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GpuSkinningLodTrackerTest {

    @Test
    void upgradesSkinningWhenHigherDetailIsNeededAndSkipsLowerDetailReuse() {
        var tracker = new GpuSkinningLodTracker();

        // Revision 1: Shadow Pass 先用 LOD2
        assertTrue(tracker.needsUpload(1L));
        assertTrue(tracker.needsSkinning(1L, 2));
        tracker.markUploaded(1L);
        tracker.markSkinned(1L, 2);

        // 同帧无需重复上传；再次渲染 LOD2 跳过蒙皮
        assertFalse(tracker.needsUpload(1L));
        assertFalse(tracker.needsSkinning(1L, 2));

        // 同帧 Main Pass 需要 LOD0 -> 必须补跑 LOD0 蒙皮，但不重复上传骨骼/Morph
        assertTrue(tracker.needsSkinning(1L, 0));
        tracker.markSkinned(1L, 0);

        // 随后 Outline LOD1 / PaperDoll LOD1 全部复用，不再重复蒙皮
        assertFalse(tracker.needsSkinning(1L, 1));
        assertFalse(tracker.needsSkinning(1L, 2));
        assertFalse(tracker.needsSkinning(1L, 0));

        // Revision 2 到来 -> 需要上传并重新蒙皮
        assertTrue(tracker.needsUpload(2L));
        assertTrue(tracker.needsSkinning(2L, 2));
        tracker.markUploaded(2L);
        tracker.markSkinned(2L, 2);
        assertFalse(tracker.needsSkinning(2L, 2));
    }
}
