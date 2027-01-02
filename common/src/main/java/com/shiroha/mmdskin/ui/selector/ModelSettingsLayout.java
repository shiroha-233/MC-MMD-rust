package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.config.ModelConfigData;

/** 设置内容独立滚动，标题和底部操作固定。 */
final class ModelSettingsLayout {
    private static final int EYE_HEIGHT = 48;
    private static final int CARD_HEIGHT = 35;
    private static final int TAIL_HEIGHT = 42;
    private static final int STYLE_HEIGHT = 144;
    private static final int PMX_HEIGHT = 38;
    private static final int PROP_OPTIONS_HEIGHT = 104;
    private static final int IDLE_STYLE_HEIGHT = 35;
    private static final int QUICK_HEIGHT = 47;
    private static final int VFX_CARD_HEIGHT = 68;
    private static final int TRANSFORM_ROW_HEIGHT = 28;
    private static final int TRANSFORM_HEIGHT = 38 + HeldPmxTransformControl.values().length * TRANSFORM_ROW_HEIGHT;
    private static final int SECTION_GAP = 4;
    private static final int CONTENT_HEIGHT = EYE_HEIGHT + CARD_HEIGHT * 2 + PMX_HEIGHT * 2
            + TAIL_HEIGHT + IDLE_STYLE_HEIGHT + STYLE_HEIGHT + QUICK_HEIGHT + VFX_CARD_HEIGHT
            + TRANSFORM_HEIGHT + PROP_OPTIONS_HEIGHT + SECTION_GAP * 11;
    final UiRect panel, header, viewport, scrollTrack, scrollThumb;
    final UiRect eyeCard, eyeToggle, eyeSlider, scaleCard, scaleSlider;
    final UiRect heldBlockCard, heldBlockSlider, tailCard, tailIdleToggle, tailMovementToggle;
    final UiRect idleStyleCard, idleMappingButton;
    final UiRect[] idleStyleButtons;
    final UiRect styleCard, styleStockingBtn, styleHairOutlineBtn, styleBangsBtn, styleThroughHairBtn;
    final UiRect styleFaceOutlineSlider, styleEyeLitSlider;
    final UiRect mainPmxCard, mainPmxPrev, mainPmxValue, mainPmxNext;
    final UiRect heldPmxCard, heldPmxPrev, heldPmxValue, heldPmxNext;
    final UiRect heldPmxTransformCard, heldPmxTransformReset;
    final UiRect heldPmxOptionsCard, heldPmxPhysicsToggle;
    final UiRect heldPmxBoneButton, heldPmxMotionButton, heldPmxTimelineButton;
    final UiRect[] heldPmxTransformSliders, heldPmxTransformMinus, heldPmxTransformPlus;
    final UiRect quickCard, saveButton, resetButton, animButton, doneButton;
    final UiRect vfxCard, vfxOverrideButton, vfxSettingsButton, vfxPreviewButton;
    final UiRect[] quickSlotButtons;
    final double scrollOffset;
    final int maxScroll;

    private ModelSettingsLayout(int width, int height, double requestedOffset) {
        int panelWidth = Math.max(1, Math.min(Math.max(168, Math.min(210, Math.round(width * 0.16f))), width - 20));
        int panelHeight = Math.max(1, height - 20);
        panel = new UiRect(Math.max(0, width - panelWidth - 10), 10, panelWidth, panelHeight);
        header = new UiRect(panel.x + 8, panel.y + 5, Math.max(1, panel.w - 16),
                Math.min(34, Math.max(20, panelHeight / 4)));

        // 小窗口优先留出滚动空间，按钮仍保留文字高度。
        int buttonHeight = Math.max(10, Math.min(16, (panelHeight - header.h - 89) / 4));
        int buttonGap = buttonHeight == 16 ? 4 : 2;
        doneButton = new UiRect(header.x, panel.bottom() - 6 - buttonHeight, header.w, buttonHeight);
        animButton = new UiRect(header.x, doneButton.y - buttonGap - buttonHeight, header.w, buttonHeight);
        resetButton = new UiRect(header.x, animButton.y - buttonGap - buttonHeight, header.w, buttonHeight);
        saveButton = new UiRect(header.x, resetButton.y - buttonGap - buttonHeight, header.w, buttonHeight);
        int contentTop = header.bottom() + 2;
        viewport = new UiRect(header.x, contentTop, header.w, Math.max(1, saveButton.y - 4 - contentTop));
        maxScroll = Math.max(0, CONTENT_HEIGHT - viewport.h);
        scrollOffset = clamp(requestedOffset, maxScroll);

        int cardWidth = Math.max(1, viewport.w - (maxScroll > 0 ? 8 : 0));
        int contentY = viewport.y - (int) Math.round(scrollOffset);
        eyeCard = new UiRect(viewport.x, contentY, cardWidth, EYE_HEIGHT);
        eyeToggle = new UiRect(eyeCard.right() - 34, eyeCard.y + 14, 26, 9);
        eyeSlider = new UiRect(eyeCard.x + 4, eyeCard.y + 36, eyeCard.w - 8, 8);
        idleStyleCard = new UiRect(viewport.x, eyeCard.bottom() + SECTION_GAP, cardWidth, IDLE_STYLE_HEIGHT);
        idleMappingButton = new UiRect(idleStyleCard.x + 4, idleStyleCard.y + 15, cardWidth - 8, 16);
        idleStyleButtons = new UiRect[ModelConfigData.IDLE_POSE_STYLES.size()];
        for (int i = 0; i < idleStyleButtons.length; i++) {
            int x = idleMappingButton.x + (idleMappingButton.w + 2) * i / idleStyleButtons.length;
            int end = idleMappingButton.x + (idleMappingButton.w + 2) * (i + 1) / idleStyleButtons.length;
            idleStyleButtons[i] = new UiRect(x, idleMappingButton.y, end - x - 2, idleMappingButton.h);
        }
        scaleCard = new UiRect(viewport.x, idleStyleCard.bottom() + SECTION_GAP, cardWidth, CARD_HEIGHT);
        scaleSlider = new UiRect(scaleCard.x + 4, scaleCard.y + 23, scaleCard.w - 8, 8);
        heldBlockCard = new UiRect(viewport.x, scaleCard.bottom() + SECTION_GAP, cardWidth, CARD_HEIGHT);
        heldBlockSlider = new UiRect(heldBlockCard.x + 4, heldBlockCard.y + 23, heldBlockCard.w - 8, 8);
        mainPmxCard = new UiRect(viewport.x, heldBlockCard.bottom() + SECTION_GAP, cardWidth, PMX_HEIGHT);
        mainPmxPrev = new UiRect(mainPmxCard.x + 4, mainPmxCard.y + 18, 15, 16);
        mainPmxNext = new UiRect(mainPmxCard.right() - 19, mainPmxCard.y + 18, 15, 16);
        mainPmxValue = new UiRect(mainPmxPrev.right() + 2, mainPmxPrev.y,
                Math.max(1, mainPmxNext.x - mainPmxPrev.right() - 4), 16);

        heldPmxCard = new UiRect(viewport.x, mainPmxCard.bottom() + SECTION_GAP, cardWidth, PMX_HEIGHT);
        heldPmxPrev = new UiRect(heldPmxCard.x + 4, heldPmxCard.y + 18, 15, 16);
        heldPmxNext = new UiRect(heldPmxCard.right() - 19, heldPmxCard.y + 18, 15, 16);
        heldPmxValue = new UiRect(heldPmxPrev.right() + 2, heldPmxPrev.y,
                Math.max(1, heldPmxNext.x - heldPmxPrev.right() - 4), 16);

        heldPmxTransformCard = new UiRect(viewport.x, heldPmxCard.bottom() + SECTION_GAP, cardWidth, TRANSFORM_HEIGHT);
        int transformCount = HeldPmxTransformControl.values().length;
        heldPmxTransformSliders = new UiRect[transformCount];
        heldPmxTransformMinus = new UiRect[transformCount];
        heldPmxTransformPlus = new UiRect[transformCount];
        for (int i = 0; i < transformCount; i++) {
            int y = heldPmxTransformCard.y + 23 + i * TRANSFORM_ROW_HEIGHT;
            heldPmxTransformMinus[i] = new UiRect(viewport.x + 4, y - 2, 14, 12);
            heldPmxTransformPlus[i] = new UiRect(heldPmxTransformCard.right() - 18, y - 2, 14, 12);
            heldPmxTransformSliders[i] = new UiRect(viewport.x + 22, y, cardWidth - 44, 8);
        }
        heldPmxTransformReset = new UiRect(viewport.x + 4, heldPmxTransformCard.bottom() - 20, cardWidth - 8, 16);

        heldPmxOptionsCard = new UiRect(viewport.x, heldPmxTransformCard.bottom() + SECTION_GAP, cardWidth, PROP_OPTIONS_HEIGHT);
        heldPmxPhysicsToggle = new UiRect(heldPmxOptionsCard.right() - 34, heldPmxOptionsCard.y + 19, 26, 9);
        heldPmxBoneButton = new UiRect(viewport.x+4,heldPmxOptionsCard.y+36,cardWidth-8,16);
        heldPmxMotionButton = new UiRect(viewport.x+4,heldPmxOptionsCard.y+58,cardWidth-8,16);
        heldPmxTimelineButton = new UiRect(viewport.x+4,heldPmxOptionsCard.y+80,cardWidth-8,16);
        tailCard = new UiRect(viewport.x, heldPmxOptionsCard.bottom() + SECTION_GAP, cardWidth, TAIL_HEIGHT);
        tailIdleToggle = new UiRect(tailCard.right() - 34, tailCard.y + 16, 26, 9);
        tailMovementToggle = new UiRect(tailCard.right() - 34, tailCard.y + 30, 26, 9);
        styleCard = new UiRect(viewport.x, tailCard.bottom() + SECTION_GAP, cardWidth, STYLE_HEIGHT);
        styleStockingBtn = new UiRect(styleCard.x + 4, styleCard.y + 15, cardWidth - 8, 16);
        styleHairOutlineBtn = new UiRect(styleCard.x + 4, styleStockingBtn.bottom() + 3, cardWidth - 8, 16);
        styleBangsBtn = new UiRect(styleCard.x + 4, styleHairOutlineBtn.bottom() + 3, cardWidth - 8, 16);
        styleThroughHairBtn = new UiRect(styleCard.x + 4, styleBangsBtn.bottom() + 3, cardWidth - 8, 16);
        styleFaceOutlineSlider = new UiRect(styleCard.x + 4, styleThroughHairBtn.bottom() + 14, cardWidth - 8, 8);
        styleEyeLitSlider = new UiRect(styleCard.x + 4, styleFaceOutlineSlider.bottom() + 16, cardWidth - 8, 8);
        quickCard = new UiRect(viewport.x, styleCard.bottom() + SECTION_GAP, cardWidth, QUICK_HEIGHT);
        int quickWidth = (quickCard.w - 4) / 2;
        quickSlotButtons = new UiRect[4];
        for (int i = 0; i < quickSlotButtons.length; i++) {
            quickSlotButtons[i] = new UiRect(quickCard.x + 4 + (i % 2) * quickWidth,
                    quickCard.y + 12 + (i / 2) * 18, quickWidth - 4, 16);
        }
        vfxCard = new UiRect(viewport.x, quickCard.bottom() + SECTION_GAP, cardWidth, VFX_CARD_HEIGHT);
        vfxOverrideButton = new UiRect(vfxCard.x + 4, vfxCard.y + 14, cardWidth - 8, 16);
        vfxSettingsButton = new UiRect(vfxCard.x + 4, vfxOverrideButton.bottom() + 3, cardWidth - 8, 16);
        vfxPreviewButton = new UiRect(vfxCard.x + 4, vfxSettingsButton.bottom() + 3, cardWidth - 8, 16);

        if (maxScroll > 0) {
            scrollTrack = new UiRect(viewport.right() - 4, viewport.y, 4, viewport.h);
            int thumbHeight = Math.min(viewport.h, Math.max(12, viewport.h * viewport.h / CONTENT_HEIGHT));
            int thumbY = viewport.y + (int) Math.round((viewport.h - thumbHeight) * scrollOffset / maxScroll);
            scrollThumb = new UiRect(scrollTrack.x, thumbY, scrollTrack.w, thumbHeight);
        } else {
            scrollTrack = scrollThumb = UiRect.empty();
        }
    }

    static ModelSettingsLayout create(int width, int height, double scrollOffset) {
        return new ModelSettingsLayout(width, height, scrollOffset);
    }

    double scrollBy(double wheelAmount) {
        return clamp(scrollOffset - wheelAmount * 20, maxScroll);
    }

    double scrollToThumb(double thumbTop) {
        int travel = scrollTrack.h - scrollThumb.h;
        return travel <= 0 ? scrollOffset : clamp((thumbTop - scrollTrack.y) * maxScroll / travel, maxScroll);
    }

    boolean contentHit(UiRect rect, double x, double y) {
        return viewport.contains(x, y) && rect.contains(x, y);
    }

    private static double clamp(double value, int max) {
        return Double.isFinite(value) ? Math.max(0, Math.min(max, value)) : 0;
    }

    static final class UiRect {
        final int x, y, w, h;

        UiRect(int x, int y, int w, int h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }

        static UiRect empty() { return new UiRect(0, 0, 0, 0); }
        int right() { return x + w; }
        int bottom() { return y + h; }
        int centerX() { return x + w / 2; }
        int centerY() { return y + h / 2; }

        boolean contains(double px, double py) {
            return w > 0 && h > 0 && px >= x && py >= y && px < right() && py < bottom();
        }
    }
}
