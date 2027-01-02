package com.shiroha.mmdskin.model.runtime;

import com.shiroha.mmdskin.bridge.runtime.NativeAnimationPort;
import com.shiroha.mmdskin.config.ModelAnimConfig;
import com.shiroha.mmdskin.player.runtime.EntityAnimState.State;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MotionStyleTest {
    @Test
    void walkStyleRespectsModelFilesAndIndependentMappings(@TempDir Path root) throws Exception {
        Path stock = Files.createDirectories(root.resolve("DefaultAnim"));
        Path custom = Files.createDirectories(root.resolve("CustomAnim"));
        Path model = Files.createDirectories(root.resolve("actor"));
        Path anims = Files.createDirectories(model.resolve("anims"));
        Files.createFile(stock.resolve("walk_cute.vmd"));
        Files.createFile(stock.resolve("idle_mature.vmd"));
        Field defaultDir = field(AnimationLibrary.class, "defaultAnimDir");
        Field customDir = field(AnimationLibrary.class, "customAnimDir");
        Field port = field(ManagedModel.class, "animationPort");
        Object previousDefault = defaultDir.get(null);
        Object previousCustom = customDir.get(null);
        Object previousPort = port.get(null);
        try {
            defaultDir.set(null, stock.toString());
            customDir.set(null, custom.toString());
            port.set(null, Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{NativeAnimationPort.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "loadAnimation" -> {
                            String path = (String) args[1];
                            if (path.contains("#")) yield 0L;
                            yield Path.of(path).startsWith(model) ? 2L : 1L;
                        }
                        case "deleteAnimation" -> null;
                        default -> throw new AssertionError(method);
                    }));
            var actor = actor(model, ModelSubjectKind.PLAYER);
            assertEquals("walk_cute", actor.motionAnimationKey(State.Walk, "walk_cute"));
            assertEquals("walk", actor.motionAnimationKey(State.Walk, "walk_mature"));
            assertEquals("sprint", actor.motionAnimationKey(State.Sprint, "walk_cute"));
            assertEquals("walk", actor(model, ModelSubjectKind.MAID).motionAnimationKey(State.Walk, "walk_cute"));

            Files.createFile(custom.resolve("walk.fbx"));
            actor.animationLibrary().invalidate();
            assertEquals("walk", actor.motionAnimationKey(State.Walk, "walk_cute"));
            Files.createFile(anims.resolve("walk.vmd"));
            Files.createFile(custom.resolve("walk_cute.vmd"));
            actor.animationLibrary().invalidate();
            assertEquals("walk", actor.motionAnimationKey(State.Walk, "walk_cute"));
            assertEquals(2L, actor.animationLibrary().animation("walk"));

            Files.createFile(anims.resolve("walk_cute.vmd"));
            actor.animationLibrary().invalidate();
            ModelAnimConfig.saveMapping(model.toString(), Map.of("idle", "pose.vmd"));
            assertEquals("idle", actor.idleAnimationKey("idle_mature"));
            assertEquals("walk_cute", actor.motionAnimationKey(State.Walk, "walk_cute"));
            assertEquals(2L, actor.animationLibrary().animation("walk_cute"));
            ModelAnimConfig.saveMapping(model.toString(), Map.of("walk", "stride.vmd"));
            assertEquals("walk", actor.motionAnimationKey(State.Walk, "walk_cute"));
            assertEquals("idle_mature", actor.idleAnimationKey("idle_mature"));
            ModelAnimConfig.saveMapping(model.toString(), Map.of());
            checkSprintAndCrouch(actor, model, anims, stock, custom);
        } finally {
            ModelAnimConfig.invalidate(model.toString());
            port.set(null, previousPort);
            defaultDir.set(null, previousDefault);
            customDir.set(null, previousCustom);
        }
    }

    private static void checkSprintAndCrouch(ManagedModel actor, Path model, Path anims, Path stock, Path custom)
            throws Exception {
        for (String name : new String[]{"sprint_cute", "sprintStop_cute", "crouch_cute", "crouch_walk_mature"}) {
            Files.createFile(stock.resolve(name + ".vmd"));
        }
        for (String name : new String[]{"sneak.vmd", "crouch.vmd"}) {
            try (var in = MotionStyleTest.class.getResourceAsStream("/assets/mmdskin/default_anim/" + name)) {
                Files.copy(in, stock.resolve(name));
            }
        }
        actor.animationLibrary().invalidate();
        assertEquals("sprint_cute", actor.motionAnimationKey(State.Sprint, "sprint_cute"));
        assertEquals("sprintStop_cute", actor.motionAnimationKey(State.SprintStop, "sprintStop_cute"));
        assertEquals("crouch_cute", actor.crouchAnimationKey(State.Idle, "crouch_cute"));
        assertEquals("crouch", actor.crouchAnimationKey(State.Idle, "crouch_walk_mature"));
        assertEquals("crouch", actor.crouchAnimationKey(State.Idle, "crouch_mature"));
        assertEquals("crouch_walk_mature", actor.crouchAnimationKey(State.Walk, "crouch_walk_mature"));
        assertNull(actor.crouchAnimationKey(State.Swim, "crouch"));
        assertNull(actor.crouchAnimationKey(State.Walk, "crouch_walk"));
        assertNull(actor(model, ModelSubjectKind.MAID).crouchAnimationKey(State.Idle, "crouch"));
        ModelAnimConfig.saveMapping(model.toString(), Map.of("sprint", "run.vmd", "sneak", "squat.vmd"));
        assertEquals("sprint", actor.motionAnimationKey(State.Sprint, "sprint_cute"));
        assertEquals("sprintStop_cute", actor.motionAnimationKey(State.SprintStop, "sprintStop_cute"));
        assertNull(actor.crouchAnimationKey(State.Idle, "crouch_cute"));
        ModelAnimConfig.saveMapping(model.toString(), Map.of());
        Files.createFile(anims.resolve("sprint.fbx"));
        Files.createFile(anims.resolve("sneak.vmd"));
        actor.animationLibrary().invalidate();
        assertEquals("sprint", actor.motionAnimationKey(State.Sprint, "sprint_cute"));
        assertNull(actor.crouchAnimationKey(State.Walk, "crouch_walk_mature"));
        Files.move(anims.resolve("sneak.vmd"), custom.resolve("sneak.vmd"));
        actor.animationLibrary().invalidate();
        assertNull(actor.crouchAnimationKey(State.Idle, "crouch_cute"));
        Files.delete(custom.resolve("sneak.vmd"));
        Files.writeString(stock.resolve("sneak.vmd"), "edited");
        Files.writeString(stock.resolve("sprintStop.vmd"), "edited");
        actor.animationLibrary().invalidate();
        assertNull(actor.crouchAnimationKey(State.Idle, "crouch_cute"));
        assertEquals("sprintStop", actor.motionAnimationKey(State.SprintStop, "sprintStop_cute"));
    }

    private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static ManagedModel actor(Path model, ModelSubjectKind subject) {
        ModelInstance instance = (ModelInstance) Proxy.newProxyInstance(ModelInstance.class.getClassLoader(),
                new Class<?>[]{ModelInstance.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getModelDir", "modelDir" -> model.toString();
                    case "getModelHandle", "modelHandle" -> 42L;
                    default -> throw new AssertionError(method);
                });
        return new ManagedModel(new ModelRequestKey(subject, "test", "actor"), "actor", instance,
                null, ModelRenderProperties.DEFAULT);
    }
}
