package org.assemblyengine.sync.protocol;

import java.util.List;
import org.assemblyengine.canonical.json.JsonValue;

/// One cell of a transaction: where it is, what it must hold, and what to write.
///
/// @param at the cell's position
/// @param expect the content the cell must hold, the plan's `from`
/// @param write the content to write
public record Cell(Position at, Content expect, Content write) {
  private static final List<String> MEMBERS = List.of("at", "expect", "write");

  /// The cell as the object the wire holds.
  JsonValue toJson() {
    return Out.members()
        .put("at", at.toJson())
        .put("expect", Writers.content(expect))
        .put("write", Writers.content(write))
        .build();
  }

  /// Reads a cell from its object.
  static Cell read(Node node) {
    node.object(MEMBERS, List.of());

    return new Cell(
        Position.read(node.member("at")),
        Readers.content(node.member("expect")),
        Readers.content(node.member("write")));
  }
}
