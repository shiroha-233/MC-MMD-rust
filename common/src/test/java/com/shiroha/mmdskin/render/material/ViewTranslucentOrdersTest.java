package com.shiroha.mmdskin.render.material;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

class ViewTranslucentOrdersTest {

    @Test
    void separatesWorldLodSlotsFromFirstPersonAndGui() {
        try (var orders = new ViewTranslucentOrders()) {
            var lod0 = orders.get(false, false, 0);
            var lod1 = orders.get(false, false, 1);
            var lod2 = orders.get(false, false, 2);
            var fp = orders.get(false, true, 0);
            var gui = orders.get(true, false, 1);

            assertSame(lod0, orders.get(false, false));
            assertSame(lod2, orders.get(false, false, 99));
            assertSame(lod0, orders.get(false, false, -5));
            assertNotSame(lod0, lod1);
            assertNotSame(lod1, lod2);
            assertNotSame(lod0, fp);
            assertNotSame(lod0, gui);
            assertNotSame(fp, gui);
        }
    }
}
