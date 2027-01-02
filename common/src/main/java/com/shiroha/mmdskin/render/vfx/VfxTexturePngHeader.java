package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.vfx.VfxLimits;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Reads PNG IHDR dimensions from the first 24 bytes without decoding pixels or touching GL. */
final class VfxTexturePngHeader {
    static final int HEADER_BYTES = 24;
    private static final byte[] SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

    record Dimensions(int width, int height) {
        long pixels() {
            return (long) width * (long) height;
        }

        /** TextureGpuLoader uploads unpadded 8-bit RGB/RGBA with mip level 0; RGBA covers both. */
        long estimatedVramBytes() {
            return pixels() * 4L;
        }
    }

    private VfxTexturePngHeader() { }

    static Dimensions read(Path file) {
        if (file == null) {
            return null;
        }
        try (InputStream in = Files.newInputStream(file)) {
            return parse(in.readNBytes(HEADER_BYTES));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static Dimensions parse(byte[] data) {
        if (data == null || data.length < HEADER_BYTES) {
            return null;
        }
        for (int i = 0; i < SIGNATURE.length; i++) {
            if (data[i] != SIGNATURE[i]) {
                return null;
            }
        }
        if (readInt(data, 8) != 13
                || data[12] != 'I' || data[13] != 'H' || data[14] != 'D' || data[15] != 'R') {
            return null;
        }
        long width = Integer.toUnsignedLong(readInt(data, 16));
        long height = Integer.toUnsignedLong(readInt(data, 20));
        if (width <= 0 || height <= 0
                || width > VfxLimits.MAX_TEXTURE_DIM || height > VfxLimits.MAX_TEXTURE_DIM) {
            return null;
        }
        return new Dimensions((int) width, (int) height);
    }

    private static int readInt(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24)
                | ((data[offset + 1] & 0xFF) << 16)
                | ((data[offset + 2] & 0xFF) << 8)
                | (data[offset + 3] & 0xFF);
    }
}
