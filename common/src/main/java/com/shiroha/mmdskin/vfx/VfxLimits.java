package com.shiroha.mmdskin.vfx;

/** Centralized VFX v1 budget and validation limits from {@code manifest-v1.md}. */
public final class VfxLimits {
    public static final int SCHEMA_VERSION = 1;

    public static final int MAX_MANIFEST_BYTES = 256 * 1024;
    public static final int MAX_PARTICLE_FILE_BYTES = 256 * 1024;
    public static final int MAX_JSON_DEPTH = 24;
    public static final int MAX_EXTERNAL_PARTICLE_FILES = 16;

    public static final int MAX_SOCKETS = 32;
    public static final int MIN_EFFECTS = 1;
    public static final int MAX_EFFECTS = 64;
    public static final int MAX_MORPH_SUBSCRIPTIONS = 64;

    public static final int MAX_PROPS_PER_OWNER = 4;
    public static final int MAX_PROPS_GLOBAL = 32;
    public static final long MAX_PMX_BYTES = 64L * 1024L * 1024L;
    public static final long MAX_VMD_BYTES = 16L * 1024L * 1024L;

    public static final int MAX_TEXTURE_DIM = 4096;
    public static final long MAX_PACKAGE_TEXTURE_PIXELS = 32_000_000L;
    public static final long MAX_GLOBAL_TEXTURE_BYTES = 256L * 1024L * 1024L;

    public static final int MAX_EMITTERS_PER_OWNER = 8;
    public static final int MAX_EMITTERS_GLOBAL = 128;
    public static final int MAX_PARTICLES_PER_OWNER = 256;
    public static final int MAX_PARTICLES_GLOBAL = 4096;
    public static final int MAX_TRAILS_PER_OWNER = 4;
    public static final int MAX_TRAILS_GLOBAL = 64;

    public static final int MAX_MATERIAL_OVERRIDES_PER_MATERIAL = 4;
    public static final int MAX_DISTINCT_EMISSION_MASKS_PER_MATERIAL = 2;

    public static final int MAX_ID_LENGTH = 48;
    public static final int MAX_NAME_LENGTH = 128;
    public static final int MAX_PATH_LENGTH = 240;

    public static final double MIN_VEC3 = -1024.0;
    public static final double MAX_VEC3 = 1024.0;
    public static final double MIN_ROT_DEG = -3600.0;
    public static final double MAX_ROT_DEG = 3600.0;
    public static final double MIN_SCALE = 0.01;
    public static final double MAX_SCALE = 20.0;
    public static final int MAX_MATERIAL_INDEX = 65535;
    public static final double MAX_EMISSION_INTENSITY = 8.0;
    public static final double MAX_UV_SCROLL = 32.0;
    public static final double MAX_EDGE_WIDTH = 0.25;
    public static final int MAX_BURST = 256;
    public static final double MIN_RATE = 0.1;
    public static final double MAX_RATE = 512.0;
    public static final double MIN_PARTICLE_LIFETIME_SEC = 0.01;
    public static final double MAX_PARTICLE_LIFETIME_SEC = 10.0;
    public static final double MAX_SPEED = 64.0;
    public static final double MAX_ACCELERATION = 128.0;
    public static final double MAX_PARTICLE_SIZE = 8.0;
    public static final double MIN_TRAIL_LIFETIME_SEC = 0.02;
    public static final double MAX_TRAIL_LIFETIME_SEC = 2.0;
    public static final int MIN_TRAIL_SEGMENTS = 2;
    public static final int MAX_TRAIL_SEGMENTS = 128;
    public static final double MIN_EVENT_DURATION_SEC = 0.01;
    public static final double MAX_EVENT_DURATION_SEC = 30.0;
    public static final double MAX_FADE_SEC = 5.0;

    public static final double DEFAULT_MORPH_ON = 0.05;
    public static final double DEFAULT_MORPH_OFF = 0.03;

    public static final double TICKS_PER_SECOND = 20.0;
    public static final double VMD_FPS = 30.0;

    public static final String OWNER_MODEL_ID = "owner";

    private VfxLimits() { }
}
