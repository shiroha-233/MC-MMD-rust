package com.shiroha.mmdskin.vfx.simulation;

import com.shiroha.mmdskin.vfx.VfxLimits;
import com.shiroha.mmdskin.vfx.VfxManifest;
import org.joml.Matrix4dc;

/**
 * Fixed-capacity ring-buffer ribbon trail history for a pair of world-space endpoints. Pure Java (no MC/GL).
 *
 * <ul>
 *   <li>Caller samples at most once per real frame (e.g. deduplicated by RenderFrameClock). Repeated calls at the same
 *       or earlier logical timestamp never append duplicate points, so VR eyes / shadow / repeated views are safe.</li>
 *   <li>Break rules (implementation_plan.md §7): adjacent sample gap &gt; 0.2s, either endpoint jumping &gt; 3 blocks,
 *       endpoint generation change, explicit {@link #breakBand()}, {@link #onHidden()}, clear. Degenerate cross-sections
 *       (endpoints coincident within 1e-5 blocks) are skipped without storing a section.</li>
 *   <li>Ring buffer holds up to {@code maxSegments} cross-sections (2..128). Logical order is always newest to oldest,
 *       wrapping seamlessly across physical capacity boundaries. Start/end order is never swapped by camera direction.</li>
 *   <li>Output per cross-section is 2 endpoints in order (start, end), 9 floats each:
 *       cameraRelativeX, cameraRelativeY, cameraRelativeZ, linearR, linearG, linearB, linearA, u, v.
 *       So a strip of n sections has 2n vertices (18n floats) and 6(n-1) connected indices (6 per non-broken bridge).
 *       U is normalized arc length [0,1] from newest (0) to oldest (1) within each continuous run, V is 0 on start and
 *       1 on end. Color interpolates in linear space from colorStart to colorEnd by normalized section age (age/lifetime),
 *       multiplied by the live alpha multiplier.</li>
 * </ul>
 */
public final class RibbonHistory {
    public static final double MAX_SAMPLE_INTERVAL_SECONDS = 0.2;
    public static final double MAX_ENDPOINT_JUMP_BLOCKS = 3.0;
    public static final double MIN_ENDPOINT_DISTANCE_SQ = 1e-10;
    public static final double MIN_MOVEMENT_SQ = 1e-8;

    public static final int ENDPOINT_FLOATS = 9;
    public static final int SECTION_FLOATS = 2 * ENDPOINT_FLOATS;

    private final int maxSegments;
    private final float lifetime;
    private final float startR, startG, startB, startA;
    private final float endR, endG, endB, endA;

    // Ring storage: logical index 0 = newest, physical = (head - 1 - i) mod maxSegments.
    private final double[] startX, startY, startZ;
    private final double[] endX, endY, endZ;
    private final double[] sampleTime;
    private final long[] endpointGeneration;
    private final boolean[] brokenAfter; // physical slot: true = no bridge to next older logical section

    private int head;
    private int count;
    private boolean pendingBreak = true;
    private double lastSampleSeconds = Double.NaN;
    private long lastGeneration = Long.MIN_VALUE;
    private boolean hasLastGeneration;
    private float alphaMultiplier = 1.0f;

    // Evaluated contiguous run cache (newest -> oldest). Zero allocation per frame.
    private final int[] visibleLogicalIndex;
    private final boolean[] evaluatedBreakBefore;
    private final float[] evaluatedU;
    private int visibleSectionCount;
    private double evaluatedAtSeconds = Double.NaN;
    private boolean dirty = true;

    private long breakCount;
    private long degenerateSkippedCount;
    private long expiredSectionCount;
    private long overwrittenSectionCount;

    public RibbonHistory(VfxManifest.RibbonTrailEffect effect) {
        this(effect.maxSegments(), effect.lifetime(), effect.colorStart(), effect.colorEnd());
    }

    public RibbonHistory(int maxSegments, float lifetime,
                         VfxManifest.Rgba colorStart, VfxManifest.Rgba colorEnd) {
        if (maxSegments < 2) {
            throw new IllegalArgumentException("maxSegments must be >= 2: " + maxSegments);
        }
        this.maxSegments = Math.min(maxSegments, VfxLimits.MAX_TRAIL_SEGMENTS);
        this.lifetime = Float.isFinite(lifetime) && lifetime > 0f ? lifetime : 0.18f;
        VfxManifest.Rgba cs = colorStart != null ? colorStart : new VfxManifest.Rgba(1f, 1f, 1f, 1f);
        VfxManifest.Rgba ce = colorEnd != null ? colorEnd : new VfxManifest.Rgba(1f, 1f, 1f, 0f);
        this.startR = VfxSimColor.srgbToLinear(cs.r());
        this.startG = VfxSimColor.srgbToLinear(cs.g());
        this.startB = VfxSimColor.srgbToLinear(cs.b());
        this.startA = VfxSimColor.clamp01(cs.a());
        this.endR = VfxSimColor.srgbToLinear(ce.r());
        this.endG = VfxSimColor.srgbToLinear(ce.g());
        this.endB = VfxSimColor.srgbToLinear(ce.b());
        this.endA = VfxSimColor.clamp01(ce.a());

        int n = this.maxSegments;
        startX = new double[n];
        startY = new double[n];
        startZ = new double[n];
        endX = new double[n];
        endY = new double[n];
        endZ = new double[n];
        sampleTime = new double[n];
        endpointGeneration = new long[n];
        brokenAfter = new boolean[n];

        visibleLogicalIndex = new int[n];
        evaluatedBreakBefore = new boolean[n];
        evaluatedU = new float[n];
    }

    public int maxSegments() {
        return maxSegments;
    }

    public float lifetime() {
        return lifetime;
    }

    /** Number of stored cross-sections (including ones not yet pruned by evaluate). */
    public int storedCount() {
        return count;
    }

    public long breakCount() {
        return breakCount;
    }

    public long degenerateSkippedCount() {
        return degenerateSkippedCount;
    }

    public long expiredSectionCount() {
        return expiredSectionCount;
    }

    public long overwrittenSectionCount() {
        return overwrittenSectionCount;
    }

    /** Explicitly breaks continuity (re-trigger of same effect, endpoint generation change, etc.). */
    public void breakBand() {
        if (count > 0) {
            brokenAfter[physicalIndexOf(0)] = true;
        }
        pendingBreak = true;
        breakCount++;
        dirty = true;
    }

    /** Call when the owner model is hidden: breaks continuity so hidden gaps never connect. */
    public void onHidden() {
        breakBand();
    }

    /** Clears all history and resets sampling baselines. Keeps statistics counters. */
    public void clear() {
        head = 0;
        count = 0;
        pendingBreak = true;
        lastSampleSeconds = Double.NaN;
        hasLastGeneration = false;
        visibleSectionCount = 0;
        evaluatedAtSeconds = Double.NaN;
        dirty = true;
    }

    public void reset() {
        clear();
        breakCount = 0L;
        degenerateSkippedCount = 0L;
        expiredSectionCount = 0L;
        overwrittenSectionCount = 0L;
    }

    /** Live alpha envelope multiplier; takes effect on next write immediately even without clock change. */
    public void setAlphaMultiplier(float alphaMultiplier) {
        this.alphaMultiplier = Float.isFinite(alphaMultiplier) ? VfxSimColor.clamp01(alphaMultiplier) : 1.0f;
    }

    public float alphaMultiplier() {
        return alphaMultiplier;
    }

    /** Samples endpoint positions from socket matrices (m30, m31, m32) and appends if valid and non-duplicate. */
    public boolean sample(double nowSeconds, Matrix4dc startSocket, Matrix4dc endSocket,
                          boolean active, boolean visible) {
        return sample(nowSeconds, startSocket, endSocket, active, visible, 0L);
    }

    public boolean sample(double nowSeconds, Matrix4dc startSocket, Matrix4dc endSocket,
                          boolean active, boolean visible, long generation) {
        if (!active || !visible || startSocket == null || endSocket == null) {
            if (!active || !visible) {
                breakBand();
            }
            return false;
        }
        if (isDegeneratePose(startSocket) || isDegeneratePose(endSocket)) {
            return false;
        }
        return sample(nowSeconds,
                startSocket.m30(), startSocket.m31(), startSocket.m32(),
                endSocket.m30(), endSocket.m31(), endSocket.m32(),
                generation);
    }

    public boolean sample(double nowSeconds,
                          double sx, double sy, double sz,
                          double ex, double ey, double ez) {
        return sample(nowSeconds, sx, sy, sz, ex, ey, ez, 0L);
    }

    /**
     * Attempts to record one cross-section at logical time {@code nowSeconds}.
     * Ignores non-finite positions (marks a break), non-advancing timestamps, degenerate cross-sections and
     * near-zero motion duplicates. Inserts a break instead of bridging when time gap &gt; 0.2s, endpoint jump &gt; 3 blocks
     * or endpoint generation changes.
     *
     * @return true if a new cross-section was stored
     */
    public boolean sample(double nowSeconds,
                          double sx, double sy, double sz,
                          double ex, double ey, double ez,
                          long endpointGeneration) {
        if (!Double.isFinite(nowSeconds) || !Double.isFinite(sx) || !Double.isFinite(sy) || !Double.isFinite(sz)
                || !Double.isFinite(ex) || !Double.isFinite(ey) || !Double.isFinite(ez)) {
            breakBand();
            return false;
        }
        // Same timestamp (multiple views/frames before next tick) or backwards clock: never append.
        if (Double.isFinite(lastSampleSeconds) && nowSeconds <= lastSampleSeconds) {
            return false;
        }

        double dx = ex - sx, dy = ey - sy, dz = ez - sz;
        if (dx * dx + dy * dy + dz * dz < MIN_ENDPOINT_DISTANCE_SQ) {
            lastSampleSeconds = nowSeconds;
            degenerateSkippedCount++;
            return false;
        }

        pruneExpired(nowSeconds);

        boolean breakHere = pendingBreak;
        if (count > 0) {
            int newestPhys = physicalIndexOf(0);
            if (nowSeconds - sampleTime[newestPhys] > MAX_SAMPLE_INTERVAL_SECONDS) {
                breakHere = true;
            }
            if (movedSq(newestPhys, sx, sy, sz, ex, ey, ez, true) > MAX_ENDPOINT_JUMP_BLOCKS * MAX_ENDPOINT_JUMP_BLOCKS) {
                breakHere = true;
            }
            if (hasLastGeneration && endpointGeneration != lastGeneration) {
                breakHere = true;
            }
            // Low-speed filtering: skip near-identical cross-sections without updating last point time.
            if (movedSq(newestPhys, sx, sy, sz, ex, ey, ez, false) < MIN_MOVEMENT_SQ
                    && !hasEndpointSideMoved(newestPhys, sx, sy, sz, ex, ey, ez)) {
                lastSampleSeconds = nowSeconds;
                return false;
            }
        }

        if (count == maxSegments) {
            overwrittenSectionCount++;
        } else {
            count++;
        }
        head = (head + 1) % maxSegments;
        int phys = physicalIndexOf(0); // newest is at (head - 1)
        startX[phys] = sx;
        startY[phys] = sy;
        startZ[phys] = sz;
        endX[phys] = ex;
        endY[phys] = ey;
        endZ[phys] = ez;
        sampleTime[phys] = nowSeconds;
        this.endpointGeneration[phys] = endpointGeneration;
        brokenAfter[phys] = false;
        if (count > 1) {
            int previousNewestPhys = physicalIndexOf(1);
            brokenAfter[previousNewestPhys] = breakHere;
        }
        if (breakHere) {
            breakCount++;
        }
        pendingBreak = false;
        lastSampleSeconds = nowSeconds;
        lastGeneration = endpointGeneration;
        hasLastGeneration = true;
        dirty = true;
        return true;
    }

    private boolean hasEndpointSideMoved(int newestPhys, double sx, double sy, double sz,
                                          double ex, double ey, double ez) {
        double dsx = sx - startX[newestPhys], dsy = sy - startY[newestPhys], dsz = sz - startZ[newestPhys];
        double dex = ex - endX[newestPhys], dey = ey - endY[newestPhys], dez = ez - endZ[newestPhys];
        return dsx * dsx + dsy * dsy + dsz * dsz >= MIN_MOVEMENT_SQ
                || dex * dex + dey * dey + dez * dez >= MIN_MOVEMENT_SQ;
    }

    private double movedSq(int newestPhys, double sx, double sy, double sz,
                           double ex, double ey, double ez, boolean eitherEndpoint) {
        if (eitherEndpoint) {
            double dsx = sx - startX[newestPhys], dsy = sy - startY[newestPhys], dsz = sz - startZ[newestPhys];
            double dex = ex - endX[newestPhys], dey = ey - endY[newestPhys], dez = ez - endZ[newestPhys];
            return Math.max(dsx * dsx + dsy * dsy + dsz * dsz, dex * dex + dey * dey + dez * dez);
        }
        double mxOld = 0.5 * (startX[newestPhys] + endX[newestPhys]);
        double myOld = 0.5 * (startY[newestPhys] + endY[newestPhys]);
        double mzOld = 0.5 * (startZ[newestPhys] + endZ[newestPhys]);
        double mxNew = 0.5 * (sx + ex), myNew = 0.5 * (sy + ey), mzNew = 0.5 * (sz + ez);
        double dx = mxNew - mxOld, dy = myNew - myOld, dz = mzNew - mzOld;
        return dx * dx + dy * dy + dz * dz;
    }

    /** Ages and prunes expired sections and refreshes visible section list for the given logical time. */
    public void evaluate(double nowSeconds) {
        if (Double.isFinite(nowSeconds)) {
            pruneExpired(nowSeconds);
        }
        if (!dirty && Double.compare(evaluatedAtSeconds, nowSeconds) == 0) {
            return;
        }
        evaluatedAtSeconds = nowSeconds;
        dirty = false;
        visibleSectionCount = 0;

        for (int i = 0; i < count; i++) {
            int phys = physicalIndexOf(i);
            boolean breakBefore = (visibleSectionCount == 0)
                    || (i > 0 && brokenAfter[physicalIndexOf(i - 1)]);
            if (visibleSectionCount > 0 && !breakBefore) {
                // Continuous run so far: accumulate midpoint arc length relative to run start.
                double mx = 0.5 * (startX[phys] + endX[phys]);
                double my = 0.5 * (startY[phys] + endY[phys]);
                double mz = 0.5 * (startZ[phys] + endZ[phys]);
                int prevPhys = physicalIndexOf(visibleLogicalIndex[visibleSectionCount - 1]);
                double pmx = 0.5 * (startX[prevPhys] + endX[prevPhys]);
                double pmy = 0.5 * (startY[prevPhys] + endY[prevPhys]);
                double pmz = 0.5 * (startZ[prevPhys] + endZ[prevPhys]);
                double stepLen = Math.sqrt((mx - pmx) * (mx - pmx) + (my - pmy) * (my - pmy) + (mz - pmz) * (mz - pmz));
                evaluatedU[visibleSectionCount] = evaluatedU[visibleSectionCount - 1] + (float) stepLen;
            } else {
                evaluatedU[visibleSectionCount] = 0f;
            }
            visibleLogicalIndex[visibleSectionCount] = i;
            evaluatedBreakBefore[visibleSectionCount] = breakBefore;
            visibleSectionCount++;
        }
        // Normalize U to [0, 1] per continuous run (0 = newest in run, 1 = oldest in run).
        int runStart = 0;
        while (runStart < visibleSectionCount) {
            int runEnd = runStart + 1;
            while (runEnd < visibleSectionCount && !evaluatedBreakBefore[runEnd]) {
                runEnd++;
            }
            float total = evaluatedU[runEnd - 1] - evaluatedU[runStart];
            float inv = total > 1e-6f ? 1.0f / total : 0f;
            for (int k = runStart; k < runEnd; k++) {
                evaluatedU[k] = (evaluatedU[k] - evaluatedU[runStart]) * inv;
            }
            runStart = runEnd;
        }
    }

    private void pruneExpired(double nowSeconds) {
        while (count > 0) {
            int oldestPhys = physicalIndexOf(count - 1);
            if (nowSeconds - sampleTime[oldestPhys] >= lifetime) {
                count--;
                expiredSectionCount++;
                if (count > 0) {
                    brokenAfter[physicalIndexOf(count - 1)] = true;
                }
                dirty = true;
            } else {
                break;
            }
        }
        if (count == 0) {
            pendingBreak = true;
            head = 0;
        }
    }

    /** Number of visible cross-sections after the last {@link #evaluate(double)} (or auto-evaluated at last time). */
    public int sectionCount() {
        ensureEvaluated();
        return visibleSectionCount;
    }

    /** Number of vertices written by {@link #writeStripVertices} (= 2 * sectionCount()). */
    public int vertexCount() {
        return sectionCount() * 2;
    }

    /**
     * True when section {@code sectionIndex} (0..sectionCount-1, newest first) starts a new continuous band and must
     * NOT be bridged by a triangle from sectionIndex-1. Section 0 is always true.
     */
    public boolean isBreakBefore(int sectionIndex) {
        ensureEvaluated();
        return evaluatedBreakBefore[sectionIndex];
    }

    /** Writes 2 vertices per visible section (start then end) in triangle-strip order, 9 floats per vertex. */
    public int writeStripVertices(float[] out, int offset, double camX, double camY, double camZ) {
        int sections = sectionCount();
        if (out == null || sections == 0 || offset < 0) {
            return 0;
        }
        int maxSections = (out.length - offset) / SECTION_FLOATS;
        if (maxSections <= 0) {
            return 0;
        }
        sections = Math.min(sections, maxSections);
        for (int s = 0; s < sections; s++) {
            int phys = physicalIndexOf(visibleLogicalIndex[s]);
            double age = Math.max(0.0, evaluatedAtSeconds - sampleTime[phys]);
            float t = VfxSimColor.clamp01((float) (age / lifetime));
            float r = VfxSimColor.lerp(startR, endR, t);
            float g = VfxSimColor.lerp(startG, endG, t);
            float b = VfxSimColor.lerp(startB, endB, t);
            float a = VfxSimColor.lerp(startA, endA, t) * alphaMultiplier;
            float u = evaluatedU[s];

            int base = offset + s * SECTION_FLOATS;
            out[base] = (float) (startX[phys] - camX);
            out[base + 1] = (float) (startY[phys] - camY);
            out[base + 2] = (float) (startZ[phys] - camZ);
            out[base + 3] = r;
            out[base + 4] = g;
            out[base + 5] = b;
            out[base + 6] = a;
            out[base + 7] = u;
            out[base + 8] = 0f;

            int endBase = base + ENDPOINT_FLOATS;
            out[endBase] = (float) (endX[phys] - camX);
            out[endBase + 1] = (float) (endY[phys] - camY);
            out[endBase + 2] = (float) (endZ[phys] - camZ);
            out[endBase + 3] = r;
            out[endBase + 4] = g;
            out[endBase + 5] = b;
            out[endBase + 6] = a;
            out[endBase + 7] = u;
            out[endBase + 8] = 1f;
        }
        return sections * 2;
    }

    public int writeStripVertices(float[] out, double camX, double camY, double camZ) {
        return writeStripVertices(out, 0, camX, camY, camZ);
    }

    /**
     * Writes triangle indices for connected pairs of adjacent visible sections (skipping all breaks).
     * For a fully connected trail of n sections this produces 6*(n-1) indices (n=32 -> 186 indices, 64 vertices).
     * Winding per segment: (2i, 2i+1, 2i+2) and (2i+1, 2i+3, 2i+2).
     *
     * @return number of indices written
     */
    public int writeIndices(int[] out, int offset) {
        int sections = sectionCount();
        if (out == null || sections < 2 || offset < 0 || offset >= out.length) {
            return 0;
        }
        int written = 0;
        for (int s = 1; s < sections; s++) {
            if (isBreakBefore(s)) {
                continue;
            }
            if (offset + written + 6 > out.length) {
                break;
            }
            int prev = 2 * (s - 1);
            int cur = 2 * s;
            int p = offset + written;
            out[p] = prev;
            out[p + 1] = prev + 1;
            out[p + 2] = cur;
            out[p + 3] = prev + 1;
            out[p + 4] = cur + 1;
            out[p + 5] = cur;
            written += 6;
        }
        return written;
    }

    public int writeIndices(int[] out) {
        return writeIndices(out, 0);
    }

    public static int vertexFloatCount(int sections) {
        return Math.max(0, sections) * SECTION_FLOATS;
    }

    public static int maxIndexCount(int sections) {
        return Math.max(0, sections - 1) * 6;
    }

    private void ensureEvaluated() {
        if (dirty || Double.isNaN(evaluatedAtSeconds)) {
            evaluate(lastSampleSeconds);
        }
    }

    private int physicalIndexOf(int logicalNewestFirst) {
        return Math.floorMod(head - 1 - logicalNewestFirst, maxSegments);
    }

    private static boolean isDegeneratePose(Matrix4dc m) {
        return !Double.isFinite(m.m30()) || !Double.isFinite(m.m31()) || !Double.isFinite(m.m32());
    }
}
