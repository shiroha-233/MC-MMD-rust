package com.shiroha.mmdskin.ui.vfx;

import java.util.List;

/** Pure layout for the VFX preview viewport and right-hand control panel. */
public final class VfxPreviewLayout {
    public final VfxModelSettingsLayout.UiRect previewBox;
    public final VfxModelSettingsLayout.UiRect panel, controlsViewport;
    public final VfxModelSettingsLayout.UiRect castButton, biteButton, reelButton, attackButton;
    public final VfxModelSettingsLayout.UiRect pauseButton, resetButton, reloadButton;
    public final VfxModelSettingsLayout.UiRect sprintButton;
    public final VfxModelSettingsLayout.UiRect controlsTab, indexTab;
    public final VfxModelSettingsLayout.UiRect[] morphSliders;
    public final VfxModelSettingsLayout.UiRect closeButton;
    public final double scrollOffset;
    public final int maxScroll;

    private VfxPreviewLayout(int width, int height, double requestedOffset, int morphCount, boolean indexMode) {
        int margin = 8;
        int footerH = 20;
        int panelW = Math.max(150, Math.min(270, Math.round(width * 0.36f)));
        panel = new VfxModelSettingsLayout.UiRect(
                Math.max(margin, width - panelW - margin), margin, panelW, Math.max(1, height - margin * 2));
        previewBox = new VfxModelSettingsLayout.UiRect(
                margin, margin + 18, Math.max(1, panel.x - margin * 2), Math.max(1, height - margin * 2 - footerH - 22));
        closeButton = new VfxModelSettingsLayout.UiRect(
                margin, Math.max(margin, height - margin - footerH), Math.min(140, Math.max(1, panel.x - margin * 2)), footerH - 4);
        controlsViewport = new VfxModelSettingsLayout.UiRect(
                panel.x + 4, panel.y + 22, Math.max(1, panel.w - 8), Math.max(1, panel.h - 26));
        int halfPanel = Math.max(1, (panel.w - 12) / 2);
        controlsTab = new VfxModelSettingsLayout.UiRect(panel.x + 4, panel.y + 3, halfPanel, 17);
        indexTab = new VfxModelSettingsLayout.UiRect(controlsTab.right() + 4, panel.y + 3,
                Math.max(1, panel.w - 8 - halfPanel - 4), 17);
        int contentH = indexMode ? Math.max(1, morphCount) * 11 + 4 : 118 + morphCount * 22 + 8;
        maxScroll = Math.max(0, contentH - controlsViewport.h);
        scrollOffset = Double.isFinite(requestedOffset)
                ? Math.max(0, Math.min(maxScroll, requestedOffset)) : 0;
        int y = controlsViewport.y - (int) Math.round(scrollOffset);
        int half = Math.max(1, (controlsViewport.w - 4) / 2);
        castButton = new VfxModelSettingsLayout.UiRect(controlsViewport.x, y, half, 18);
        biteButton = new VfxModelSettingsLayout.UiRect(castButton.right() + 4, y, half, 18);
        reelButton = new VfxModelSettingsLayout.UiRect(controlsViewport.x, y + 22, half, 18);
        attackButton = new VfxModelSettingsLayout.UiRect(castButton.right() + 4, y + 22, half, 18);
        pauseButton = new VfxModelSettingsLayout.UiRect(controlsViewport.x, y + 46, half, 18);
        resetButton = new VfxModelSettingsLayout.UiRect(castButton.right() + 4, y + 46, half, 18);
        reloadButton = new VfxModelSettingsLayout.UiRect(controlsViewport.x, y + 70,
                half, 18);
        sprintButton = new VfxModelSettingsLayout.UiRect(castButton.right() + 4, y + 70, half, 18);
        morphSliders = new VfxModelSettingsLayout.UiRect[indexMode ? 0 : morphCount];
        for (int i = 0; i < morphCount; i++) {
            if (!indexMode) {
                morphSliders[i] = new VfxModelSettingsLayout.UiRect(
                        controlsViewport.x + 2, y + 96 + i * 22,
                        Math.max(1, controlsViewport.w - 4), 14);
            }
        }
    }

    public static VfxPreviewLayout create(int width, int height, double offset, int morphCount, boolean indexMode) {
        return new VfxPreviewLayout(width, height, offset, morphCount, indexMode);
    }

    public double scrollBy(double wheel) {
        return Math.max(0, Math.min(maxScroll, scrollOffset - wheel * 24));
    }

    public boolean controlsHit(VfxModelSettingsLayout.UiRect rect, double x, double y) {
        return controlsViewport.contains(x, y) && rect.contains(x, y);
    }

    public List<VfxModelSettingsLayout.UiRect> buttons() {
        return List.of(castButton, biteButton, reelButton, attackButton,
                pauseButton, resetButton, reloadButton, sprintButton, closeButton);
    }
}
