package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.render.effectpack.FxPackLibrary;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EffectPackTreeTest {
    @Test void independentRootsWithNestedDiskFolders() {
        var scan = new FxPackLibrary.Scan(List.of(), List.of(
                new FxPackLibrary.Failure("内置/light/fail.fx", "invalid")));
        var closed = EffectPackTree.rows(scan, Set.of());
        assertEquals(List.of("内置", "外部渲染包"), closed.stream().map(EffectPackTree.Row::label).toList());
        assertTrue(closed.stream().allMatch(r -> r.depth() == 0 && r.directory()));
        var builtins = EffectPackTree.rows(scan, Set.of(EffectPackTree.BUILTIN));
        assertEquals(List.of("内置", "ZZZ", "HSR", "原神", "MMD", "外部渲染包"),
                builtins.stream().map(EffectPackTree.Row::label).toList());
        assertTrue(builtins.subList(1, 5).stream().allMatch(r -> r.depth() == 1
                && r.effect() != null && r.path().equals(r.effect().id())));
        var disk = EffectPackTree.rows(scan, Set.of(EffectPackTree.EXTERNAL, "内置", "内置/light"));
        assertEquals(List.of(0, 0, 1, 2, 3), disk.stream().map(EffectPackTree.Row::depth).toList());
        assertEquals("invalid", disk.get(disk.size() - 1).failure());
        assertEquals("内置/light/fail.fx", disk.get(disk.size() - 1).path());
    }
}
