package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Each;
import org.assemblyengine.engine.language.syntax.Syntax.Entry;
import org.assemblyengine.engine.language.syntax.Syntax.Parameter;
import org.assemblyengine.engine.language.syntax.Syntax.Parameters;
import org.jspecify.annotations.Nullable;

/// Separate the shared body once per written block, preserving order in both parts.
record TemplateRows(List<Entry> common, List<Each> rows) {
  /// The same written call supplies all its rows. Only the suffix and additions vary.
  record Instance(Block block, @Nullable Each row, String path) {
    /// Keep the qualifier on the written name until scoping.
    String name() {
      var named = row;
      return named == null ? block.name().text() : block.name().text() + "_" + named.name().text();
    }

    /// Name the written source as well as the generated identity.
    String description() {
      var named = row;
      if (named == null) return "`" + block.name().text() + "`";
      return "`"
          + path
          + "` is made from `"
          + block.type().text()
          + " "
          + block.name().text()
          + "`, row `"
          + named.name().text()
          + "`";
    }

    /// Common arguments come before those specific to this row.
    List<Parameter> arguments() {
      var common = block.call().orElseThrow().parameters().map(Parameters::items).orElse(List.of());
      var named = row;
      if (named == null || named.parameters().isEmpty()) return common;
      var all = new ArrayList<>(common);
      all.addAll(named.parameters().orElseThrow().items());
      return all;
    }
  }

  /// Paths are relative inside definitions and local to the selected assembly in designs.
  List<Instance> instances(Block block, String prefix) {
    String base = prefix + block.name().text();
    if (rows.isEmpty()) return List.of(new Instance(block, null, base));
    return rows.stream()
        .map(row -> new Instance(block, row, base + "_" + row.name().text()))
        .toList();
  }

  TemplateRows {
    common = List.copyOf(common);
    rows = List.copyOf(rows);
  }

  /// Preserve the original entries when the body has no rows.
  static TemplateRows of(Block block) {
    var entries = block.body().entries();
    if (entries.stream().noneMatch(Each.class::isInstance)) {
      return new TemplateRows(entries, List.of());
    }
    var common = new ArrayList<Entry>();
    var rows = new ArrayList<Each>();
    for (var entry : entries) {
      if (entry instanceof Each row) rows.add(row);
      else common.add(entry);
    }
    return new TemplateRows(common, rows);
  }
}
