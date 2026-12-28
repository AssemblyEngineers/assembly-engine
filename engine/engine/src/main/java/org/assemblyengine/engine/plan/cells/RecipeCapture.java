package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.editor.DesignRecipe;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Composition.Outcome;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;

/// Captures the composition and prediction inputs without expanding boxes.
final class RecipeCapture {
  private RecipeCapture() {}

  /// Copies the final planning pass's data into a reconstructible recipe.
  static DesignRecipe of(
      List<Site.Element> elements,
      List<Lowered.Composed> composed,
      Composition composition,
      List<String> settingBoxes,
      List<String> settingSparse,
      Set<String> held,
      CellPlanner.Stored stored,
      FamilyDeclarations families) {
    var boxes =
        elements.stream()
            .map(element ->
                new RecipeData.BoxElement(
                    element.name(), element.box(), composition.block(element)))
            .toList();

    var sparse = new ArrayList<RecipeData.SparseElement>();
    for (Lowered.Composed element : composed) {
      var cells = new TreeMap<Position, Content>(BOTTOM_UP);
      var runningWater = new LinkedHashSet<Position>();
      element
          .cells()
          .forEach((at, set) -> {
            Content content = composition.composed(set);
            cells.put(at, content);
            if (content.equals(WriteCell.AIR)
                && set.owner().filter(owner -> owner.role().runningWater()).isPresent()) {
              runningWater.add(at);
            }
          });
      sparse.add(new RecipeData.SparseElement(element.element().name(), cells, runningWater));
    }

    var shared = new TreeMap<Position, RecipeData.Shared>(BOTTOM_UP);
    composition
        .shared()
        .forEach((at, outcome) ->
            shared.put(
                at,
                switch (outcome) {
                  case Outcome.Won won ->
                      new RecipeData.Shared.Won(won.source().name(), won.source().content());
                  case Outcome.Conflict conflict ->
                      new RecipeData.Shared.Conflict(conflict.contenders());
                }));

    return new RecipeData(
        boxes,
        sparse,
        shared,
        settingBoxes,
        settingSparse,
        held,
        stored.snapshot(),
        stored.registry(),
        families);
  }
}
