package com.shiroha.mmdskin.vfx.bedrock;

/**
 * Compiled billboard UV mapping in normalized atlas coordinates [0,1].
 * Static rectangle or flipbook with per-frame step/columns/rows and optional Molang index expression.
 */
public final class ParticleAtlasUv {
    private final float textureWidth;
    private final float textureHeight;
    private final MolangExpression uvX, uvY, uvW, uvH;
    private final boolean flipbook;
    private final MolangExpression frameExpr;
    private final MolangExpression baseX, baseY, sizeW, sizeH, stepX, stepY;
    private final int columns, rows, maxFrames;

    /** Static rectangle in pixel coordinates. */
    public ParticleAtlasUv(float textureWidth, float textureHeight,
                           MolangExpression uvX, MolangExpression uvY,
                           MolangExpression uvW, MolangExpression uvH) {
        this(textureWidth, textureHeight, uvX, uvY, uvW, uvH, false, null,
                null, null, null, null, null, null, 1, 1, 0);
    }

    /** Flipbook configuration (pixel-based UV and step). */
    public ParticleAtlasUv(float textureWidth, float textureHeight,
                           MolangExpression uvX, MolangExpression uvY,
                           MolangExpression uvW, MolangExpression uvH,
                           boolean flipbook, MolangExpression frameExpr,
                           MolangExpression baseX, MolangExpression baseY,
                           MolangExpression sizeW, MolangExpression sizeH,
                           MolangExpression stepX, MolangExpression stepY,
                           int columns, int rows, int maxFrames) {
        this.textureWidth = textureWidth > 0 ? textureWidth : 1f;
        this.textureHeight = textureHeight > 0 ? textureHeight : 1f;
        this.uvX = uvX;
        this.uvY = uvY;
        this.uvW = uvW;
        this.uvH = uvH;
        this.flipbook = flipbook;
        this.frameExpr = frameExpr;
        this.baseX = baseX;
        this.baseY = baseY;
        this.sizeW = sizeW;
        this.sizeH = sizeH;
        this.stepX = stepX;
        this.stepY = stepY;
        this.columns = Math.max(1, columns);
        this.rows = Math.max(1, rows);
        this.maxFrames = Math.max(0, maxFrames);
    }

    /** Writes normalized (u0, v0, u1, v1) into out[0..3]. */
    public void evaluate(MolangContext ctx, double age, double lifetime, float[] out) {
        double px = uvX != null ? uvX.evaluate(ctx, 0.0) : 0.0;
        double py = uvY != null ? uvY.evaluate(ctx, 0.0) : 0.0;
        double pw = uvW != null ? uvW.evaluate(ctx, textureWidth) : textureWidth;
        double ph = uvH != null ? uvH.evaluate(ctx, textureHeight) : textureHeight;
        if (flipbook) {
            double bx = baseX != null ? baseX.evaluate(ctx, 0.0) : px;
            double by = baseY != null ? baseY.evaluate(ctx, 0.0) : py;
            double bw = sizeW != null ? sizeW.evaluate(ctx, pw) : pw;
            double bh = sizeH != null ? sizeH.evaluate(ctx, ph) : ph;
            double progress = lifetime > 1e-6 ? age / lifetime : 1.0;
            double frameVal = frameExpr != null ? frameExpr.evaluate(ctx, progress * maxFrames) : progress * maxFrames;
            long frame = Math.max(0L, Math.min((long) maxFrames, (long) Math.floor(frameVal)));
            double sx, sy;
            if (stepX != null || stepY != null) {
                sx = stepX != null ? stepX.evaluate(ctx, 0.0) : 0.0;
                sy = stepY != null ? stepY.evaluate(ctx, 0.0) : 0.0;
            } else {
                long col = frame % columns;
                long row = frame / columns;
                sx = col * bw;
                sy = row * bh;
            }
            px = bx + sx * frame;
            py = by + sy * frame;
            pw = bw;
            ph = bh;
        }
        float u0 = clamp01((float) (px / textureWidth));
        float v0 = clamp01((float) (py / textureHeight));
        float u1 = clamp01((float) ((px + Math.max(0.0, pw)) / textureWidth));
        float v1 = clamp01((float) ((py + Math.max(0.0, ph)) / textureHeight));
        out[0] = u0;
        out[1] = v0;
        out[2] = u1;
        out[3] = v1;
    }

    private static float clamp01(float v) {
        return Float.isNaN(v) ? 0f : Math.max(0f, Math.min(1f, v));
    }
}
