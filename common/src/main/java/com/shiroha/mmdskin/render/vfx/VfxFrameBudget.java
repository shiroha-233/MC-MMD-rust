package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.vfx.OwnerKey;
import java.util.*;

import static com.shiroha.mmdskin.vfx.VfxLimits.*;

/**
 * Allocate by last visible demand, in local / distance order. Current occupancy is a hard second
 * ceiling: render order can change and lower-priority particles are allowed to finish their lives.
 */
final class VfxFrameBudget {
    record Counts(int emitters, int particles, int trails) {
        static final Counts NONE = new Counts(0, 0, 0);
        Counts {
            if (emitters < 0 || particles < 0 || trails < 0) throw new IllegalArgumentException();
        }
        Counts plus(Counts b) { return new Counts(emitters + b.emitters, particles + b.particles, trails + b.trails); }
        Counts minus(Counts b) { return new Counts(emitters - b.emitters, particles - b.particles, trails - b.trails); }
        Counts min(Counts b) {
            return new Counts(Math.min(emitters, b.emitters), Math.min(particles, b.particles), Math.min(trails, b.trails));
        }
    }
    static final Counts GLOBAL = new Counts(MAX_EMITTERS_GLOBAL, MAX_PARTICLES_GLOBAL, MAX_TRAILS_GLOBAL);
    static final Counts OWNER = new Counts(MAX_EMITTERS_PER_OWNER, MAX_PARTICLES_PER_OWNER, MAX_TRAILS_PER_OWNER);
    private static final class Entry {
        long lastFrame = Long.MIN_VALUE;
        double priority;
        Counts demand = Counts.NONE;
        Counts allowed = OWNER;
        Counts live = Counts.NONE;
    }

    private final Map<OwnerKey, Entry> entries = new LinkedHashMap<>();
    private final List<Entry> ranked = new ArrayList<>();
    private long frame = Long.MIN_VALUE;
    private Counts total = Counts.NONE;

    Counts request(long currentFrame, OwnerKey owner, double priority, Counts demand) {
        if (frame != currentFrame) {
            ranked.clear();
            for (Entry e : entries.values()) {
                if (e.lastFrame == currentFrame - 1) ranked.add(e);
                else e.allowed = OWNER;
            }
            ranked.sort(Comparator.comparingDouble(e -> e.priority));
            Counts remaining = GLOBAL;
            for (Entry e : ranked) {
                e.allowed = OWNER.min(remaining);
                remaining = remaining.minus(e.allowed.min(e.demand));
            }
            frame = currentFrame;
        }
        Entry e = entries.computeIfAbsent(owner, unused -> new Entry());
        e.lastFrame = currentFrame;
        e.priority = priority;
        e.demand = demand.min(OWNER);
        return e.allowed.min(GLOBAL.minus(total).plus(e.live));
    }

    void commit(OwnerKey owner, Counts live) {
        Entry e = entries.get(owner);
        if (e == null || !OWNER.min(live).equals(live)) throw new IllegalStateException("Invalid VFX owner budget");
        Counts next = total.minus(e.live).plus(live);
        if (!next.min(GLOBAL).equals(next)) throw new IllegalStateException("VFX global budget exceeded");
        total = next;
        e.live = live;
    }

    void release(OwnerKey owner) {
        Entry removed = entries.remove(owner);
        if (removed != null) total = total.minus(removed.live);
    }

    Counts total() { return total; }

    void clear() {
        ranked.clear();
        entries.clear();
        total = Counts.NONE;
        frame = Long.MIN_VALUE;
    }
}
