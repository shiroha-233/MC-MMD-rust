package com.shiroha.mmdskin.render.scene;

/** 文件职责：描述一次模型渲染发生的场景上下文。 */
public final class RenderScene {

    public enum SceneType {
        WORLD,
        INVENTORY,
        ITEM,
        GUI,
        OTHER
    }

    public static final RenderScene WORLD = new Builder().sceneType(SceneType.WORLD).build();
    public static final RenderScene PLACED_SCENE = new Builder().sceneType(SceneType.WORLD).build();
    public static final RenderScene PLACED_SCENE_NO_OUTLINE = new Builder().sceneType(SceneType.WORLD).outline(false).build();
    public static final RenderScene INVENTORY = new Builder().sceneType(SceneType.INVENTORY).mirror(true).build();
    public static final RenderScene FIRST_PERSON = new Builder().sceneType(SceneType.WORLD).firstPerson(true).build();
    public static final RenderScene ITEM = new Builder().sceneType(SceneType.ITEM).build();
    public static final RenderScene HELD_ITEM = new Builder().sceneType(SceneType.WORLD).heldItem(true).build();
    public static final RenderScene HELD_ITEM_NO_PHYSICS = new Builder().sceneType(SceneType.WORLD).heldItem(true).physics(false).build();
    public static final RenderScene HELD_ITEM_HIDDEN = new Builder().sceneType(SceneType.WORLD).heldItem(true).draw(false).build();
    public static final RenderScene HELD_ITEM_HIDDEN_NO_PHYSICS = new Builder().sceneType(SceneType.WORLD).heldItem(true).physics(false).draw(false).build();
    public static final RenderScene HELD_ITEM_INVENTORY = new Builder().sceneType(SceneType.INVENTORY).heldItem(true).build();
    public static final RenderScene HELD_ITEM_INVENTORY_NO_PHYSICS = new Builder().sceneType(SceneType.INVENTORY).heldItem(true).physics(false).build();
    public static final RenderScene HELD_ITEM_PAPERDOLL = new Builder().sceneType(SceneType.GUI).heldItem(true).paperDoll(true).build();
    public static final RenderScene HELD_ITEM_PAPERDOLL_NO_PHYSICS = new Builder().sceneType(SceneType.GUI).heldItem(true).paperDoll(true).physics(false).build();
    public static final RenderScene PAPERDOLL = new Builder().sceneType(SceneType.GUI).mirror(false).firstPerson(false).paperDoll(true).build();
    public static final RenderScene VFX_PREVIEW = new Builder().sceneType(SceneType.GUI).physics(false).build();
    public static final RenderScene VFX_PREVIEW_PROP = new Builder().sceneType(SceneType.GUI)
            .vfxProp(true).physics(false).appliesModelRootTransform(false).build();
    public static final RenderScene VFX_PREVIEW_ADDITIVE = new Builder().sceneType(SceneType.GUI)
            .vfxProp(true).physics(false).appliesModelRootTransform(false).outline(false).build();
    public static final RenderScene VFX_PROP = new Builder()
            .sceneType(SceneType.WORLD)
            .vfxProp(true)
            .physics(false)
            .appliesModelRootTransform(false)
            .outline(true)
            .build();
    public static final RenderScene VFX_PROP_NO_OUTLINE = new Builder()
            .sceneType(SceneType.WORLD)
            .vfxProp(true)
            .physics(false)
            .appliesModelRootTransform(false)
            .outline(false)
            .build();

    private final SceneType sceneType;
    private final boolean firstPerson;
    private final boolean mirror;
    private final boolean paperDoll;
    private final boolean heldItem;
    private final boolean vfxProp;
    private final boolean appliesModelRootTransform;
    private final boolean physics;
    private final boolean outline;
    private final boolean draw;

    private RenderScene(Builder builder) {
        this.sceneType = builder.sceneType;
        this.firstPerson = builder.firstPerson;
        this.mirror = builder.mirror;
        this.paperDoll = builder.paperDoll;
        this.heldItem = builder.heldItem;
        this.vfxProp = builder.vfxProp;
        this.appliesModelRootTransform = builder.appliesModelRootTransform;
        this.physics = builder.physics;
        this.outline = builder.outline;
        this.draw = builder.draw;
    }

    public SceneType sceneType() {
        return sceneType;
    }

    public boolean isFirstPerson() {
        return firstPerson;
    }

    public boolean isMirror() {
        return mirror;
    }

    public boolean isWorldScene() {
        return sceneType == SceneType.WORLD;
    }

    public boolean isInventoryScene() {
        return sceneType == SceneType.INVENTORY || sceneType == SceneType.GUI;
    }

    public boolean isPaperDoll() {
        return paperDoll;
    }

    public boolean isPlacedScene() {
        return this == PLACED_SCENE || this == PLACED_SCENE_NO_OUTLINE;
    }

    public boolean isHeldItem() { return heldItem; }
    public boolean isVfxProp() { return vfxProp; }
    public boolean appliesModelRootTransform() { return appliesModelRootTransform; }
    public boolean allowsPhysics() { return physics; }
    public boolean allowsOutline() { return outline; }
    public boolean allowsDraw() { return draw; }

    public static final class Builder {
        private boolean heldItem;
        private boolean vfxProp;
        private boolean appliesModelRootTransform = true;
        private boolean physics = true;
        private boolean outline = true;
        private boolean draw = true;

        public Builder heldItem(boolean value) { heldItem=value; return this; }
        public Builder vfxProp(boolean value) { vfxProp=value; return this; }
        public Builder appliesModelRootTransform(boolean value) { appliesModelRootTransform=value; return this; }
        public Builder physics(boolean value) { physics=value; return this; }
        public Builder outline(boolean value) { outline=value; return this; }
        public Builder draw(boolean value) { draw=value; return this; }
        private SceneType sceneType = SceneType.WORLD;
        private boolean firstPerson;
        private boolean mirror;
        private boolean paperDoll;

        public Builder sceneType(SceneType sceneType) {
            this.sceneType = sceneType;
            return this;
        }

        public Builder firstPerson(boolean firstPerson) {
            this.firstPerson = firstPerson;
            return this;
        }

        public Builder mirror(boolean mirror) {
            this.mirror = mirror;
            return this;
        }

        public Builder paperDoll(boolean value) {
            this.paperDoll = value;
            return this;
        }

        public RenderScene build() {
            return new RenderScene(this);
        }
    }
}
