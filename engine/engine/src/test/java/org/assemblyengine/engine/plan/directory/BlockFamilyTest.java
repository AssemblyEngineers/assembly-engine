package org.assemblyengine.engine.plan.directory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.assemblyengine.engine.core.EngineFault;
import org.junit.jupiter.api.Test;

/// Pins the invariant reported when a registry dump lacks its block families.
class BlockFamilyTest {
  @Test
  void missingBlocksMemberIsAnEngineFault() {
    byte[] dump = "{}".getBytes(StandardCharsets.UTF_8);

    EngineFault fault =
        assertThrows(EngineFault.class, () -> BlockFamily.of(dump, Set.of("minecraft:stone")));

    assertEquals("registry-dump-schema", fault.invariant());
  }
}
