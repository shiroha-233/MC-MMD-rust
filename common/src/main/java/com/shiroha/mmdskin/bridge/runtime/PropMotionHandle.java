package com.shiroha.mmdskin.bridge.runtime;

import com.shiroha.mmdskin.model.runtime.ModelInstance;
import java.nio.file.Path;
import java.util.Objects;

/** Owns one model's VMD handle and its layer-zero playback lifecycle. */
public final class PropMotionHandle implements AutoCloseable {
    private final NativeAnimationPort animations;
    private final ModelInstance model;
    private final long modelHandle;
    private final long animation;
    private final float endFrame;
    private float appliedFrame=Float.NaN;
    private boolean closed;

    private PropMotionHandle(NativeAnimationPort animations,ModelInstance model,long modelHandle,long animation,float endFrame) {
        this.animations=animations; this.model=model; this.modelHandle=modelHandle; this.animation=animation; this.endFrame=endFrame;
    }

    /** Background-prepared VMD handle ready to be attached on the render thread. */
    public static final class PreparedPropMotion implements AutoCloseable {
        private final NativeAnimationPort animations;
        private final long animation;
        private final float endFrame;
        private final Path motionPath;
        private boolean consumed;
        private boolean closed;

        private PreparedPropMotion(NativeAnimationPort animations, long animation, float endFrame, Path motionPath) {
            this.animations = animations;
            this.animation = animation;
            this.endFrame = endFrame;
            this.motionPath = motionPath;
        }

        public long animation() { return animation; }
        public float endFrame() { return endFrame; }
        public Path motionPath() { return motionPath; }
        public boolean isClosed() { return closed; }
        public boolean isConsumed() { return consumed; }

        synchronized long consumeAnimation() {
            if (closed) throw new IllegalStateException("Prepared motion has already been closed");
            if (consumed) throw new IllegalStateException("Prepared motion has already been attached");
            consumed = true;
            return animation;
        }

        @Override
        public synchronized void close() {
            if (closed || consumed) return;
            closed = true;
            if (animation != 0) {
                animations.deleteAnimation(animation);
            }
        }
    }

    /**
     * Thread-safe background preparation for VMD motion files.
     * Validates that the VMD contains bone or morph tracks and has a valid finite duration.
     * For VMD files, native {@code LoadAnimation} does not lock or inspect the model handle.
     */
    public static PreparedPropMotion prepare(NativeAnimationPort animations, Path motion) {
        Objects.requireNonNull(animations, "animations");
        if (motion == null) {
            return new PreparedPropMotion(animations, 0L, 0.0f, null);
        }
        long animation = 0L;
        try {
            animation = animations.loadAnimation(0L, motion.toString());
            if (animation == 0L || (!animations.hasBoneData(animation) && !animations.hasMorphData(animation))) {
                throw new IllegalArgumentException("No bone or morph animation in " + motion.getFileName());
            }
            float end = resolveEndFrame(animations, animation);
            return new PreparedPropMotion(animations, animation, end, motion);
        } catch (RuntimeException failure) {
            if (animation != 0L) {
                try { animations.deleteAnimation(animation); }
                catch (RuntimeException releaseFailure) { failure.addSuppressed(releaseFailure); }
            }
            throw failure;
        }
    }

    /**
     * Render-thread attachment of a background-prepared VMD handle onto {@code model}.
     * Verifies {@code model.getModelHandle() == expectedHandle} before touching layer 0.
     * Ownership of the native animation handle transfers to the returned {@link PropMotionHandle}
     * (or is deleted on failure).
     */
    public static PropMotionHandle attachPrepared(NativeAnimationPort animations,
                                                  ModelInstance model,
                                                  long expectedHandle,
                                                  PreparedPropMotion prepared) {
        Objects.requireNonNull(animations, "animations");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(prepared, "prepared");
        if (expectedHandle == 0L || model.getModelHandle() != expectedHandle) {
            prepared.close();
            throw new IllegalStateException("Motion model handle mismatch or not ready");
        }
        long animation = prepared.consumeAnimation();
        float end = prepared.endFrame();
        boolean layerZeroTouched = false;
        try {
            if (model.getModelHandle() != expectedHandle) {
                throw new IllegalStateException("Motion model was released before attach");
            }
            layerZeroTouched = true;
            model.changeAnim(animation, 0);
            model.changeAnim(0, 1);
            model.changeAnim(0, 2);
            model.setLayerLoop(0, false);
            model.setLayerSpeed(0, 0);
            model.resetPhysics();
            return new PropMotionHandle(animations, model, expectedHandle, animation, end);
        } catch (RuntimeException failure) {
            try {
                if (layerZeroTouched && model.getModelHandle() == expectedHandle) {
                    restoreAfterFailedOpen(model);
                }
            } catch (RuntimeException restoreFailure) {
                failure.addSuppressed(restoreFailure);
            }
            if (animation != 0L) {
                try { animations.deleteAnimation(animation); }
                catch (RuntimeException releaseFailure) { failure.addSuppressed(releaseFailure); }
            }
            throw failure;
        }
    }

    private static float resolveEndFrame(NativeAnimationPort animations, long animation) {
        float end = animations.getMotionEndFrame(animation);
        if (!Float.isFinite(end) || end < 0) end = animations.getAnimationMaxFrame(animation);
        if (!Float.isFinite(end) || end < 0 || end > Integer.MAX_VALUE - 1) {
            throw new IllegalArgumentException("Invalid animation duration");
        }
        return end;
    }

    public static PropMotionHandle open(NativeAnimationPort animations,ModelInstance model,Path motion) {
        Objects.requireNonNull(animations); Objects.requireNonNull(model);
        long modelHandle=model.getModelHandle();
        if(modelHandle==0) throw new IllegalArgumentException("Motion model is not ready");
        long animation=0;
        boolean layerZeroTouched=false;
        try {
            if(motion!=null) {
                animation=animations.loadAnimation(modelHandle,motion.toString());
                if(animation==0 || (!animations.hasBoneData(animation) && !animations.hasMorphData(animation)))
                    throw new IllegalArgumentException("No bone or morph animation in "+motion.getFileName());
            }
            float end=animation!=0 ? resolveEndFrame(animations,animation) : 0;
            layerZeroTouched=true;
            if(model.getModelHandle()!=modelHandle) throw new IllegalStateException("Motion model was released during load");
            model.changeAnim(animation,0);
            model.changeAnim(0,1); model.changeAnim(0,2);
            model.setLayerLoop(0,false); model.setLayerSpeed(0,0); model.resetPhysics();
            return new PropMotionHandle(animations,model,modelHandle,animation,end);
        } catch(RuntimeException failure) {
            try {
                if(layerZeroTouched && model.getModelHandle()==modelHandle) restoreAfterFailedOpen(model);
            } catch(RuntimeException restoreFailure) { failure.addSuppressed(restoreFailure); }
            if(animation!=0) {
                try { animations.deleteAnimation(animation); }
                catch(RuntimeException releaseFailure) { failure.addSuppressed(releaseFailure); }
            }
            throw failure;
        }
    }
    private static void restoreAfterFailedOpen(ModelInstance model) {
        restoreLayers(model);
        try { model.resetPhysics(); } catch(RuntimeException ignored) { }
    }
    private static void restoreLayers(ModelInstance model) {
        try { model.changeAnim(0,0); } catch(RuntimeException ignored) { }
        try { model.setLayerSpeed(0,1); } catch(RuntimeException ignored) { }
        try { model.setLayerLoop(0,true); } catch(RuntimeException ignored) { }
        try { model.changeAnim(0,1); } catch(RuntimeException ignored) { }
        try { model.changeAnim(0,2); } catch(RuntimeException ignored) { }
    }
    public long animation() { return animation; }
    public long modelHandle() { return modelHandle; }
    public float endFrame() { return endFrame; }
    public void seek(float frame) {
        if(closed || model.getModelHandle()!=modelHandle) throw new IllegalStateException("Motion model was released");
        if(animation==0) return;
        if(Float.compare(frame,appliedFrame)!=0) { animations.seekLayer(modelHandle,0,frame); appliedFrame=frame; }
    }
    @Override public void close() {
        if(closed) return; closed=true;
        try {
            if(animation!=0 && model.getModelHandle()==modelHandle) restoreLayers(model);
        } finally { if(animation!=0) animations.deleteAnimation(animation); }
    }
}
