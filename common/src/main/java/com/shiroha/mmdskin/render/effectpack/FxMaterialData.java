package com.shiroha.mmdskin.render.effectpack;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** 一行批量材质的效果快照；每个通道占三个 vec4。 */
public record FxMaterialData(FxEffect effect, int selection, int[] textures,
                             FxEffect.StylePackData.ResolvedMaterial resolvedStyle,
                             int styleRampTexture, int styleSdfTexture, boolean leatherHint) {
    public static final String[] CHANNELS = {"ALBEDO", "NORMAL", "SMOOTHNESS", "METALNESS", "SPECULAR", "OCCLUSION", "EMISSIVE", "ALBEDO_SUB", "NORMAL_SUB", "ALPHA", "CUSTOM_A", "CUSTOM_B"};
    public static final int CHANNEL_BYTES = CHANNELS.length * 48;
    public static final FxMaterialData NONE = new FxMaterialData(null, 0, new int[CHANNELS.length]);

    public FxMaterialData(FxEffect effect, int selection, int[] textures) {
        this(effect, selection, textures, null, 0, 0, false);
    }

    public FxMaterialData(FxEffect effect, int selection, int[] textures,
                          FxEffect.StylePackData.ResolvedMaterial resolvedStyle,
                          int styleRampTexture, int styleSdfTexture) {
        this(effect, selection, textures, resolvedStyle, styleRampTexture, styleSdfTexture, false);
    }

    public static FxMaterialData capture(int index, String name) {
        EffectPackRuntime runtime = EffectPackRuntime.active();
        if (runtime == null || !runtime.enabled()) return NONE;
        return runtime.captureMaterial(index, name);
    }

    static FxMaterialData resolve(EffectPackRuntime runtime, FxEffect effect, int selection, int index, String name) {
        return resolve(runtime, effect, selection, index, name, null);
    }

    static FxMaterialData resolve(EffectPackRuntime runtime, FxEffect effect, int selection, int index, String name,
                                  com.shiroha.mmdskin.config.ModelConfigData modelConfig) {
        int[] textures = new int[CHANNELS.length];
        if (effect.kind() == FxEffect.Kind.RAY_MATERIAL) {
            for (int i = 0; i < CHANNELS.length; i++) {
                var channel = effect.channels().get(CHANNELS[i]);
                if (channel != null && channel.source() == 1) {
                    textures[i] = runtime.texture(effect, channel);
                    if (textures[i] == 0) return NONE;
                }
            }
        }
        FxEffect.StylePackData.ResolvedMaterial resolved = null;
        int rampTex = 0;
        int sdfTex = 0;
        boolean leather = false;
        if (effect.kind() == FxEffect.Kind.STYLE_PACK && effect.stylePack() != null) {
            resolved = effect.stylePack().resolveMaterial(index, name, modelConfig);
            leather = FxEffect.StylePackData.hasLeatherHint(name);
            if (resolved.rampTexture() != null) rampTex = runtime.texture(effect, resolved.rampTexture());
            if (resolved.useSdf() && resolved.sdfTexture() != null) sdfTex = runtime.texture(effect, resolved.sdfTexture());
        }
        return new FxMaterialData(effect, selection, textures, resolved, rampTex, sdfTex, leather);
    }

    public int kind() {
        return effect == null ? 0 : effect.kind() == FxEffect.Kind.RAY_MATERIAL ? 1
                : effect.kind() == FxEffect.Kind.STYLE_PACK ? 3 : 2;
    }
    public boolean externalAlpha() { return effect != null && effect.channels().containsKey("ALPHA"); }
    public int[] requiredTextures() {
        var stream = Arrays.stream(textures);
        if (styleRampTexture > 0 || styleSdfTexture > 0) {
            stream = java.util.stream.IntStream.concat(stream, java.util.stream.IntStream.of(styleRampTexture, styleSdfTexture));
        }
        return stream.filter(id -> id > 0).distinct().toArray();
    }

    public void writeChannels(ByteBuffer target, int[] textureSlots) {
        writeChannels(target, textureSlots, 1.0f);
    }

    public void writeChannels(ByteBuffer target, int[] textureSlots, float fxSpecularPower) {
        writeChannels(target, textureSlots, fxSpecularPower, new float[3], new float[3]);
    }

    public void writeChannels(ByteBuffer target, int[] textureSlots, float fxSpecularPower, float[] ambient, float[] specular) {
        for (int i = 0; i < CHANNELS.length; i++) {
            var channel = effect == null ? null : effect.channels().get(CHANNELS[i]);
            float[] value = channel == null ? new float[]{0} : channel.value();
            float x = value[0];
            float extra = channel == null ? 0 : i == 6 ? (value.length > 3 ? value[3] : 1) : channel.flags();
            // Scalar-only normal/metalness channels have three spare components for evaluated PMX inputs.
            float[] pmx = i == 1 ? ambient : i == 3 ? specular : null;
            target.putFloat(x).putFloat(pmx != null ? pmx[0] : value.length > 1 ? value[1] : x)
                    .putFloat(pmx != null ? pmx[1] : value.length > 2 ? value[2] : x)
                    .putFloat(pmx != null ? pmx[2] : i == 2 ? fxSpecularPower : extra);
            target.putFloat(channel == null ? 0 : channel.uvFlip()).putFloat(channel == null ? 0 : channel.type())
                    .putFloat(channel == null ? 0 : channel.component()).putFloat(channel == null ? 0 : channel.scaleMode());
            target.putFloat(channel == null ? 1 : channel.repeat()[0]).putFloat(channel == null ? 1 : channel.repeat()[1])
                    .putFloat(channel == null ? (i == 9 ? -1 : 0) : channel.source()).putFloat(i < textureSlots.length ? textureSlots[i] : -1);
        }
    }
}
