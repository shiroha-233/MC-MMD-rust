package com.shiroha.mmdskin.vfx.bedrock;

import java.util.Arrays;

/**
 * Compiled particle tint: constant RGBA, hex color, or a progress-sorted gradient (<=16 stops)
 * evaluated by an optional interpolant Molang expression (default: particle age / lifetime).
 */
public final class ParticleTint {
    public record Stop(float progress, float r, float g, float b, float a) { }

    private final Stop[] stops;
    private final MolangExpression interpolant;
    private final MolangExpression rExpr, gExpr, bExpr, aExpr;
    private final float fr, fg, fb, fa;

    public ParticleTint(Stop[] sortedStops, MolangExpression interpolant) {
        this(sortedStops, interpolant, null, null, null, null, 1f, 1f, 1f, 1f);
    }

    public static ParticleTint ofExpressions(MolangExpression r, MolangExpression g,
                                             MolangExpression b, MolangExpression a,
                                             float fallbackR, float fallbackG,
                                             float fallbackB, float fallbackA) {
        return new ParticleTint(null, null, r, g, b, a, fallbackR, fallbackG, fallbackB, fallbackA);
    }

    private ParticleTint(Stop[] sortedStops, MolangExpression interpolant,
                         MolangExpression rExpr, MolangExpression gExpr,
                         MolangExpression bExpr, MolangExpression aExpr,
                         float fr, float fg, float fb, float fa) {
        if (sortedStops == null || sortedStops.length == 0) {
            this.stops = new Stop[]{new Stop(0f, 1f, 1f, 1f, 1f)};
        } else {
            this.stops = sortedStops.clone();
        }
        this.interpolant = interpolant;
        this.rExpr = rExpr;
        this.gExpr = gExpr;
        this.bExpr = bExpr;
        this.aExpr = aExpr;
        this.fr = fr;
        this.fg = fg;
        this.fb = fb;
        this.fa = fa;
    }

    public int stopCount() {
        return stops.length;
    }

    public Stop firstStop() {
        return stops[0];
    }

    public Stop lastStop() {
        return stops[stops.length - 1];
    }

    /** Writes interpolated RGBA into out[0..3]. */
    public void evaluate(MolangContext ctx, double age, double lifetime, float[] out) {
        if (rExpr != null) {
            out[0] = (float) rExpr.evaluate(ctx, fr);
            out[1] = (float) gExpr.evaluate(ctx, fg);
            out[2] = (float) bExpr.evaluate(ctx, fb);
            out[3] = (float) aExpr.evaluate(ctx, fa);
            for (int i = 0; i < 4; i++) {
                if (!Float.isFinite(out[i])) {
                    out[i] = i == 3 ? fa : 1f;
                }
            }
            return;
        }
        if (stops.length == 1) {
            Stop s = stops[0];
            out[0] = s.r();
            out[1] = s.g();
            out[2] = s.b();
            out[3] = s.a();
            return;
        }
        double rawProgress = lifetime > 1e-6 ? age / lifetime : 1.0;
        double progress = interpolant != null
                ? interpolant.evaluate(ctx, rawProgress) : rawProgress;
        if (progress <= stops[0].progress()) {
            write(stops[0], out);
            return;
        }
        for (int i = 1; i < stops.length; i++) {
            Stop hi = stops[i];
            if (progress <= hi.progress()) {
                Stop lo = stops[i - 1];
                double span = hi.progress() - lo.progress();
                double t = span > 1e-6 ? (progress - lo.progress()) / span : 1.0;
                t = Math.max(0.0, Math.min(1.0, t));
                out[0] = (float) (lo.r() + (hi.r() - lo.r()) * t);
                out[1] = (float) (lo.g() + (hi.g() - lo.g()) * t);
                out[2] = (float) (lo.b() + (hi.b() - lo.b()) * t);
                out[3] = (float) (lo.a() + (hi.a() - lo.a()) * t);
                return;
            }
        }
        write(stops[stops.length - 1], out);
    }

    private static void write(Stop s, float[] out) {
        out[0] = s.r();
        out[1] = s.g();
        out[2] = s.b();
        out[3] = s.a();
    }

    public static Stop[] sortAndClampStops(Stop[] input) {
        Stop[] copy = input.clone();
        Arrays.sort(copy, (a, b) -> Float.compare(a.progress(), b.progress()));
        return copy;
    }
}
