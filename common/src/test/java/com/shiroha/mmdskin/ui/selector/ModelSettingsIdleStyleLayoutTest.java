package com.shiroha.mmdskin.ui.selector;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelSettingsIdleStyleLayoutTest {
    @Test
    void idleStyleControlRemainsReachableInSmallScrollableSettingsPanels() {
        for (int height : new int[]{180, 240, 480, 900}) {
            ModelSettingsLayout top = ModelSettingsLayout.create(320, height, 0);
            assertTrue(top.eyeCard.bottom() < top.idleStyleCard.y);
            assertTrue(top.idleStyleCard.bottom() < top.scaleCard.y);
            assertEquals(3, top.idleStyleButtons.length);
            if (height >= 240) {
                assertTrue(top.idleStyleCard.bottom() <= top.viewport.bottom());
            }
            double scroll = top.idleStyleCard.y - top.viewport.y;
            ModelSettingsLayout visible = ModelSettingsLayout.create(320, height, scroll);
            int previousRight = visible.idleStyleCard.x;
            for (var button : visible.idleStyleButtons) {
                assertTrue(button.x > previousRight);
                assertTrue(button.right() < visible.idleStyleCard.right());
                assertTrue(button.y > visible.idleStyleCard.y);
                assertTrue(button.bottom() < visible.idleStyleCard.bottom());
                assertTrue(visible.contentHit(button, button.centerX(), button.centerY()));
                assertTrue(visible.contentHit(visible.idleMappingButton, button.centerX(), button.centerY()));
                assertFalse(visible.contentHit(button, button.centerX(), visible.saveButton.centerY()));
                previousRight = button.right();
            }
        }
    }
}
