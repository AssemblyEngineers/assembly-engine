package org.assemblyengine.engine.kit;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.DesignRecipe;
import org.assemblyengine.engine.editor.KitSection;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Shows a section of a kit that an editor holds as text, as a plan would place it.
public final class KitSections {
  // The text is no file, and no finding of it is reported.
  private static final String PATH = "kit.aekit";

  private KitSections() {}

  /// Gives the blocks of the grid of the named section, or why there are none.
  ///
  /// @param recipe what predicts the states, without which each block is as the kit writes it
  public static KitSection show(String text, String name, @Nullable DesignRecipe recipe) {
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    if (!(KitReader.read(PATH, bytes, null, null) instanceof Outcome.Done<Kit> kit)) {
      return new KitSection.UnreadableKit();
    }

    return kit.value().sections().stream()
        .filter(section -> section.name().equals(name))
        .findFirst()
        .<KitSection>map(section -> new KitSection.Shown(rows(kit.value(), section, recipe)))
        .orElseGet(() -> new KitSection.UnknownSection(name));
  }

  /// The grid's blocks, predicted on the cross-section they make, with the path running east so
  /// that a column further right is a cell further south.
  private static JsonArray rows(Kit kit, Kit.Section section, @Nullable DesignRecipe recipe) {
    var painted = new LinkedHashMap<String, BlockState>();
    kit.roles().forEach(role -> painted.put(role.name(), role.block()));
    // The path is level, so every brace cell is in the flat band.
    kit.braces().forEach(brace -> painted.put(brace.name(), brace.flat()));

    var written = new TreeMap<Position, BlockState>();
    for (int row = 0; row < section.height(); row++) {
      for (int column = 0; column < section.width(); column++) {
        Position at = across(section, column, row);
        section
            .cells()
            .get(row)
            .get(column)
            .paint()
            .ifPresent(paint -> written.put(at, painted.get(paint)));
      }
    }

    Map<Position, BlockState> shown = recipe == null ? written : recipe.endless(written);

    var rows = new ArrayList<JsonValue>();
    // The cells of one state share one object. A reply is measured only once it is built, and a
    // large grid of a state with many properties does not fit in memory as a copy for each cell.
    var states = new LinkedHashMap<BlockState, JsonValue>();
    for (int row = 0; row < section.height(); row++) {
      var cells = new ArrayList<JsonValue>();
      for (int column = 0; column < section.width(); column++) {
        BlockState block = shown.get(across(section, column, row));
        cells.add(block == null ? JsonNull.NULL : states.computeIfAbsent(block, KitSections::json));
      }
      rows.add(new JsonArray(List.copyOf(cells)));
    }

    return new JsonArray(rows);
  }

  /// Where a square of the grid stands across the path, from the cell on the path.
  private static Position across(Kit.Section section, int column, int row) {
    return new Position(0, section.row() - row, column - section.column());
  }

  /// A cell of a row of the result.
  private static JsonValue json(BlockState block) {
    var properties = new LinkedHashMap<String, JsonValue>();
    block.properties().forEach((name, value) -> properties.put(name, new JsonString(value)));
    return new JsonObject(
        Map.of("block", new JsonString(block.block()), "properties", new JsonObject(properties)));
  }
}
