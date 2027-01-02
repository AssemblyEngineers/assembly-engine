package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Each;
import org.assemblyengine.engine.language.syntax.Syntax.Entry;

/// Separate the shared body once per written block, preserving order in both parts.
record TemplateRows(List<Entry> common, List<Each> rows) {
  TemplateRows {
    common = List.copyOf(common);
    rows = List.copyOf(rows);
  }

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
