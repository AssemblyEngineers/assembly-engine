package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.RowSource;
import org.assemblyengine.engine.language.BuiltIn.Field;
import org.assemblyengine.engine.language.TemplateSources.NamedRow;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Entry;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Name;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;
import org.assemblyengine.extension.api.NestedBlock;
import org.jspecify.annotations.Nullable;

/// Translates the written tree into ordinary records before binding. Only the original tree is used
/// for formatting and the model hash. The generated records retain their source positions.
final class NestedRows {
  /// The block used for binding and the origins of each expanded list in row order.
  record Expansion(Block block, Map<String, List<RowSource>> sources) {}

  /// One row and the written block which supplied its fields.
  private record Row(RecordValue value, RowSource source) {}

  private final SourceText source;
  private final Name instance;
  private final List<NestedBlock> words;
  private final List<Field> members;
  private final List<Finding> findings;
  private final TemplateSources sources;
  private final Set<String> written = new LinkedHashSet<>();
  private final Set<String> paths = new LinkedHashSet<>();
  private final Map<String, List<Row>> rows = new LinkedHashMap<>();

  /// Collect rows for one element, retaining the order of its first block for each list.
  private NestedRows(
      SourceText source,
      Name instance,
      List<NestedBlock> words,
      List<Field> members,
      List<Finding> findings,
      TemplateSources sources) {
    this.source = source;
    this.instance = instance;
    this.words = words;
    this.members = members;
    this.findings = findings;
    this.sources = sources;
  }

  /// The ordinary spelling passes through unchanged, including declarations that allow blocks.
  static Expansion expand(
      SourceText source,
      Block block,
      List<NestedBlock> words,
      List<Field> fields,
      List<Finding> findings) {
    return expand(source, block, words, fields, findings, new TemplateSources(findings));
  }

  /// Preserve written origins when a nested block comes from a template.
  static Expansion expand(
      SourceText source,
      Block block,
      List<NestedBlock> words,
      List<Field> fields,
      List<Finding> findings,
      TemplateSources sources) {
    if (block.body().entries().stream().noneMatch(Block.class::isInstance)) {
      return new Expansion(block, Map.of());
    }
    return new NestedRows(source, block.name(), words, fields, findings, sources).expand(block);
  }

  /// A written list and blocks for the same member conflict at the later spelling.
  private Expansion expand(Block block) {
    var entries = new ArrayList<Entry>();
    for (Entry entry : block.body().entries()) {
      if (entry instanceof Block child) {
        visit(child, null, block.name().text(), sources.namedRow(instance));
      } else if (entry instanceof Member member) {
        String name = member.name().text();
        if (rows.containsKey(name)) {
          member(member.name(), Cause.DUPLICATE);
        } else {
          written.add(name);
          entries.add(member);
        }
      } else {
        entries.add(entry);
      }
    }
    var origins = new LinkedHashMap<String, List<RowSource>>();
    rows.forEach((name, list) -> {
      int offset = list.getFirst().value().offset();
      var values = list.stream().map(Row::value).toList();
      var value = sources.copy(values.getFirst(), new ListValue(offset, List.copyOf(values)));
      entries.add(new Member(new Name(offset, name), value));
      origins.put(name, list.stream().map(Row::source).toList());
    });
    var body = new RecordValue(block.body().offset(), entries);
    return new Expansion(
        sources.copy(block, new Block(block.type(), block.name(), body, block.end())),
        Map.copyOf(origins));
  }

  /// Visit a parent before its children. Comparing the complete path also catches collisions where
  /// the same underscores could be read as different segment boundaries.
  private void visit(
      Block child, @Nullable NestedBlock parent, String prefix, @Nullable NamedRow ancestor) {
    var word =
        words.stream()
            .filter(candidate -> candidate.word().text().equals(child.type().text()))
            .findFirst();
    if (word.isEmpty() || !permitted(word.orElseThrow(), parent)) {
      member(child.type(), Cause.UNKNOWN);
      return;
    }
    var declaration = word.orElseThrow();
    String member = declaration.member().text();
    if (written.contains(member)) {
      member(child.type(), Cause.DUPLICATE);
      return;
    }
    String path = prefix + "_" + child.name().text();
    if (!paths.add(path)) {
      var chain = sources.chain(child.name());
      if (chain == null) {
        findings.add(
            new Finding.Named(
                Code.LOCAL_NAME, Cause.DUPLICATE_NAME, position(child.name().offset()), path));
      } else {
        sources.named(
            Code.LOCAL_NAME,
            Cause.DUPLICATE_NAME,
            path,
            List.of(new Origin("Nested name", chain.token())));
      }
      return;
    }
    sources.row(source, instance, child, prefix, path, ancestor);
    var named = sources.namedRow(child.name());
    rows.computeIfAbsent(member, _ -> new ArrayList<>())
        .add(row(child, declaration, parent, prefix, path));
    for (Entry entry : child.body().entries()) {
      if (entry instanceof Block nested) {
        visit(nested, declaration, path, named == null ? ancestor : named);
      }
    }
  }

  static boolean permitted(NestedBlock word, @Nullable NestedBlock parent) {
    return parent == null ? word.root() : word.parents().containsKey(parent.word());
  }

  /// Keep the value tokens and put the inferred values at the header that supplied them.
  private Row row(
      Block child, NestedBlock word, @Nullable NestedBlock parent, String prefix, String path) {
    var fields = new ArrayList<Member>();
    fields.add(inferred(word.nameField().text(), child.name(), path));
    if (parent != null) {
      String name = Objects.requireNonNull(word.parents().get(parent.word())).text();
      fields.add(inferred(name, child.type(), prefix));
    }
    var supplied = fields.stream().map(field -> field.name().text()).toList();
    for (Member member : Shapes.members(child.body())) {
      String name = member.name().text();
      if (supplied.contains(name)) {
        member(member.name(), Cause.DUPLICATE);
      } else {
        fields.add(member);
      }
    }
    var ordered = ordered(word, fields);
    var origins = new LinkedHashMap<String, Place.Position>();
    for (var field : ordered) {
      origins.put(
          field.name().text(), sources.position(source, field.value(), field.value().offset()));
    }
    var value = sources.copy(child, new RecordValue(child.type().offset(), List.copyOf(ordered)));
    var chain = sources.chain(child);
    if (chain == null) {
      return new Row(
          value, new RowSource(position(child.type().offset()), position(child.end()), origins));
    }
    return new Row(value, new RowSource(chain.token().start(), chain.token().end(), origins));
  }

  /// Keep unknown and repeated fields for ordinary binding to diagnose at their written tokens.
  private List<Member> ordered(NestedBlock word, List<Member> fields) {
    var declared =
        members.stream()
            .filter(member -> member.name().equals(word.member().text()))
            .findFirst()
            .orElseThrow()
            .fields();
    var ordered = new ArrayList<Member>();
    for (var field : declared) {
      fields.stream()
          .filter(member -> member.name().text().equals(field.name()))
          .forEach(ordered::add);
    }
    for (var field : fields) {
      if (declared.stream().noneMatch(member -> member.name().equals(field.name().text()))) {
        ordered.add(field);
      }
    }
    return ordered;
  }

  private Member inferred(String field, Name token, String text) {
    int offset = token.offset();
    return new Member(new Name(offset, field), sources.copy(token, new WordValue(offset, text)));
  }

  private Place.Position position(int offset) {
    return Positions.at(source, offset);
  }

  private void member(Name name, Cause cause) {
    findings.add(new Finding.Named(Code.MEMBER, cause, position(name.offset()), name.text()));
  }
}
