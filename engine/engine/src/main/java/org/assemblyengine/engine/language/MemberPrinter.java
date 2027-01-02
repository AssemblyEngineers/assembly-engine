package org.assemblyengine.engine.language;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.ScalarText;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.language.syntax.BlockEdit;
import org.assemblyengine.engine.language.syntax.Canonical;
import org.assemblyengine.engine.language.syntax.Syntax;

/// Builds canonical edits from retained editor inputs and declarations.
public final class MemberPrinter {
  private MemberPrinter() {}

  /// Before opening an interactive session, reject the same targets as both edit paths.
  public static Optional<MemberEdit.Template> refusal(byte[] source, Place.Position start) {
    var parsed = SourceReader.readDesign(start.path(), source);
    if (!(parsed instanceof Outcome.Done<Parsed> done)) return Optional.empty();
    return TemplateWrites.refusal(done.value(), start);
  }

  /// Validates a proposal's values before producing one canonical replacement for its block.
  public static MemberEdit proposal(
      String path,
      byte[] source,
      Place.Position start,
      Map<String, MemberEdit.Declaration> members,
      Map<String, String> edits,
      List<EditorResult.Input> inputs,
      Map<String, List<String>> libraries,
      Map<String, String> libraryIds) {
    var parsed = SourceReader.readDesign(path, source);
    if (!(parsed instanceof Outcome.Done<Parsed> done)) return new MemberEdit.UnknownBlock();
    Parsed file = done.value();
    var refused = TemplateWrites.refusal(file, start);
    if (refused.isPresent()) return refused.orElseThrow();
    var found = blockAt(file, start);
    if (found.isEmpty()) return new MemberEdit.UnknownBlock();
    Syntax.Block original = found.orElseThrow();
    Place.Position end = Positions.at(file.source(), original.end());
    var kinds = kinds(libraries, libraryIds);
    List<String> data =
        inputs.stream()
            .filter(input -> input.kind().equals("data"))
            .filter(input -> input.digest().isPresent())
            .map(EditorResult.Input::path)
            .toList();
    var values =
        new java.util.TreeMap<String, Syntax.Value>(
            org.assemblyengine.canonical.json.CodePointOrder.INSTANCE);
    for (var edit : edits.entrySet()) {
      MemberEdit.Declaration declaration = members.get(edit.getKey());
      if (declaration == null) return new MemberEdit.UnknownMember();
      // The bytes read below would hold `?` for half of a surrogate pair, a value nobody proposed.
      if (!ScalarText.isWhole(edit.getValue())) return new MemberEdit.InvalidValue();
      String text = "block name { member = " + edit.getValue() + " }";
      var value = SourceReader.read(path, text.getBytes(StandardCharsets.UTF_8));
      if (!(value instanceof Outcome.Done<Parsed> accepted)) return new MemberEdit.InvalidValue();
      Parsed fragment = accepted.value();
      if (fragment.blocks().size() != 1) return new MemberEdit.InvalidValue();
      var body = fragment.blocks().getFirst().body();
      List<Syntax.Member> fields = Shapes.members(body);
      if (!singleMember(body, fields)
          || !PrintValues.accepts(
              declared(declaration), fragment, fields.getFirst(), kinds, data::contains)) {
        return new MemberEdit.InvalidValue();
      }
      var replacement =
          BoxEdits.retain(
              original.body(), edit.getKey(), declared(declaration), fields.getFirst().value());
      if (replacement.isEmpty()) return new MemberEdit.InvalidValue();
      values.put(edit.getKey(), replacement.orElseThrow());
    }
    if (NestedEdits.nested(original)) {
      var replacements = new java.util.LinkedHashMap<String, NestedEdits.Replacement>();
      values.forEach(
          (name, value) -> replacements.put(name, new NestedEdits.Replacement(Optional.of(value))));
      return NestedEdits.write(file, original, members, replacements, kinds, data::contains, null);
    }
    String block = Canonical.of(new Syntax.FileTree(List.of(original)));
    block = block.substring(0, block.length() - 1);
    for (var edit : values.entrySet()) {
      var current = SourceReader.readDesign(path, block.getBytes(StandardCharsets.UTF_8));
      Syntax.Block target = ((Outcome.Done<Parsed>) current).value().blocks().getFirst();
      block = BlockEdit.edit(target, edit.getKey(), List.of(edit.getValue())).block();
    }
    return new MemberEdit.Edited(start, end, block, Optional.empty());
  }

  /// A proposed value must fill just the synthetic member, without adding nested blocks.
  private static boolean singleMember(Syntax.RecordValue body, List<Syntax.Member> fields) {
    return fields.size() == 1
        && fields.getFirst().name().text().equals("member")
        && body.entries().stream().noneMatch(Syntax.Block.class::isInstance);
  }

  /// Validates a proposal for a new block and inserts its canonical form at the file's end.
  public static MemberEdit scratch(
      String path,
      byte[] source,
      String kind,
      String name,
      Map<String, MemberEdit.Declaration> members,
      Map<String, String> edits,
      List<EditorResult.Input> inputs,
      Map<String, List<String>> libraries,
      Map<String, String> libraryIds) {
    var parsed = SourceReader.readDesign(path, source);
    if (!(parsed instanceof Outcome.Done<Parsed> done)) return new MemberEdit.UnknownBlock();
    for (var held : done.value().blocks()) {
      if (!held.name().text().equals(name)) continue;
      var refused = TemplateWrites.refusal(done.value(), held);
      if (refused.isPresent()) return refused.orElseThrow();
    }
    String initial = kind + " " + name + " {}";
    byte[] block = initial.getBytes(StandardCharsets.UTF_8);
    var checked = SourceReader.read(path, block);
    if (!(checked instanceof Outcome.Done<Parsed> candidate)
        || candidate.value().blocks().size() != 1
        || !candidate.value().blocks().getFirst().type().text().equals(kind)
        || !candidate.value().blocks().getFirst().name().text().equals(name)) {
      return new MemberEdit.InvalidValue();
    }
    MemberEdit written =
        proposal(
            path,
            block,
            new Place.Position(path, 1, 1),
            members,
            edits,
            inputs,
            libraries,
            libraryIds);
    if (!(written instanceof MemberEdit.Edited edited)) return written;
    return append(done.value(), source, edited);
  }

  /// Validates the proposed settings together and appends their block in declaration order.
  public static MemberEdit firstSettings(
      String path, byte[] source, MemberEdit.FirstSettings settings) {
    var parsed = SourceReader.readDesign(path, source);
    if (!(parsed instanceof Outcome.Done<Parsed> done)) return new MemberEdit.UnknownBlock();

    var block = new StringBuilder("settings ").append(settings.group()).append(" {\n");
    var kinds = new Kinds(Map.of(), Map.of(), Map.of());
    for (var setting : settings.members()) {
      var text =
          PrintValues.spelling(
              declared(setting.declaration()), setting.value(), path, kinds, _ -> false);
      if (text.isEmpty()) return new MemberEdit.InvalidSettingValue(setting.name());
      block
          .append("  ")
          .append(setting.name())
          .append(" = ")
          .append(text.orElseThrow())
          .append('\n');
    }
    block.append('}');
    var fragment = SourceReader.read(path, block.toString().getBytes(StandardCharsets.UTF_8));
    if (!(fragment instanceof Outcome.Done<Parsed> valid)) {
      throw new IllegalStateException("a validated settings block is not printable");
    }

    Parsed file = valid.value();
    var target = file.blocks().getFirst();
    var written = Canonical.of(new Syntax.FileTree(List.of(target)));
    Optional<String> text =
        settings.form() == MemberEdit.SettingsForm.SINGLE
            ? Optional.of(Canonical.valueText(Shapes.members(target.body()).getFirst()))
            : Optional.empty();
    var start = new Place.Position(path, 1, 1);
    var edited =
        new MemberEdit.Edited(start, start, written.substring(0, written.length() - 1), text);
    return append(done.value(), source, edited);
  }

  /// Keeps existing text untouched and inserts the new canonical block at the end.
  private static MemberEdit.Edited append(Parsed file, byte[] source, MemberEdit.Edited edited) {
    Place.Position end = Positions.at(file.source(), file.source().length());
    String prefix = source.length == 0 ? "" : source[source.length - 1] == '\n' ? "\n" : "\n\n";
    return new MemberEdit.Edited(end, end, prefix + edited.block() + "\n", edited.text());
  }

  /// Validates and rewrites one member in the block at the given position.
  public static MemberEdit edit(
      String path,
      byte[] source,
      Place.Position start,
      Map<String, MemberEdit.Declaration> members,
      String name,
      JsonValue value,
      List<EditorResult.Input> inputs,
      Map<String, List<String>> libraries,
      Map<String, String> libraryIds) {
    var parsed = SourceReader.readDesign(path, source);
    if (!(parsed instanceof Outcome.Done<Parsed> done)) {
      return new MemberEdit.UnknownBlock();
    }
    Parsed file = done.value();
    var refused = TemplateWrites.refusal(file, start);
    if (refused.isPresent()) return refused.orElseThrow();
    var block = blockAt(file, start);
    if (block.isEmpty()) {
      return new MemberEdit.UnknownBlock();
    }
    MemberEdit.Declaration declaration = members.get(name);
    if (declaration == null) {
      return new MemberEdit.UnknownMember();
    }
    if (value instanceof JsonNull && !declaration.optional()) {
      return new MemberEdit.RequiredMember();
    }
    Optional<Syntax.Value> replacement = Optional.empty();
    var kinds = kinds(libraries, libraryIds);
    List<String> files =
        inputs.stream()
            .filter(input -> input.kind().equals("data"))
            .filter(input -> input.digest().isPresent())
            .map(EditorResult.Input::path)
            .toList();
    if (!(value instanceof JsonNull)) {
      var text = PrintValues.spelling(declared(declaration), value, path, kinds, files::contains);
      if (text.isEmpty()) {
        return new MemberEdit.InvalidValue();
      }
      String fragment = "block name { member = " + text.orElseThrow() + " }";
      var checked = SourceReader.read(path, fragment.getBytes(StandardCharsets.UTF_8));
      Parsed fragmentFile = ((Outcome.Done<Parsed>) checked).value();
      replacement =
          BoxEdits.retain(
              block.orElseThrow().body(),
              name,
              declared(declaration),
              Shapes.members(fragmentFile.blocks().getFirst().body()).getFirst().value());
      if (replacement.isEmpty()) return new MemberEdit.InvalidValue();
    }
    Syntax.Block target = block.orElseThrow();
    if (NestedEdits.nested(target)) {
      var text =
          replacement.map(
              next -> Canonical.valueText(new Syntax.Member(new Syntax.Name(0, name), next)));
      return NestedEdits.write(
          file,
          target,
          members,
          Map.of(name, new NestedEdits.Replacement(replacement)),
          kinds,
          files::contains,
          text.orElse(null));
    }
    var result = BlockEdit.edit(target, name, replacement.stream().toList());
    return new MemberEdit.Edited(
        start, Positions.at(file.source(), target.end()), result.block(), result.value());
  }

  /// An edit must identify the start of the block's kind token.
  private static Optional<Syntax.Block> blockAt(Parsed file, Place.Position start) {
    return file.blocks().stream()
        .filter(block -> Positions.at(file.source(), block.type().offset()).equals(start))
        .findFirst();
  }

  /// Compare accepted members as objects, keeping list order and distinguishing omitted fields.
  static boolean sameWritten(
      Parsed existing,
      Syntax.Block held,
      String proposal,
      Map<String, MemberEdit.Declaration> members,
      List<EditorResult.Input> inputs,
      Map<String, List<String>> libraries,
      Map<String, String> libraryIds) {
    if (TemplateExpansion.needed(held)) return false;
    var read =
        SourceReader.read(existing.source().path(), proposal.getBytes(StandardCharsets.UTF_8));
    if (!(read instanceof Outcome.Done<Parsed> parsed)) return false;
    if (TemplateExpansion.needed(parsed.value().blocks().getFirst())) return false;
    var declarations = new java.util.LinkedHashMap<String, Kinds.Declared>();
    members.forEach((name, member) -> declarations.put(name, declared(member)));
    var kinds = kinds(libraries, libraryIds);
    var data =
        inputs.stream()
            .filter(input -> input.kind().equals("data") && input.digest().isPresent())
            .map(EditorResult.Input::path)
            .toList();
    var original = NestedEdits.expand(existing, held, members);
    var replacement =
        NestedEdits.expand(parsed.value(), parsed.value().blocks().getFirst(), members);
    if (original.isEmpty() || replacement.isEmpty()) return false;
    var current =
        Binder.written(existing, original.orElseThrow(), declarations, kinds, data::contains);
    var proposed =
        Binder.written(
            parsed.value(), replacement.orElseThrow(), declarations, kinds, data::contains);
    return current.isPresent() && current.equals(proposed);
  }

  /// What checking a value needs of the load: where each library is, by path and by id.
  private static Kinds kinds(Map<String, List<String>> libraries, Map<String, String> libraryIds) {
    return new Kinds(Map.of(), Map.of(), libraries, Map.of(), libraryIds);
  }

  /// Converts retained metadata to the binder's declaration.
  static Kinds.Declared declared(MemberEdit.Declaration declaration) {
    var fields =
        declaration.fields().stream()
            .map(field ->
                new Kinds.Field(
                    field.name(),
                    Kinds.Type.valueOf(field.type()),
                    field.optional(),
                    field.choices(),
                    field.names().map(MemberPrinter::localNames),
                    field.rule()))
            .toList();
    return new Kinds.Declared(
        Kinds.Type.valueOf(declaration.type()),
        declaration.optional(),
        declaration.choices(),
        fields,
        false,
        declaration.names().map(MemberPrinter::localNames),
        false,
        Optional.empty(),
        declaration.rule());
  }

  /// Use the same scope and direction when checking references in the original and edited rows.
  private static org.assemblyengine.extension.api.Member.LocalNames localNames(
      EditorResult.LocalNames names) {
    return new org.assemblyengine.extension.api.Member.LocalNames(
        new org.assemblyengine.extension.api.Name(names.scope()),
        org.assemblyengine.extension.api.Member.LocalNames.Use.valueOf(names.use().name()));
  }
}
