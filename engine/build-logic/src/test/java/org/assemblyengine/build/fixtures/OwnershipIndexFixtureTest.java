package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.build.reference.OwnershipIndex;
import org.assemblyengine.build.reference.OwnershipIndex.Cell;
import org.assemblyengine.build.reference.OwnershipIndex.CellKind;
import org.assemblyengine.build.reference.OwnershipIndex.Claim;
import org.assemblyengine.build.reference.OwnershipIndex.Index;
import org.assemblyengine.build.reference.OwnershipIndex.Owned;
import org.assemblyengine.build.reference.OwnershipIndex.Ownerless;
import org.assemblyengine.build.reference.OwnershipIndex.Record;
import org.assemblyengine.build.reference.OwnershipIndex.Role;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Checks ownership history against the cell kinds in plan directory evidence.
class OwnershipIndexFixtureTest {
  private static final String DIMENSION = "minecraft:overworld";
  private static final String NEAR = new OwnershipIndex.Chunk(DIMENSION, 0, 0).path();
  private static final String FAR = new OwnershipIndex.Chunk(DIMENSION, 1, 0).path();
  private static final String BASE = "core:base";
  private static final String GLAZE = "shapes:glaze";

  @Test
  void scopedConfirmationReplacesAllRolesWhileScopedWriteRetainsTheOtherOwnersShare()
      throws IOException {
    var roles =
        new TreeMap<>(
            Map.of(BASE, new Role("body", 0, false), GLAZE, new Role("surface", 0, true)));
    Index before = baseAndGlaze(roles);
    List<Cell> cells =
        projectCells(
            """
            [
              {"at":[0,0,0],"from":{"block":"minecraft:stone","properties":{}},"kind":"confirm",
               "owner":{"element":"stripe","role":"shapes:glaze"}},
              {"at":[1,0,0],"from":{"block":"minecraft:stone","properties":{}},"kind":"write",
               "owner":{"element":"stripe","role":"shapes:glaze"},
               "to":{"block":"minecraft:terracotta","properties":{}}},
              {"at":[1,1,0],"from":{"block":"minecraft:stone","properties":{}},"kind":"confirm",
               "owner":{"element":"stripe","role":"shapes:glaze"}}
            ]
            """);

    Index merged =
        OwnershipIndex.merge(
            before, DIMENSION, roles, cells, "r-000000000003", List.of("gate"), Set.of(NEAR, FAR));

    // Gate is a co-owner at both cells. Confirmation leaves wall no share at x 0, while the
    // scoped write at x 1 leaves wall's share without gate. Stripe replaces paint in both cases.
    // Above the scoped write, confirmation alone retires wall's share.
    assertEquals(
        List.of(
            new Record(0, 0, 0, 1, 2, 1, 3, List.of(1)),
            new Record(0, 0, 0, 2, 3, 2, 3, List.of()),
            new Record(0, 0, 0, 2, 4, 3, 0, List.of()),
            new Record(1, 0, 0, 1, 2, 1, 3, List.of(1)),
            new Record(1, 0, 0, 1, 2, 3, 0, List.of()),
            new Record(1, 0, 0, 2, 3, 2, 3, List.of()),
            new Record(1, 0, 0, 2, 4, 3, 0, List.of()),
            new Record(1, 1, 0, 1, 2, 1, 3, List.of()),
            new Record(1, 1, 0, 2, 4, 3, 0, List.of())),
        merged.chunks().get(NEAR));
    assertEquals(List.of(new Record(16, 0, 0, 1, 1, 1, 3, List.of())), merged.chunks().get(FAR));

    Index undone = OwnershipIndex.unmerge(merged, 3, "r-000000000004");

    assertEquals(before.chunks(), undone.chunks());
    assertEquals(before.manifest().files(), undone.manifest().files());
    assertEquals(
        Map.of("gate", 1, "paint", 3, "stripe", 4, "wall", 2), undone.manifest().elements());
    assertEquals(before.manifest().roles(), undone.manifest().roles());
    assertEquals(5, undone.manifest().nextElement());
    assertEquals(3, undone.manifest().nextRole());
    assertEquals("r-000000000004", undone.manifest().receipt());
  }

  private static Index baseAndGlaze(SortedMap<String, Role> roles) {
    Index empty = new Index(OwnershipIndex.Manifest.empty(), new TreeMap<>());
    Index base =
        OwnershipIndex.merge(
            empty,
            DIMENSION,
            roles,
            List.of(
                new Cell(0, 0, 0, new Owned("wall", BASE), List.of("gate")),
                new Cell(1, 0, 0, new Owned("wall", BASE), List.of("gate")),
                new Cell(1, 1, 0, new Owned("wall", BASE), List.of()),
                new Cell(16, 0, 0, new Owned("gate", BASE), List.of())),
            "r-000000000001",
            List.of(),
            Set.of());
    return OwnershipIndex.merge(
        base,
        DIMENSION,
        roles,
        List.of(
            new Cell(0, 0, 0, new Owned("paint", GLAZE), List.of()),
            new Cell(1, 0, 0, new Owned("paint", GLAZE), List.of())),
        "r-000000000002",
        List.of(),
        Set.of());
  }

  private static List<Cell> projectCells(String cellFile) throws IOException {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var schema = ContractSchemas.load(repository, "plan-cells.schema.json");
    assertEquals(List.of(), schema.findings());
    JsonNode cells = new ObjectMapper().readTree(cellFile);
    assertEquals(List.of(), schema.loaded().orElseThrow().schema().validate(cells));

    var projected = new ArrayList<Cell>();
    for (JsonNode cell : cells) {
      CellKind kind =
          switch (cell.path("kind").asString()) {
            case "write", "clear" -> CellKind.WRITE;
            case "confirm" -> CellKind.CONFIRM;
            default -> throw new IllegalArgumentException("an applied plan has no conflict cell");
          };
      JsonNode owner = cell.path("owner");
      Claim claim =
          owner.isNull()
              ? new Ownerless()
              : new Owned(owner.path("element").asString(), owner.path("role").asString());
      var coOwners = new ArrayList<String>();
      cell.path("co_owners").forEach(coOwner -> coOwners.add(coOwner.asString()));
      JsonNode at = cell.path("at");
      projected.add(
          new Cell(
              at.path(0).asLong(),
              at.path(1).asLong(),
              at.path(2).asLong(),
              claim,
              coOwners,
              kind));
    }
    return projected;
  }
}
