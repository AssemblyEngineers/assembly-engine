package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

  /// An emitted cell, with an empty block for adoption.
  record Cell(Position at, Role role, String block) {}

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
            List.of(),
            List.of(),
            new PartPayloads(registry, families.payloads(), families.designSets()));

    for (Site.Element element : site.elements()) {
      var result = new ArrayList<Cell>();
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
              result.add(new Cell(at, role, adopted ? "" : set.block()));
            }
          }
        }
      }
      cells.put(element.name(), List.copyOf(result));
    }

    for (Lowered element : lowered) {
      if (element instanceof Lowered.Composed composed) {
        var result = new ArrayList<Cell>();
        composed
            .cells()
            .forEach((at, set) ->
                result.add(
                    new Cell(at, AIR.equals(set.block()) ? Role.CLEAR : Role.WRITE, set.block())));
        cells.put(element.element().name(), List.copyOf(result));
      }
    }
    return Map.copyOf(cells);
  }
}
