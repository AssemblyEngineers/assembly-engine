package org.assemblyengine.engine.plan.cells;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.DesignCells;
import org.assemblyengine.engine.plan.cells.RecipeData.Shared;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;

/// Works out the design cells of a plan from the elements the planner composed: the cells every
/// element sets, in place or not and held out of the plan or not, each cell once.
///
/// A cell several elements set goes to the composition's outcome for it, so an element that loses
/// the cell has no run there and contenders that conflict have one run between them. The content of
/// a cell is the planned content, with the properties the connection and post rules of its family
/// predict, whether or not the element is held, so a client sees what the element would have set.
final class DesignRuns {
  private static final String AIR = "minecraft:air";

  private static final Comparator<DesignCells.Run> BY_PLACE =
      Comparator.<DesignCells.Run>comparingLong(DesignCells.Run::y)
          .thenComparingLong(DesignCells.Run::z)
          .thenComparingLong(DesignCells.Run::x);

  private final RecipeData recipe;
  private final CellPrediction prediction;
  private final Equality equality;
  private final Set<String> held;

  /// Design cells against the composition, the prediction and the equality of the plan, with the
  /// names of the elements held out of it.
  DesignRuns(RecipeData recipe, CellPrediction prediction, Equality equality, Set<String> held) {
    this.recipe = recipe;
    this.prediction = prediction;
    this.equality = equality;
    this.held = held;
  }

  /// The design cells of the `cells` elements and the extension elements that set cells.
  DesignCells of() {
    var runs = new ArrayList<DesignCells.Run>();
    for (RecipeData.BoxElement element : recipe.boxes()) {
      runs.addAll(cellsRuns(element));
    }

    for (RecipeData.SparseElement element : recipe.sparse()) {
      runs.addAll(extensionRuns(element));
    }

    runs.addAll(conflictRuns());
    runs.sort(BY_PLACE);

    return new DesignCells(runs);
  }

  /// The runs of a `cells` element over the cells it keeps in the composition.
  private List<DesignCells.Run> cellsRuns(RecipeData.BoxElement element) {
    Box box = element.box();
    var block = element.block();
    var runs = new ArrayList<DesignCells.Run>();

    for (long y = box.min().y(); y <= box.max().y(); y++) {
      Content set = block.at(box.min().y(), y);
      for (long z = box.min().z(); z <= box.max().z(); z++) {
        for (long x = box.min().x(); x <= box.max().x(); x++) {
          var at = new Position(x, y, z);
          kept(at, element.name(), set)
              .ifPresent(content -> append(runs, owned(at, element.name(), content)));
        }
      }
    }

    return runs;
  }

  /// The runs of an extension element over the cells it keeps in the composition.
  private List<DesignCells.Run> extensionRuns(RecipeData.SparseElement element) {
    String name = element.name();
    var runs = new ArrayList<DesignCells.Run>();

    // The cells are in order from the bottom up, so a run grows along its row.
    element
        .cells()
        .forEach((at, set) ->
            kept(at, name, set).ifPresent(content -> append(runs, owned(at, name, content))));

    return runs;
  }

  /// The runs of the cells whose contenders conflict.
  private List<DesignCells.Run> conflictRuns() {
    var runs = new ArrayList<DesignCells.Run>();
    recipe
        .shared()
        .forEach((at, outcome) -> {
          if (outcome instanceof Shared.Conflict(List<String> contenders)) {
            append(runs, new DesignCells.Conflict(at.x(), at.y(), at.z(), 1, contenders));
          }
        });

    return runs;
  }

  /// What the composition leaves the element at a cell: its own content when no other element sets
  /// the cell, the winner's content when it is the element, and nothing when it loses the cell or
  /// the contenders conflict.
  private Optional<Content> kept(Position at, String element, Content own) {
    return switch (recipe.shared().get(at)) {
      case null -> Optional.of(own);
      case Shared.Won won ->
          won.source().equals(element) ? Optional.of(won.content()) : Optional.empty();
      case Shared.Conflict _ -> Optional.empty();
    };
  }

  /// The one-cell run of an element that gets a cell set to `set` before its own prediction.
  private DesignCells.Owned owned(Position at, String owner, Content set) {
    Content planned = prediction.planned(at, set);
    boolean isHeld = held.contains(owner);
    // A cell the snapshot gives no content is not in place, and a held element writes nothing.
    boolean inPlace =
        !isHeld
            && prediction
                .snapshotContent(at)
                .filter(stored -> ContentEquality.equal(equality, stored, planned))
                .isPresent();
    boolean clear = AIR.equals(planned.block());

    return new DesignCells.Owned(
        at.x(),
        at.y(),
        at.z(),
        1,
        clear ? DesignCells.Role.CLEAR : DesignCells.Role.WRITE,
        planned.block(),
        clear ? Map.of() : planned.properties(),
        owner,
        isHeld,
        inPlace);
  }

  /// Adds a one-cell run to the runs, joining it to the last when it continues it.
  private static void append(List<DesignCells.Run> runs, DesignCells.Run cell) {
    if (!runs.isEmpty() && runs.getLast().continuedBy(cell)) {
      DesignCells.Run last = runs.removeLast();
      runs.add(last.part(last.x(), last.length() + 1));
    } else {
      runs.add(cell);
    }
  }
}
