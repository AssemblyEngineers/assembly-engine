package org.assemblyengine.engine.language;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax;

/// Index a bound file's written values once. The member's recorded start selects the exact list
/// even when another block has an identical list or a field occurs in several rows.
public final class CapturedValues {
  private final SourceText source;
  private final Map<Integer, Integer> ends;
  private final Map<Integer, List<Syntax.Value>> lists = new LinkedHashMap<>();

  /// Capture the start of each list and the end of each complete value.
  public CapturedValues(SourceText source) {
    this.source = source;
    if (Parser.parseDesign(source) instanceof Parser.Result.Matched matched) {
      ends = BindingProjection.ends(source);
      for (var item : matched.tree().items()) {
        if (item instanceof Syntax.Block block) {
          for (var member : Shapes.members(block.body())) {
            if (member.value() instanceof Syntax.ListValue list)
              lists.put(list.offset(), list.items());
          }
        }
      }
    } else {
      ends = Map.of();
    }
  }

  /// Expanded records use their own origins, including a field supplied by a block header.
  public Optional<EditorQuery.Range> range(EditorQuery.ValuePlace place) {
    if (!source.path().equals(place.path())) return Optional.empty();
    var chain = place.origin();
    if (chain.isPresent()) {
      var token = chain.orElseThrow().token();
      return span(offset(token.start()), offset(token.end()));
    }
    var member = place.member();
    var row = place.row();
    var field = place.field();
    if (row.isEmpty()) return span(offset(member.start()), offset(member.end()));
    int index = row.getAsInt();
    if (index < 0) return Optional.empty();
    if (!member.rowSources().isEmpty()) {
      if (index >= member.rowSources().size()) return Optional.empty();
      var origin = member.rowSources().get(index);
      if (field.isEmpty()) return span(offset(origin.block()), offset(origin.end()));
      return origin.start(field.orElseThrow()).flatMap(value -> token(offset(value)));
    }
    if (!member.origins().isEmpty()) return Optional.empty();
    var list = lists.get(offset(member.start()));
    if (list == null || index >= list.size()) return Optional.empty();
    var item = list.get(index);
    if (field.isEmpty()) return token(item.offset());
    if (!(item instanceof Syntax.RecordValue record)) return Optional.empty();
    return Shapes.only(record, field.orElseThrow()).flatMap(entry -> token(entry.value().offset()));
  }

  private int offset(Place.Position position) {
    return source.offset(position.line(), position.column());
  }

  private Optional<EditorQuery.Range> token(int start) {
    return span(start, ends.getOrDefault(start, start));
  }

  private Optional<EditorQuery.Range> span(int start, int end) {
    return start < end
        ? Optional.of(new EditorQuery.Range(source.path(), start, end))
        : Optional.empty();
  }
}
