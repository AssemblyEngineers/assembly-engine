package org.assemblyengine.build.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.build.reference.OwnershipIndex.Chunk;
import org.assemblyengine.build.reference.OwnershipIndex.Manifest;
import org.assemblyengine.build.reference.OwnershipIndex.Record;
import org.assemblyengine.build.reference.OwnershipIndex.Role;
import org.junit.jupiter.api.Test;

class ChunkRecordRulesTest {
  private static final Chunk CHUNK = new Chunk("minecraft:overworld", 0, 0);

  @Test
  void adjoiningIntervalsAndScopedClaimsInDifferentCellsAreValid() {
    List<Record> records =
        List.of(record(0, 1, 1, 2), record(0, 1, 2, 3), record(0, 1, 3, 0), record(1, 2, 1, 0));

    assertEquals(Set.of(), rules().violations(CHUNK, records));
  }

  @Test
  void unsortedRecordsStillExposeOverlapAndMultipleScopedClaims() {
    List<Record> records =
        List.of(record(0, 1, 2, 0), record(1, 1, 1, 0), record(0, 1, 1, 3), record(0, 2, 1, 0));

    assertEquals(
        Set.of("R-INDEX-16", "R-INDEX-21", "R-INDEX-179"), rules().violations(CHUNK, records));
  }

  @Test
  void equalStartsCheckBothEndsEvenWhenOneIntervalIsEmpty() {
    var empty = record(0, 1, 1, 1);
    var longer = record(0, 1, 1, 2);
    var expected = Set.of("R-INDEX-16", "R-INDEX-20", "R-INDEX-21");

    assertEquals(expected, rules().violations(CHUNK, List.of(empty, longer)));
    assertEquals(expected, rules().violations(CHUNK, List.of(longer, empty)));
  }

  private static ChunkRecordRules rules() {
    var roles =
        new TreeMap<>(Map.of("a", new Role("body", 1, true), "b", new Role("body", 2, true)));
    var manifest =
        new Manifest(new TreeMap<>(Map.of("owner", 1)), new TreeMap<>(), 2, 3, "", roles);
    return new ChunkRecordRules(manifest, Set.of(1L, 2L, 3L));
  }

  private static Record record(long x, int role, long since, long until) {
    return new Record(x, 0, 0, role, 1, since, until, List.of());
  }
}
