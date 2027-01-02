package com.shiroha.mmdskin.render.material;

/** Bounded, lazy caches per view & LOD: world LOD0/1/2, first-person, and GUI mesh. */
public final class ViewTranslucentOrders implements AutoCloseable {
    private static final int WORLD_LOD_SLOTS = 3;
    private static final int FIRST_PERSON_SLOT = 3;
    private static final int GUI_SLOT = 4;
    private final TranslucentDrawOrder[] orders = new TranslucentDrawOrder[5];

    public TranslucentDrawOrder get(boolean gui, boolean firstPerson) {
        return get(gui, firstPerson, 0);
    }

    public TranslucentDrawOrder get(boolean gui, boolean firstPerson, int lodLevel) {
        int slot;
        if (gui) {
            slot = GUI_SLOT;
        } else if (firstPerson) {
            slot = FIRST_PERSON_SLOT;
        } else {
            slot = Math.max(0, Math.min(WORLD_LOD_SLOTS - 1, lodLevel));
        }
        if (orders[slot] == null) orders[slot] = new TranslucentDrawOrder();
        return orders[slot];
    }

    public long ramBytes() {
        long total = 0;
        for (var order : orders) if (order != null) total += order.ramBytes();
        return total;
    }

    public long vramBytes() {
        long total = 0;
        for (var order : orders) if (order != null) total += order.vramBytes();
        return total;
    }

    @Override public void close() {
        for (int i = 0; i < orders.length; i++) {
            if (orders[i] != null) orders[i].close();
            orders[i] = null;
        }
    }
}
