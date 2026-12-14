package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins the order of part offsets returned by a registration.
class RegistrationTest {
  @Test
  void partOffsetsAreOrderedByYThenZThenX() throws Exception {
    var from = new Position(2, 1, 2);
    var earlierZ = new Position(3, 1, 1);
    var earlierX = new Position(1, 1, 1);
    var earlierY = new Position(1, 0, 9);
    var lowered = new LinkedHashMap<Position, Part>();
    Part part =
        Part.of(
            new Role(new RoleName("test:body"), SpatialClass.BODY, Scope.UNSCOPED),
            "body",
            new BlockState("minecraft:stone", Map.of()));
    lowered.put(from, part);
    lowered.put(earlierZ, part);
    lowered.put(earlierY, part);
    lowered.put(earlierX, part);
    var registration =
        new Registration(
            "test",
            "test-component",
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Parts(_ -> lowered),
            new TreeMap<>());

    Map<Position, Part> parts = registration.parts(null);

    assertEquals(List.of(earlierY, earlierX, earlierZ, from), List.copyOf(parts.keySet()));
  }
}
