package org.assemblyengine.engine.plan.cells;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;

/// Reconstructs a design solely from the captured data.
final class RecipeDesign {
  private RecipeDesign() {}

  /// Works out the cells with prediction and equality from the recipe.
  static DesignCells of(RecipeData recipe) {
    var byBoxName = new LinkedHashMap<String, RecipeData.BoxElement>();
    recipe.boxes().forEach(element -> byBoxName.put(element.name(), element));
    var bySparseName = new LinkedHashMap<String, RecipeData.SparseElement>();
    recipe.sparse().forEach(element -> bySparseName.put(element.name(), element));
    var boxes = recipe.settingBoxes().stream().map(byBoxName::get).toList();
    var sparse = recipe.settingSparse().stream().map(bySparseName::get).toList();
    var names = new LinkedHashSet<>(recipe.settingBoxes());
    names.addAll(recipe.settingSparse());

    var prediction =
        new CellPrediction(
            recipe.registry(),
            recipe.families(),
            WorldFaults.view(recipe.snapshot()),
            at -> contentAt(recipe.shared(), boxes, sparse, names, at),
            at -> runningWater(recipe.shared(), sparse, at));
    return new DesignRuns(recipe, prediction, recipe.held()).of();
  }

  /// A losing contribution cannot admit water on behalf of the source.
  private static boolean runningWater(
      Map<Position, RecipeData.Shared> shared, List<RecipeData.SparseElement> sparse, Position at) {
    if (shared.get(at) instanceof RecipeData.Shared.Won won) {
      return sparse.stream()
          .anyMatch(element ->
              element.name().equals(won.source()) && element.runningWater().contains(at));
    }
    return sparse.stream().anyMatch(element -> element.runningWater().contains(at));
  }

  /// Finds the content visible to prediction after composition.
  private static Optional<Content> contentAt(
      Map<Position, RecipeData.Shared> shared,
      List<RecipeData.BoxElement> boxes,
      List<RecipeData.SparseElement> sparse,
      Set<String> names,
      Position at) {
    switch (shared.get(at)) {
      case RecipeData.Shared.Won won -> {
        if (names.contains(won.source())) {
          return Optional.of(won.content());
        }
      }
      case RecipeData.Shared.Conflict _ -> {}
      case null -> {
        var cell = new Box(at, at);
        for (var element : boxes) {
          if (Boxes.contains(element.box(), cell)) {
            return Optional.of(element.block().at(element.box().min().y(), at.y()));
          }
        }
        for (var element : sparse) {
          Content found = element.cells().get(at);
          if (found != null) {
            return Optional.of(found);
          }
        }
      }
    }
    return Optional.empty();
  }
}
