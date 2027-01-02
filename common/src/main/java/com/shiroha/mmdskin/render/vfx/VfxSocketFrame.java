package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.player.vfx.PlayerVfxBinding;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.vfx.VfxLimits;
import com.shiroha.mmdskin.vfx.VfxPlanBinder;
import org.joml.Matrix4d;
import org.joml.Matrix4f;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Frame-local poses in block units. Add the camera translation in double precision only once. */
final class VfxSocketFrame {
    private record Source(ManagedModel model, Matrix4f root, long generation) { }
    private final Map<String, Source> sources = new HashMap<>();
    private final Map<String, Map<String, Matrix4f>> poses = new HashMap<>();
    private final VfxPlanBinder.BoundPlan plan;
    private final VfxPoseReader reader;
    private final Matrix4f local = new Matrix4f();

    VfxSocketFrame(PlayerVfxBinding binding, VfxPoseReader reader, Matrix4f root) {
        plan = binding.plan();
        this.reader = reader;
        sources.put(VfxLimits.OWNER_MODEL_ID, new Source(binding.managedModel(), root, binding.modelHandle()));
    }

    void addProp(String id, ManagedModel model, Matrix4f root, long generation) {
        sources.put(id, new Source(model, new Matrix4f(root), generation));
    }

    long generation(String socket) {
        var source = sources.get(plan.socket(socket).def().model());
        return source == null ? -1 : source.generation();
    }

    Matrix4d resolve(String id, double x, double y, double z) {
        var socket = plan.socket(id);
        if (socket == null || socket.status() != VfxPlanBinder.BindingStatus.BOUND) return null;
        var def = socket.def();
        Source source = sources.get(def.model());
        if (source == null || source.model() == null) return null;
        Map<String, Matrix4f> bones = poses.computeIfAbsent(def.model(), key -> {
            var instance = source.model().modelInstance();
            if (!(instance instanceof BaseModelInstance base)) return Map.of();
            var batch = reader.readBatchPose(instance.getModelHandle(), source.model(),
                    base.completedEvaluationRevision(), plan.manifest().modelFile(),
                    plan.socketBones(key), List.of(), List.of());
            return batch.valid() ? batch.bones() : Map.of();
        });
        Matrix4f bone = bones.get(def.bone());
        if (bone == null) return null;
        VfxPropMath.computeLocalOffset(def.offset(), def.rotationDeg(), local);
        Matrix4d pose = new Matrix4d().translation(x, y, z).mul(source.root()).mul(bone).mul(local);
        return pose.isFinite() ? pose : null;
    }
}
