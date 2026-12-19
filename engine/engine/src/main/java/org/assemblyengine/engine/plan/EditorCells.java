package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PartPayloads;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.SnapshotTiles;

/// The cells each element sets before composition, including cells already in the snapshot.
final class EditorCells {
  private static final String AIR = "minecraft:air";

  /// How a cell is set or adopted.
  enum Role {
    WRITE,
    CLEAR,
    ADOPT
  }

  /// An emitted cell, with an empty block for adoption. The role and block say what the element
  /// would set, even when an element written later in the same file takes the cell, whose name is
  /// `takenBy`.
  record Cell(Position at, Role role, String block, Optional<String> takenBy) {
    /// A cell no later element takes.
    Cell(Position at, Role role, String block) {
      this(at, role, block, Optional.empty());
    }
  }

  private static final SortedMap<Position, String> NONE_TAKEN =
      Collections.unmodifiableSortedMap(new TreeMap<Position, String>(Coordinates.BOTTOM_UP));

  private EditorCells() {}

  /// Projects the single lowering pass, retaining cells from each overlapping element separately.
  static Map<String, List<Cell>> of(
      Site site,
      List<Lowered> lowered,
      SnapshotTiles snapshot,
      Registry registry,
      FamilyDeclarations families) {
    var cells = new LinkedHashMap<String, List<Cell>>();
    var view = WorldFaults.view(snapshot);
    var equality = new Equality(families.masks());
    var content =
        Composition.of(
            registry,
            families.payloads(),
            families.merges(),
            site.setting(),
            Lowered.composed(lowered),
            new PartPayloads(registry, families.payloads(), families.designSets()));

    for (Site.Element element : site.elements()) {
      var result = new ArrayList<Cell>();
      var lost = content.taken().getOrDefault(element.name(), NONE_TAKEN);
      if (site.owns(element.name(), "core:base")) {
        var box = element.box();
        var block = content.block(element);
        for (long y = box.min().y(); y <= box.max().y(); y++) {
          var set = block.at(box.min().y(), y);
          for (long z = box.min().z(); z <= box.max().z(); z++) {
            for (long x = box.min().x(); x <= box.max().x(); x++) {
              var at = new Position(x, y, z);
              boolean adopted =
                  element.adopts()
                      && view.read(at)
                          .filter(stored -> ContentEquality.equal(equality, stored, set))
                          .isPresent();
              Role role = adopted ? Role.ADOPT : AIR.equals(set.block()) ? Role.CLEAR : Role.WRITE;
              result.add(
                  new Cell(
                      at, role, adopted ? "" : set.block(), Optional.ofNullable(lost.get(at))));
            }
          }
        }
      }
      cells.put(element.name(), List.copyOf(result));
    }

    for (Lowered element : lowered) {
      if (element instanceof Lowered.Composed composed) {
        var result = new ArrayList<Cell>();
        var lost = content.taken().getOrDefault(element.element().name(), NONE_TAKEN);
        composed
            .cells()
            .forEach((at, set) ->
                result.add(
                    new Cell(
                        at,
                        AIR.equals(set.block()) ? Role.CLEAR : Role.WRITE,
                        set.block(),
                        Optional.ofNullable(lost.get(at)))));
        cells.put(element.element().name(), List.copyOf(result));
      }
    }
    return Map.copyOf(cells);
  }
}
