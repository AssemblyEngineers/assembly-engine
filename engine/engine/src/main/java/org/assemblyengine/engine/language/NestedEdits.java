package org.assemblyengine.engine.language;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.language.syntax.Canonical;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.layout.ElementScope;
import org.jspecify.annotations.Nullable;

/// A list proposal for a nested spelling is a set of changes to existing value tokens. Check the
/// original against the retained declaration before writing any replacement.
final class NestedEdits {
  /// A half-open interval in the original source, in code points.
  private record Change(int start, int end, String text) {}

  /// The new value, or an explicit request to remove the member.
  record Replacement(Optional<Value> value) {}

  private final SourceText source;
  private final Map<Integer, Integer> ends;
  private final TreeSet<Integer> comments = new TreeSet<>();
  private final List<Change> changes = new ArrayList<>();

  /// Index the original tokens and comments once for all edits in the block.
  private NestedEdits(SourceText source) {
    this.source = source;
    this.ends = BindingProjection.ends(source);
    for (var token : Tokens.scan(source)) {
      if (token.kind() == Tokens.Kind.COMMENT) comments.add(token.start());
    }
  }

  static boolean nested(Block block) {
    return block.body().entries().stream().anyMatch(Block.class::isInstance);
  }

  /// Retain the declarations used by the binder and the editor's exactness check.
  private static Map<String, Kinds.Declared> declared(Map<String, MemberEdit.Declaration> members) {
    var declarations = new LinkedHashMap<String, Kinds.Declared>();
    members.forEach((name, member) -> declarations.put(name, MemberPrinter.declared(member)));
    return declarations;
  }

  /// Recover the same path names and element references as binding, even for qualified headers.
  static Optional<Block> expand(
      Parsed file, Block original, Map<String, MemberEdit.Declaration> members) {
    if (!nested(original)) return Optional.of(original);
    var fields = Binder.fields(declared(members));
    var words =
        members.values().stream()
            .flatMap(member -> member.nestedBlocks().stream())
            .filter(word -> word.kind().text().equals(original.type().text()))
            .toList();
    if (words.isEmpty()) return Optional.empty();
    var findings = new ArrayList<Finding>();
    var local = original;
    String path = file.source().path();
    int slash = path.indexOf('/');
    if (slash > 0) {
      try {
        var scope = ElementScope.of(path.substring(0, slash));
        local = new ScopedDesign(scope, file.source(), findings).extension(original, fields, words);
      } catch (IllegalArgumentException invalidScope) {
        return Optional.empty();
      }
    }
    var expanded = NestedRows.expand(file.source(), local, words, fields, findings);
    return findings.isEmpty() ? Optional.of(expanded.block()) : Optional.empty();
  }

  /// Both sides must bind. A change which would lose comments or change the tree is refused.
  static MemberEdit write(
      Parsed file,
      Block original,
      Map<String, MemberEdit.Declaration> members,
      Map<String, Replacement> replacements,
      Kinds kinds,
      Predicate<String> data,
      @Nullable String text) {
    var expanded = expand(file, original, members);
    if (expanded.isEmpty()) return new MemberEdit.InvalidValue();
    var declarations = declared(members);
    if (Binder.written(file, expanded.orElseThrow(), declarations, kinds, data).isEmpty()) {
      return new MemberEdit.InvalidValue();
    }
    var edits = new NestedEdits(file.source());
    var held = fields(expanded.orElseThrow().body());
    for (var edit : replacements.entrySet()) {
      var member = held.get(edit.getKey());
      var declaration = declarations.get(edit.getKey());
      var replacement = edit.getValue().value().orElse(null);
      if (declaration == null
          || !edits.change(original, edit.getKey(), member, replacement, declaration)) {
        return new MemberEdit.InvalidValue();
      }
    }
    String block = edits.apply(original);
    var read =
        SourceReader.readDesign(file.source().path(), block.getBytes(StandardCharsets.UTF_8));
    if (!(read instanceof Outcome.Done<Parsed> done)) return new MemberEdit.InvalidValue();
    var checked = expand(done.value(), done.value().blocks().getFirst(), members);
    if (checked.isEmpty()
        || Binder.written(done.value(), checked.orElseThrow(), declarations, kinds, data)
            .isEmpty()) {
      return new MemberEdit.InvalidValue();
    }
    return new MemberEdit.Edited(
        Positions.at(file.source(), original.type().offset()),
        Positions.at(file.source(), original.end()),
        block,
        Optional.ofNullable(text));
  }

  /// A synthetic list starts at a block word, never at an opening bracket.
  private boolean change(
      Block original,
      String name,
      @Nullable Member held,
      @Nullable Value replacement,
      Kinds.Declared declaration) {
    if (held == null) {
      if (replacement != null) {
        int end = original.end() - 1;
        String value = Canonical.valueText(new Member(new Syntax.Name(end, name), replacement));
        changes.add(new Change(end, end, " " + name + " = " + value + " "));
      }
      return true;
    }
    if (held.value() instanceof Syntax.ListValue
        && Shapes.members(original.body()).stream()
            .noneMatch(field -> field.name().text().equals(name))) {
      if (replacement == null) return false;
      var retained = BoxEdits.rows(held.value(), replacement, declaration.fields());
      return retained.isPresent() && rows(held.value(), retained.orElseThrow());
    }
    if (replacement == null) {
      return replace(held.name().offset(), held.value().offset(), "");
    }
    return value(held, new Member(held.name(), replacement));
  }

  /// Match fields by name. Inferred fields have no written key and their offsets point into the
  /// header. Comparing their exact text also rejects reordered or renamed paths.
  private boolean rows(Value held, Value replacement) {
    var before = Shapes.records(held).orElseThrow();
    var after = Shapes.records(replacement).orElseThrow();
    if (before.size() != after.size()) return false;
    for (int index = 0; index < before.size(); index++) {
      var original = fields(before.get(index));
      var proposed = fields(after.get(index));
      if (!original.keySet().equals(proposed.keySet())) return false;
      for (var field : original.entrySet()) {
        var current = field.getValue();
        var next = Objects.requireNonNull(proposed.get(field.getKey()));
        if (current.name().offset() == current.value().offset()) {
          if (!Canonical.memberText(current).equals(Canonical.memberText(next))) return false;
        } else if (!value(current, next)) return false;
      }
    }
    return true;
  }

  /// The binder has already rejected repetitions, so each field has exactly one source token.
  private static Map<String, Member> fields(RecordValue record) {
    var fields = new LinkedHashMap<String, Member>();
    for (var member : Shapes.members(record)) fields.put(member.name().text(), member);
    return fields;
  }

  /// Leave an equivalent spelling intact, even when it contains comments.
  private boolean value(Member held, Member proposed) {
    if (Canonical.memberText(held).equals(Canonical.memberText(proposed))) return true;
    int start = held.value().offset();
    return replace(start, start, Canonical.valueText(proposed));
  }

  /// Never drop a comment in the interval a tool would replace.
  private boolean replace(int start, int value, String text) {
    int end = Objects.requireNonNull(ends.get(value));
    if (!comments.subSet(start, end).isEmpty()) return false;
    changes.add(new Change(start, end, text));
    return true;
  }

  /// Copy all untouched intervals from the original source, including whitespace.
  private String apply(Block original) {
    var result = new StringBuilder();
    int start = original.type().offset();
    changes.sort(Comparator.comparingInt(Change::start));
    for (var change : changes) {
      result.append(source.spelling(start, change.start())).append(change.text());
      start = change.end();
    }
    return result.append(source.spelling(start, original.end())).toString();
  }
}
