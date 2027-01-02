package com.shiroha.mmdskin.vfx.bedrock;

/**
 * Compiled emitter spawn shape. Offsets and directions are in socket-local space and in blocks.
 * A direction explicitly set to (0,0,0) preserves zero initial direction (stationary particle).
 */
public final class ParticleShape {
    public enum Kind { POINT, SPHERE, BOX, DISC }

    private final Kind kind;
    private final MolangExpression offX, offY, offZ;
    private final float fallbackOx, fallbackOy, fallbackOz;
    private final boolean hasDirection;
    private final MolangExpression dirX, dirY, dirZ;
    private final float radius;
    private final float halfX, halfY, halfZ;
    private final float normalX, normalY, normalZ;
    private final boolean surfaceOnly;

    public ParticleShape(Kind kind,
                         MolangExpression offX, MolangExpression offY, MolangExpression offZ,
                         float fallbackOx, float fallbackOy, float fallbackOz,
                         boolean hasDirection,
                         MolangExpression dirX, MolangExpression dirY, MolangExpression dirZ,
                         float radius, float halfX, float halfY, float halfZ,
                         float normalX, float normalY, float normalZ, boolean surfaceOnly) {
        this.kind = kind;
        this.offX = offX;
        this.offY = offY;
        this.offZ = offZ;
        this.fallbackOx = fallbackOx;
        this.fallbackOy = fallbackOy;
        this.fallbackOz = fallbackOz;
        this.hasDirection = hasDirection;
        this.dirX = dirX;
        this.dirY = dirY;
        this.dirZ = dirZ;
        this.radius = radius;
        this.halfX = halfX;
        this.halfY = halfY;
        this.halfZ = halfZ;
        this.normalX = normalX;
        this.normalY = normalY;
        this.normalZ = normalZ;
        this.surfaceOnly = surfaceOnly;
    }

    public Kind kind() {
        return kind;
    }

    public float radius() {
        return radius;
    }

    public boolean hasDirection() {
        return hasDirection;
    }

    /** Writes spawn offset (socket-local blocks) into out[0..2]. */
    public void sampleOffset(MolangContext ctx, float[] out) {
        switch (kind) {
            case POINT -> {
                out[0] = fallbackOx;
                out[1] = fallbackOy;
                out[2] = fallbackOz;
            }
            case SPHERE -> {
                double rx = ctx.nextRandomUnit();
                double ry = ctx.nextRandomUnit();
                double rz = ctx.nextRandomUnit();
                double u = 2.0 * rx - 1.0;
                double theta = 2.0 * Math.PI * ry;
                double s = Math.sqrt(Math.max(0.0, 1.0 - u * u));
                double r = surfaceOnly ? radius : radius * Math.cbrt(rz);
                out[0] = (float) (r * s * Math.cos(theta));
                out[1] = (float) (r * u);
                out[2] = (float) (r * s * Math.sin(theta));
            }
            case BOX -> {
                double rx = ctx.nextRandomUnit();
                double ry = ctx.nextRandomUnit();
                double rz = ctx.nextRandomUnit();
                double sx = surfaceOnly ? (rx < 0.5 ? -1.0 : 1.0) : (2.0 * rx - 1.0);
                out[0] = (float) (sx * halfX);
                out[1] = (float) ((2.0 * ry - 1.0) * halfY);
                out[2] = (float) ((2.0 * rz - 1.0) * halfZ);
            }
            case DISC -> {
                double r = radius * Math.sqrt(ctx.nextRandomUnit());
                double angle = 2.0 * Math.PI * ctx.nextRandomUnit();
                double lx = r * Math.cos(angle);
                double lz = r * Math.sin(angle);
                float[] t1 = new float[3];
                float[] t2 = new float[3];
                basis(normalX, normalY, normalZ, t1, t2);
                out[0] = (float) (lx * t1[0] + lz * t2[0]);
                out[1] = (float) (lx * t1[1] + lz * t2[1]);
                out[2] = (float) (lx * t1[2] + lz * t2[2]);
            }
        }
        if (offX != null) {
            out[0] = (float) offX.evaluate(ctx, out[0]);
        }
        if (offY != null) {
            out[1] = (float) offY.evaluate(ctx, out[1]);
        }
        if (offZ != null) {
            out[2] = (float) offZ.evaluate(ctx, out[2]);
        }
        out[0] = clampOffset(out[0], fallbackOx);
        out[1] = clampOffset(out[1], fallbackOy);
        out[2] = clampOffset(out[2], fallbackOz);
    }

    private static float clampOffset(float v, float fallback) {
        if (!Float.isFinite(v)) {
            return fallback;
        }
        return Math.max(-1024f, Math.min(1024f, v));
    }

    /** Writes unit (or zero) initial direction into out[0..2]. Never randomizes an explicit zero vector. */
    public void sampleDirection(MolangContext ctx, float[] out) {
        if (hasDirection && dirX != null) {
            double dx = dirX.evaluate(ctx, 0.0);
            double dy = dirY.evaluate(ctx, 0.0);
            double dz = dirZ.evaluate(ctx, 0.0);
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (len > 1e-9 && Double.isFinite(len)) {
                out[0] = (float) (dx / len);
                out[1] = (float) (dy / len);
                out[2] = (float) (dz / len);
            } else {
                out[0] = 0f;
                out[1] = 0f;
                out[2] = 0f;
            }
            return;
        }
        switch (kind) {
            case SPHERE -> {
                double u = 2.0 * ctx.nextRandomUnit() - 1.0;
                double theta = 2.0 * Math.PI * ctx.nextRandomUnit();
                double s = Math.sqrt(Math.max(0.0, 1.0 - u * u));
                out[0] = (float) (s * Math.cos(theta));
                out[1] = (float) u;
                out[2] = (float) (s * Math.sin(theta));
            }
            case DISC -> {
                double len = Math.sqrt(normalX * normalX + normalY * normalY + normalZ * normalZ);
                if (len > 1e-6) {
                    out[0] = (float) (normalX / len);
                    out[1] = (float) (normalY / len);
                    out[2] = (float) (normalZ / len);
                } else {
                    out[0] = 0f;
                    out[1] = 1f;
                    out[2] = 0f;
                }
            }
            default -> {
                out[0] = 0f;
                out[1] = 1f;
                out[2] = 0f;
            }
        }
    }

    private static void basis(float nx, float ny, float nz, float[] t1, float[] t2) {
        double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
        double ux = len > 1e-6 ? nx / len : 0.0;
        double uy = len > 1e-6 ? ny / len : 1.0;
        double uz = len > 1e-6 ? nz / len : 0.0;
        if (Math.abs(uy) < 0.9) {
            double cx = -uz, cz = ux;
            double cl = Math.sqrt(cx * cx + cz * cz);
            t1[0] = (float) (cx / cl);
            t1[1] = 0f;
            t1[2] = (float) (cz / cl);
        } else {
            t1[0] = 1f;
            t1[1] = 0f;
            t1[2] = 0f;
        }
        t2[0] = (float) (uy * t1[2] - uz * t1[1]);
        t2[1] = (float) (uz * t1[0] - ux * t1[2]);
        t2[2] = (float) (ux * t1[1] - uy * t1[0]);
    }
}
