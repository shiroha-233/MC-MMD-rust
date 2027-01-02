package com.shiroha.mmdskin.render.effectpack;

import net.minecraft.client.Minecraft;

/** 只切换卡渲参数，不换模型效果包、贴图或着色器变体。 */
final class CelDaylight {
    private CelLook day, night, blended;
    private float lastWeight;

    CelLook character(EffectPackSettings settings) {
        if (!settings.celDaylight || settings.dayCel == null || settings.nightCel == null) return settings.characterCel;
        var client = Minecraft.getInstance();
        var level = client == null ? null : client.level;
        if (level == null || !level.dimensionType().hasSkyLight() || level.dimensionType().hasFixedTime())
            return settings.characterCel;
        return at(settings.dayCel, settings.nightCel, level.getDayTime());
    }

    CelLook at(CelLook light, CelLook dark, long time) {
        int tick = Math.floorMod(time, 24000);
        if (tick <= 12000) return light;
        if (tick >= 13000 && tick <= 23000) return dark;
        float t = (tick < 13000 ? tick - 12000 : 24000 - tick) / 1000f;
        if (light != day || dark != night || lastWeight != t) {
            day = light;
            night = dark;
            lastWeight = t;
            blended = CelLook.blend(light, dark, t * t * (3 - 2 * t));
        }
        return blended;
    }
}
