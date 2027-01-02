package com.shiroha.mmdskin.render.vfx;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.vfx.VfxManifest;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;

/** One guarded OpenGL submission for packed particle quads or ribbon vertices. */
public final class VfxGeometryRenderer {
    private static final int STRIDE_PARTICLE = 14 * Float.BYTES;
    private static final int STRIDE_RIBBON = 9 * Float.BYTES;
    private static int particleProgram;
    private static int ribbonProgram;
    private static int particleVao;
    private static int particleQuad;
    private static int particleInstances;
    private static int ribbonVao;
    private static int ribbonVertices;

    private VfxGeometryRenderer() {
    }

    public static void drawParticles(Matrix4f view, Matrix4f projection, int texture,
                                     VfxManifest.BlendMode blend, float[] data, int count) {
        VfxGeometryInput.Check check = VfxGeometryInput.checkParticles(view, projection, blend, texture, data, count);
        if (!check.accepted()) return;
        int n = check.acceptedCount();
        try (VfxGlStateGuard ignored = VfxGlStateGuard.push()) {
            if (!ensureParticleResources() || !beginTarget(blend)) return;
            uploadParticleInstances(data, n);
            useMatrices(particleProgram, view, projection);
            setCommonUniforms(particleProgram, blend);
            GL46C.glActiveTexture(GL46C.GL_TEXTURE0);
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, texture);
            GL46C.glBindVertexArray(particleVao);
            GL46C.glDrawArraysInstanced(GL46C.GL_TRIANGLE_STRIP, 0, 4, n);
            GL46C.glBindVertexArray(0);
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, 0);
            GL46C.glUseProgram(0);
        } catch (RuntimeException ignored) {
            release();
        }
    }

    public static void drawRibbon(Matrix4f view, Matrix4f projection, int texture,
                                  VfxManifest.BlendMode blend, float[] data, int count) {
        VfxGeometryInput.Check check = VfxGeometryInput.checkRibbon(view, projection, blend, texture, data, count);
        if (!check.accepted()) return;
        int n = check.acceptedCount();
        try (VfxGlStateGuard ignored = VfxGlStateGuard.push()) {
            if (!ensureRibbonResources() || !beginTarget(blend)) return;
            uploadRibbonVertices(data, n);
            useMatrices(ribbonProgram, view, projection);
            setCommonUniforms(ribbonProgram, blend);
            GL46C.glActiveTexture(GL46C.GL_TEXTURE0);
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, texture);
            GL46C.glBindVertexArray(ribbonVao);
            GL46C.glDrawArrays(GL46C.GL_TRIANGLE_STRIP, 0, n);
            GL46C.glBindVertexArray(0);
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, 0);
            GL46C.glUseProgram(0);
        } catch (RuntimeException ignored) {
            release();
        }
    }

    public static void release() {
        if (particleVao != 0) GL46C.glDeleteVertexArrays(particleVao);
        if (particleQuad != 0) GL46C.glDeleteBuffers(particleQuad);
        if (particleInstances != 0) GL46C.glDeleteBuffers(particleInstances);
        if (ribbonVao != 0) GL46C.glDeleteVertexArrays(ribbonVao);
        if (ribbonVertices != 0) GL46C.glDeleteBuffers(ribbonVertices);
        if (particleProgram != 0) GL46C.glDeleteProgram(particleProgram);
        if (ribbonProgram != 0) GL46C.glDeleteProgram(ribbonProgram);
        particleVao = particleQuad = particleInstances = ribbonVao = ribbonVertices = 0;
        particleProgram = ribbonProgram = 0;
    }

    private static boolean beginTarget(VfxManifest.BlendMode blend) {
        if (RenderSystem.isOnRenderThreadOrInit()) {
            GL46C.glEnable(GL46C.GL_DEPTH_TEST);
            GL46C.glDepthMask(false);
            GL46C.glEnable(GL46C.GL_BLEND);
            if (blend == VfxManifest.BlendMode.ADDITIVE) {
                GL46C.glBlendFunc(GL46C.GL_ONE, GL46C.GL_ONE);
            } else {
                GL46C.glBlendFunc(GL46C.GL_SRC_ALPHA, GL46C.GL_ONE_MINUS_SRC_ALPHA);
            }
            return true;
        }
        return false;
    }

    private static void uploadParticleInstances(float[] data, int count) {
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, particleInstances);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer buffer = stack.mallocFloat(count * VfxGeometryInput.PARTICLE_STRIDE);
            buffer.put(data, 0, count * VfxGeometryInput.PARTICLE_STRIDE).flip();
            GL46C.glBufferData(GL46C.GL_ARRAY_BUFFER, buffer, GL46C.GL_STREAM_DRAW);
        }
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, 0);
    }

    private static void uploadRibbonVertices(float[] data, int count) {
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, ribbonVertices);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer buffer = stack.mallocFloat(count * VfxGeometryInput.RIBBON_VERTEX_STRIDE);
            buffer.put(data, 0, count * VfxGeometryInput.RIBBON_VERTEX_STRIDE).flip();
            GL46C.glBufferData(GL46C.GL_ARRAY_BUFFER, buffer, GL46C.GL_STREAM_DRAW);
        }
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, 0);
    }

    private static void useMatrices(int program, Matrix4f view, Matrix4f projection) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer matrix = stack.mallocFloat(16);
            view.get(matrix);
            matrix.flip();
            GL46C.glUniformMatrix4fv(GL46C.glGetUniformLocation(program, "ModelViewMat"), false, matrix);
            matrix.clear();
            projection.get(matrix);
            matrix.flip();
            GL46C.glUniformMatrix4fv(GL46C.glGetUniformLocation(program, "ProjMat"), false, matrix);
        }
    }

    private static void setCommonUniforms(int program, VfxManifest.BlendMode blend) {
        int sampler = GL46C.glGetUniformLocation(program, "Sampler0");
        if (sampler >= 0) GL46C.glUniform1i(sampler, 0);
        int mode = GL46C.glGetUniformLocation(program, "BlendMode");
        if (mode >= 0) GL46C.glUniform1i(mode, VfxGeometryContract.modeFor(blend));
        int threshold = GL46C.glGetUniformLocation(program, "CutoutThreshold");
        if (threshold >= 0) GL46C.glUniform1f(threshold, VfxGeometryContract.CUTOUT_THRESHOLD);
    }

    private static boolean ensureParticleResources() {
        if (particleProgram != 0) return true;
        particleProgram = createProgram(PARTICLE_VERTEX, FRAGMENT);
        particleVao = GL46C.glGenVertexArrays();
        particleQuad = GL46C.glGenBuffers();
        particleInstances = GL46C.glGenBuffers();
        GL46C.glBindVertexArray(particleVao);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, particleQuad);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer q = stack.mallocFloat(8).put(new float[]{-0.5f,-0.5f, 0.5f,-0.5f, -0.5f,0.5f, 0.5f,0.5f}).flip();
            GL46C.glBufferData(GL46C.GL_ARRAY_BUFFER, q, GL46C.GL_STATIC_DRAW);
        }
        GL46C.glEnableVertexAttribArray(0);
        GL46C.glVertexAttribPointer(0, 2, GL46C.GL_FLOAT, false, 2 * Float.BYTES, 0L);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, particleInstances);
        int s = STRIDE_PARTICLE;
        attrib(1,3,0,s,1); attrib(2,2,12,s,1); attrib(3,1,20,s,1);
        attrib(4,4,24,s,1); attrib(5,4,40,s,1);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, 0);
        GL46C.glBindVertexArray(0);
        return particleProgram != 0;
    }

    private static boolean ensureRibbonResources() {
        if (ribbonProgram != 0) return true;
        ribbonProgram = createProgram(RIBBON_VERTEX, FRAGMENT);
        ribbonVao = GL46C.glGenVertexArrays();
        ribbonVertices = GL46C.glGenBuffers();
        GL46C.glBindVertexArray(ribbonVao);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, ribbonVertices);
        attrib(0,3,0,STRIDE_RIBBON,0); attrib(1,4,12,STRIDE_RIBBON,0); attrib(2,2,28,STRIDE_RIBBON,0);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, 0);
        GL46C.glBindVertexArray(0);
        return ribbonProgram != 0;
    }

    private static void attrib(int index, int size, long offset, int stride, int divisor) {
        GL46C.glEnableVertexAttribArray(index);
        GL46C.glVertexAttribPointer(index, size, GL46C.GL_FLOAT, false, stride, offset);
        if (divisor != 0) GL46C.glVertexAttribDivisor(index, divisor);
    }

    private static int createProgram(String vertexSource, String fragmentSource) {
        int vs = compile(GL46C.GL_VERTEX_SHADER, vertexSource);
        int fs = compile(GL46C.GL_FRAGMENT_SHADER, fragmentSource);
        int p = GL46C.glCreateProgram();
        GL46C.glAttachShader(p, vs); GL46C.glAttachShader(p, fs); GL46C.glLinkProgram(p);
        GL46C.glDeleteShader(vs); GL46C.glDeleteShader(fs);
        if (GL46C.glGetProgrami(p, GL46C.GL_LINK_STATUS) == GL46C.GL_FALSE) {
            GL46C.glDeleteProgram(p); return 0;
        }
        return p;
    }

    private static int compile(int type, String source) {
        int shader = GL46C.glCreateShader(type);
        GL46C.glShaderSource(shader, source);
        GL46C.glCompileShader(shader);
        if (GL46C.glGetShaderi(shader, GL46C.GL_COMPILE_STATUS) == GL46C.GL_FALSE) {
            String log = GL46C.glGetShaderInfoLog(shader);
            GL46C.glDeleteShader(shader);
            throw new IllegalStateException(log);
        }
        return shader;
    }

    private static final String PARTICLE_VERTEX = "#version 330 core\n"
            + "layout(location=0)in vec2 QuadCorner; layout(location=1)in vec3 InstanceCenter;"
            + "layout(location=2)in vec2 InstanceSize; layout(location=3)in float InstanceRotation;"
            + "layout(location=4)in vec4 InstanceColor; layout(location=5)in vec4 InstanceUvRect;"
            + "uniform mat4 ModelViewMat; uniform mat4 ProjMat; out vec2 vUv; out vec4 vColor;"
            + "void main(){vec2 p=QuadCorner*InstanceSize;float c=cos(InstanceRotation),s=sin(InstanceRotation);"
            + "p=vec2(c*p.x-s*p.y,s*p.x+c*p.y);vec4 v=ModelViewMat*vec4(InstanceCenter,1);v.xy+=p;"
            + "vUv=mix(InstanceUvRect.xy,InstanceUvRect.zw,QuadCorner+vec2(.5));vColor=InstanceColor;gl_Position=ProjMat*v;}";
    private static final String RIBBON_VERTEX = "#version 330 core\n"
            + "layout(location=0)in vec3 Position;layout(location=1)in vec4 VertexColor;layout(location=2)in vec2 VertexUv;"
            + "uniform mat4 ModelViewMat;uniform mat4 ProjMat;out vec2 vUv;out vec4 vColor;"
            + "void main(){vec4 v=ModelViewMat*vec4(Position,1);vUv=VertexUv;vColor=VertexColor;gl_Position=ProjMat*v;}";
    private static final String FRAGMENT = "#version 330 core\n"
            + "uniform sampler2D Sampler0;uniform int BlendMode;uniform float CutoutThreshold;"
            + "in vec2 vUv;in vec4 vColor;layout(location=0)out vec4 fragColor;"
            + "void main(){vec4 b=texture(Sampler0,vUv)*vColor;float a=clamp(b.a,0,1);"
            + "if(BlendMode==0){if(a<CutoutThreshold)discard;a=1;}else if(a<.001)discard;"
            + "fragColor=vec4(pow(max(b.rgb,vec3(0)),vec3(1.0/2.2)),a);}";
}
