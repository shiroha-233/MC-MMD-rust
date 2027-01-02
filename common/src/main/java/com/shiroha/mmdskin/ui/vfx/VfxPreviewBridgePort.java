package com.shiroha.mmdskin.ui.vfx;

import net.minecraft.client.gui.GuiGraphics;

import java.util.List;

/** View-facing port for {@code com.shiroha.mmdskin.render.vfx.VfxPreviewBridge}. */
public interface VfxPreviewBridgePort extends AutoCloseable {
    String status();
    List<String> diagnostics();
    List<String> morphNames();
    void render(GuiGraphics graphics, int x, int y, int width, int height, float yaw, float pitch, float zoom);
    void cast();
    void bite();
    void reel();
    void attack();
    void setSprint(boolean enabled);
    void setMorph(String name, float weight);
    void setPaused(boolean paused);
    void reset();
    void reload();

    @Override
    void close();
}
