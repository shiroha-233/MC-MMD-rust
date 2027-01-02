package com.shiroha.mmdskin.ui.vfx;

/** Pure layout for the model-level VFX settings, budgets and diagnostics list. */
public final class VfxModelSettingsLayout {
    public static final int ROW_STEP = 20;
    public static final int CARD_LINE = 12;

    public final UiRect panel, header, viewport, scrollTrack, scrollThumb;
    public final UiRect modelOverrideButton;
    public final UiRect globalToggle, localToggle, remoteToggle;
    public final UiRect particleMinus, particleSlider, particlePlus;
    public final UiRect trailMinus, trailSlider, trailPlus;
    public final UiRect openPreviewButton, refreshButton;
    public final UiRect backButton, doneButton;
    public final double scrollOffset;
    public final int maxScroll;

    private VfxModelSettingsLayout(int width, int height, double requestedOffset, int diagnosticLines) {
        int panelWidth = Math.max(1, Math.min(Math.max(300, width - 40), 560));
        int panelHeight = Math.max(1, Math.min(height - 20, 520));
        panel = new UiRect(Math.max(0, (width - panelWidth) / 2), Math.max(0, (height - panelHeight) / 2),
                panelWidth, panelHeight);
        header = new UiRect(panel.x + 8, panel.y + 6, Math.max(1, panel.w - 16), 20);
        int buttonHeight = panelHeight < 220 ? 12 : 16;
        int gap = 3;
        doneButton = new UiRect(header.x, panel.bottom() - 5 - buttonHeight, (header.w - gap) / 2, buttonHeight);
        backButton = new UiRect(doneButton.right() + gap, doneButton.y,
                header.w - doneButton.w - gap, buttonHeight);
        int contentTop = header.bottom() + 2;
        viewport = new UiRect(header.x, contentTop, header.w,
                Math.max(1, backButton.y - 5 - contentTop));
        int contentHeight = controlsHeight() + Math.max(1, diagnosticLines) * CARD_LINE + 10;
        maxScroll = Math.max(0, contentHeight - viewport.h);
        scrollOffset = clamp(requestedOffset, maxScroll);

        int cardW = Math.max(1, viewport.w - (maxScroll > 0 ? 8 : 0));
        int y = viewport.y - (int) Math.round(scrollOffset);
        modelOverrideButton = new UiRect(viewport.x, y, cardW, 18);
        int third = Math.max(1, (cardW - 8) / 3);
        globalToggle = new UiRect(viewport.x, y + 22, third, 18);
        localToggle = new UiRect(globalToggle.right() + 4, y + 22, third, 18);
        remoteToggle = new UiRect(localToggle.right() + 4, y + 22,
                Math.max(1, cardW - 2 * (third + 4)), 18);
        particleMinus = new UiRect(viewport.x, y + 46, 16, 16);
        particlePlus = new UiRect(viewport.right() - (maxScroll > 0 ? 8 : 0) - 16, y + 46, 16, 16);
        particleSlider = new UiRect(particleMinus.right() + 4, y + 46,
                Math.max(1, particlePlus.x - particleMinus.right() - 8), 16);
        trailMinus = new UiRect(viewport.x, y + 68, 16, 16);
        trailPlus = new UiRect(particlePlus.x, y + 68, 16, 16);
        trailSlider = new UiRect(particleSlider.x, y + 68, particleSlider.w, 16);
        openPreviewButton = new UiRect(viewport.x, y + 90, (cardW - 4) / 2, 18);
        refreshButton = new UiRect(openPreviewButton.right() + 4, y + 90,
                cardW - openPreviewButton.w - 4, 18);

        if (maxScroll > 0) {
            scrollTrack = new UiRect(viewport.right() - 4, viewport.y, 4, viewport.h);
            int thumbH = Math.min(viewport.h, Math.max(10, viewport.h * viewport.h / Math.max(1, contentHeight)));
            int thumbY = viewport.y + (int) Math.round((viewport.h - thumbH) * scrollOffset / maxScroll);
            scrollThumb = new UiRect(scrollTrack.x, thumbY, scrollTrack.w, thumbH);
        } else {
            scrollTrack = scrollThumb = UiRect.empty();
        }
    }

    public static int controlsHeight() {
        return 114;
    }

    public static VfxModelSettingsLayout create(int width, int height, double offset, int diagnosticLines) {
        return new VfxModelSettingsLayout(width, height, offset, diagnosticLines);
    }

    public double scrollBy(double wheel) {
        return clamp(scrollOffset - wheel * 24, maxScroll);
    }

    public double scrollToThumb(double top) {
        int travel = scrollTrack.h - scrollThumb.h;
        return travel <= 0 ? scrollOffset : clamp((top - scrollTrack.y) * maxScroll / travel, maxScroll);
    }

    public boolean contentHit(UiRect rect, double x, double y) {
        return viewport.contains(x, y) && rect.contains(x, y);
    }

    private static double clamp(double value, int max) {
        return Double.isFinite(value) ? Math.max(0, Math.min(max, value)) : 0;
    }

    public static final class UiRect {
        public final int x, y, w, h;

        public UiRect(int x, int y, int w, int h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }

        static UiRect empty() { return new UiRect(0, 0, 0, 0); }
        public int right() { return x + w; }
        public int bottom() { return y + h; }
        public int centerX() { return x + w / 2; }
        public int centerY() { return y + h / 2; }
        public boolean contains(double px, double py) {
            return w > 0 && h > 0 && px >= x && py >= y && px < right() && py < bottom();
        }
    }
}
