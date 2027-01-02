package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.render.effectpack.CelLook;
import org.lwjgl.opengl.GL46C;

/** 一次模型绘制共享，切换输出变体时 uniform 位置也会变化。 */
final class CelUniforms {
    private final java.util.Map<Integer, Integer> locations = new java.util.HashMap<>();
    private final float[] data = new float[28];
    private int location = -1;
    private CelLook packed;

    void select(int program) {
        location = locations.computeIfAbsent(program, p -> p > 0 ? GL46C.glGetUniformLocation(p, "MmdCel[0]") : -1);
    }

    void forget(int program) {
        locations.remove(program);
    }

    void clear() {
        locations.clear();
        location = -1;
        packed = null;
    }

    void upload(CelLook look) {
        if (location < 0) return;
        if (look == null) {
            GL46C.glUniform4f(location, 0, 0, 0, 0);
            return;
        }
        if (look != packed) {
            color(0, look, "tint", 1, 1 + look.value("brightness"));
            color(4, look, "shadow", .74f, look.value("strength"));
            direction(8, look.value("rotation") - .55, .55, look.value("fake"));
            direction(12, look.value("spin") - .55, .93, look.value("specular") * .35f);
            color(16, look, "rim", look.value("power") * .32f, 1.35f / (.12f + look.value("width")));
            color(20, look, "fill", look.value("fillPower") * .32f, look.value("warmEdge"));
            direction(24, look.value("direction"), 0, look.value("channel"));
            data[26] = 1 + look.value("contrast");
            packed = look;
        }
        GL46C.glUniform4fv(location, data);
    }

    private void color(int i, CelLook look, String key, float scale, float w) {
        for (int c = 0; c < 3; c++) data[i + c] = look.component(key, c) * scale;
        data[i + 3] = w;
    }

    private void direction(int i, double angle, double z, float w) {
        double r = Math.sqrt(1 - z * z);
        data[i] = (float) (Math.sin(angle) * r);
        data[i + 1] = (float) (Math.cos(angle) * r);
        data[i + 2] = (float) z;
        data[i + 3] = w;
    }
}
