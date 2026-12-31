package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.language.BuiltIn.Field;
import org.assemblyengine.engine.language.BuiltIn.Kind;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Entry;
import org.assemblyengine.engine.language.syntax.Syntax.ListEntry;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Name;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;
import org.assemblyengine.engine.layout.ElementScope;
import org.jspecify.annotations.Nullable;

/// Bind typed references locally without changing the parsed file used for model hashes and spans.
final class ScopedDesign {
  /// Only element positions admit a qualifier.
  private enum Position {
    ELEMENT,
    LOCAL
  }

  private final ElementScope scope;
  private final SourceText source;
  private final List<Finding> findings;

  ScopedDesign(ElementScope scope, SourceText source, List<Finding> findings) {
    this.scope = scope;
    this.source = source;
    this.findings = findings;
  }

  /// A declaration's block type determines whether its second word is an element identity.
  Block block(Block written, @Nullable BuiltIn kind, Kinds kinds, List<String> used) {
    boolean element =
        kind == null || kind == BuiltIn.CELLS || kind == BuiltIn.OWNS || kind == BuiltIn.DOWNGRADE;
    List<Field> fields = kind == null ? declared(written, kinds, used) : kind.fields();
    return block(written, fields, element ? Position.ELEMENT : Position.LOCAL);
  }

  /// Apply the same typed positions to an editor proposal whose declaration was already resolved.
  Block extension(Block written, List<Field> fields) {
    return block(written, fields, Position.ELEMENT);
  }

  /// Localize only the typed positions while preserving the original block's source spans.
  private Block block(Block written, List<Field> fields, Position position) {
    Name name = written.name();
    if (name.text().contains(".")) {
      String local = local(name.text(), name.offset(), position);
      name = new Name(name.offset(), local);
    }
    return new Block(written.type(), name, record(written.body(), fields), written.end());
  }

  /// Only a unique registration supplies a type. The binder reports missing and ambiguous kinds.
  private static List<Field> declared(Block block, Kinds kinds, List<String> used) {
    String type = block.type().text();
    List<String> registering = kinds.registering(type, used);
    if (registering.size() != 1) return List.of();
    return Binder.fields(kinds.members(registering.getFirst(), type).orElseThrow());
  }

  /// Walk by the declaration, retaining comments and positions for extension member digests.
  private RecordValue record(RecordValue body, List<Field> fields) {
    var entries = new ArrayList<Entry>();
    for (Entry entry : body.entries()) {
      if (entry instanceof Member member) {
        var field = fields.stream().filter(f -> f.name().equals(member.name().text())).findFirst();
        if (field.isPresent()) {
          entries.add(new Member(member.name(), value(member.value(), field.orElseThrow())));
          continue;
        }
      }
      entries.add(entry);
    }
    return new RecordValue(body.offset(), entries);
  }

  /// Only element references take a qualifier, including fields in declared record lists.
  private Value value(Value value, Field field) {
    if (value instanceof WordValue word)
      return word(word, field.kind() == Kind.ELEMENT ? Position.ELEMENT : Position.LOCAL);
    if (value instanceof ListValue list) {
      var entries = new ArrayList<ListEntry>();
      for (ListEntry entry : list.entries()) {
        if (entry instanceof WordValue word)
          entries.add(
              word(word, field.kind() == Kind.ELEMENTS ? Position.ELEMENT : Position.LOCAL));
        else if (entry instanceof RecordValue record && field.kind() == Kind.RECORDS)
          entries.add(record(record, field.fields()));
        else entries.add(entry);
      }
      return new ListValue(list.offset(), entries);
    }
    if (value instanceof RecordValue record && field.kind() == Kind.PROPERTIES) {
      for (Member property : Shapes.members(record)) {
        if (property.value() instanceof WordValue word) word(word, Position.LOCAL);
      }
    }
    return value;
  }

  /// Keep bare words and opaque strings unchanged.
  private WordValue word(WordValue word, Position position) {
    if (!word.text().contains(".")) return word;
    return new WordValue(word.offset(), local(word.text(), word.offset(), position));
  }

  /// A foreign qualifier or a dotted local name fails at the written token.
  private String local(String text, int offset, Position position) {
    boolean element = position == Position.ELEMENT;
    if (element && text.startsWith(scope.assembly() + ".")) return scope.local(text);
    findings.add(
        new Finding.Plain(
            Code.SYNTAX,
            Cause.UNEXPECTED_CHARACTER,
            Positions.at(source, offset),
            element
                ? "Expected an element of assembly " + scope.assembly() + "."
                : "Expected a local name."));
    return text;
  }
}
