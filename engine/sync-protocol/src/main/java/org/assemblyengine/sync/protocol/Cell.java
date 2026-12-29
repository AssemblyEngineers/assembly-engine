package org.assemblyengine.sync.protocol;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonValue;

/// One cell of a transaction: where it is, what it must hold, and what to write.
///
/// @param at the cell's position
/// @param expect the content the cell must hold, the plan's `from`
/// @param write the content to write
/// @param runningWaterOf the completed transaction whose inverse can expect air or running water
public record Cell(Position at, Content expect, Content write, Optional<String> runningWaterOf) {
  private static final List<String> MEMBERS = List.of("at", "expect", "write");
  private static final String RUNNING_WATER_OF = "running_water_of";
  private static final Set<String> FLOWING_LEVELS =
      Set.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15");

  /// An ordinary exact or masked expectation.
  public Cell(Position at, Content expect, Content write) {
    this(at, expect, write, Optional.empty());
  }

  public Cell {
    if (runningWaterOf.isPresent() && !TransactionState.isId(runningWaterOf.get())) {
      throw Violation.at("/running_water_of", "must be a transaction id");
    }
  }

  /// The only contents a rollback can expect or accept under the running water rule.
  public static boolean airOrRunningWater(Content content) {
    if (!(content instanceof Content.Plain)) {
      return false;
    }
    if (content.block().equals("minecraft:air")) {
      return content.properties().isEmpty();
    }
    return content.block().equals("minecraft:water")
        && content.properties().size() == 1
        && FLOWING_LEVELS.contains(content.properties().getOrDefault("level", ""));
  }

  /// The cell as the object the wire holds.
  JsonValue toJson() {
    var members =
        Out.members()
            .put("at", at.toJson())
            .put("expect", Writers.content(expect))
            .put("write", Writers.content(write));
    runningWaterOf.ifPresent(id -> members.put(RUNNING_WATER_OF, Out.string(id)));
    return members.build();
  }

  /// Reads a cell from its object.
  static Cell read(Node node) {
    return read(node, Info.Profile.CURRENT);
  }

  /// The legacy schema rejects the extra member before any transaction checks.
  static Cell read(Node node, Info.Profile profile) {
    node.object(MEMBERS, profile == Info.Profile.CURRENT ? List.of(RUNNING_WATER_OF) : List.of());
    Optional<String> original =
        node.has(RUNNING_WATER_OF)
            ? Optional.of(node.member(RUNNING_WATER_OF).string())
            : Optional.empty();
    return node.build(() ->
        new Cell(
            Position.read(node.member("at")),
            Readers.content(node.member("expect")),
            Readers.content(node.member("write")),
            original));
  }
}
