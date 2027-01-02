package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorQuery.HoverDoc;
import org.assemblyengine.engine.editor.EditorQuery.HoverSection;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.Binder;
import org.assemblyengine.engine.language.LibraryPath;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.EditorSyntax.Document;
import org.assemblyengine.engine.language.explain.EditorSyntax.Member;
import org.assemblyengine.engine.language.syntax.Tokens.Kind;
import org.assemblyengine.engine.language.syntax.Tokens.Token;
import org.jspecify.annotations.Nullable;

/// Builds hover content from one compile: what a finding means, what a block type or member is for,
/// and what a value refers to.
///
/// A kernel construct is described from its language rules. An extension kind uses its retained
/// declaration and any help its component supplied. A hover that depends on a check that did not
/// run says so in a note rather than guessing.
final class HoverDocs {
  private final EditorQueries queries;
  private final EditorResult result;

  HoverDocs(EditorQueries queries) {
    this.queries = queries;
    this.result = queries.result();
  }

  /// The hover at a code point offset of a captured file, or none where there is nothing to say.
  Optional<EditorQuery.Hover> at(String path, int offset) {
    Document document = queries.documents().get(path);
    if (document == null) return Optional.empty();
    Optional<EditorQuery.Hover> finding = finding(document, path, offset);
    if (finding.isPresent()) return finding;

    Optional<Token> found = EditorQueries.tokenAt(document, offset);
    if (found.isEmpty()) return Optional.empty();
    Token token = found.orElseThrow();
    var template = queries.templates().hover(path, token);
    if (template.isPresent()) return template;
    for (Block block : document.blocks()) {
      if (block.kind().equals(token)) return kind(path, token);
      if (block.name().equals(token)) return element(path, block, token);
      if (!block.children().isEmpty()) {
        var nested =
            queries.registered(path, block).flatMap(kind -> nested(path, kind, block, token));
        if (nested.isPresent()) return nested;
      }
      for (Member member : block.members()) {
        if (member.name().equals(token)) return member(path, block, token);
        if (member.value().contains(token)) return value(path, block, member, token);
      }
    }
    if (EditorQueries.header(document, token.end())) {
      return queries
          .component(path, token.spelling())
          .flatMap(c -> kindDoc(path, token.spelling(), c, token));
    }
    return Optional.empty();
  }

  /// A block word stands for its list and a block name for the complete path in its name field.
  private static Optional<EditorQuery.Hover> nested(
      String path, EditorResult.Kind kind, Block root, Token token) {
    var row = NestedQueries.at(kind, root, token.start());
    if (row.isEmpty()) return Optional.empty();
    var current = row.orElseThrow();
    var block = current.block();
    var word = current.word();
    var range = range(path, token.start(), token.end());
    if (block.kind().equals(token) || block.name().equals(token)) {
      String summary =
          block.kind().equals(token)
              ? "Adds a record to `" + word.member().text() + "`."
              : "Sets `" + word.nameField().text() + "` to `" + current.path() + "`.";
      return Optional.of(
          new EditorQuery.Hover(
              new HoverDoc(
                  token.spelling(), summary, List.of(), Optional.empty(), List.of(), List.of()),
              range));
    }
    if (block.members().stream().noneMatch(member -> member.name().equals(token))) {
      return Optional.empty();
    }
    var facts = kind.presentation().member(word.member().text());
    return current.fields(kind).stream()
        .filter(field -> field.name().equals(token.spelling()))
        .map(field -> new EditorQuery.Hover(fieldDoc(field, facts.field(field.name())), range))
        .findFirst();
  }

  /// A finding's explanation, when the offset is on the token a finding is placed at.
  Optional<EditorQuery.Hover> finding(Document document, String path, int offset) {
    // A finding's token holds the offset only when it is the token under it, which is looked up
    // once however many findings there are.
    Optional<Token> under = EditorQueries.tokenAt(document, offset);
    if (under.isEmpty()) return Optional.empty();
    int end = under.orElseThrow().end();
    for (EditorResult.Diagnostic diagnostic : result.diagnostics()) {
      if (!(diagnostic.finding().place() instanceof Place.Position position)
          || !position.path().equals(path)) continue;
      int start = EditorQueries.offset(document, position);
      if (start < under.orElseThrow().start() || start > offset) continue;

      Explanation explanation = new Explainer(result).explain(diagnostic);
      var steps = new ArrayList<String>();
      explanation.steps().forEach(step -> steps.add(step.text()));
      String title = diagnostic.finding().code().text() + " " + diagnostic.finding().cause().text();
      var doc =
          new HoverDoc(
              title,
              explanation.summary(),
              steps.isEmpty() ? List.of() : List.of(new HoverSection("Next steps", steps)),
              explanation.steps().stream().flatMap(step -> step.example().stream()).findFirst(),
              explanation.details().stream().limit(1).toList(),
              explanation.references());
      return Optional.of(new EditorQuery.Hover(doc, range(path, start, end)));
    }
    return Optional.empty();
  }

  /// A block type in a block's header.
  private Optional<EditorQuery.Hover> kind(String path, Token token) {
    return queries
        .component(path, token.spelling())
        .flatMap(component -> kindDoc(path, token.spelling(), component, token));
  }

  /// A kernel or extension kind's documentation.
  private Optional<EditorQuery.Hover> kindDoc(
      String path, String kind, String component, Token token) {
    if (component.equals("kernel")) {
      return KernelDocs.block(kind)
          .map(doc ->
              new EditorQuery.Hover(
                  kernelKind(kind, doc), range(path, token.start(), token.end())));
    }
    return registered(component, kind)
        .map(doc ->
            new EditorQuery.Hover(extensionKind(doc), range(path, token.start(), token.end())));
  }

  /// A kernel block type: its purpose, members and an example.
  private static HoverDoc kernelKind(String kind, KernelDocs.Block doc) {
    Map<String, String> types = Binder.editorMembers(kind);
    Set<String> optional = Binder.editorOptionalMembers(kind);
    var members = new ArrayList<String>();
    doc.members()
        .forEach((name, text) ->
            members.add(
                "`"
                    + name
                    + "` ("
                    + types.getOrDefault(name, "")
                    + (optional.contains(name) ? ", optional" : "")
                    + "): "
                    + text));
    return new HoverDoc(
        signature(kind, types, optional) + "  (kernel)",
        doc.summary() + " Allowed in " + doc.allowed() + ".",
        List.of(new HoverSection("Members", members)),
        Optional.of(doc.example()),
        List.of(),
        List.of());
  }

  /// Presentation can describe constraints beyond the declared types. Only an authored example can
  /// attest to them. The placeholder block remains available for a bare declaration.
  private static HoverDoc extensionKind(EditorResult.Kind kind) {
    String component = kind.component();
    boolean presented = MemberHelp.supplied(kind);
    var sections = new ArrayList<HoverSection>();
    if (!presented) sections.add(declaredMembers(kind));
    List<String> reads = kind.reads().stream().map(HoverDocs::readText).toList();
    if (!reads.isEmpty()) {
      sections.add(new HoverSection("Reads", reads));
    }
    if (!kind.features().isEmpty()) {
      sections.add(
          new HoverSection(
              "Publishes",
              kind.features().stream()
                  .map(f ->
                      "the feature `"
                          + f.name()
                          + "` ("
                          + f.type()
                          + "), which other kinds can read")
                  .toList()));
    }

    String summary =
        kind.docs()
            .map(docs -> "From `" + component + "`: " + docs.summary())
            .orElseGet(() ->
                presented
                    ? ""
                    : "An element kind registered by `"
                        + component
                        + "`."
                        + " The component gives no description of it, so what follows is only what"
                        + " the engine reads from its registration; what each member means is the"
                        + " component's to say.");
    boolean placeholder = !presented;
    Optional<String> example =
        placeholder
            ? Optional.of(skeleton(kind))
            : kind.docs().flatMap(EditorResult.KindDocs::example);
    String title =
        presented
            ? kind.name() + " <name> { ... }"
            : signature(kind.name(), kind.members(), kind.optional());
    return new HoverDoc(
        title + "  (" + component + ")",
        summary,
        sections,
        example,
        placeholder
            ? List.of("The example is a skeleton with placeholder values, not a recommendation.")
            : List.of(),
        List.of(),
        presented ? MemberHelp.overview(kind) : Optional.empty());
  }

  /// Type guidance for kinds whose registrations give the editor no author help.
  private static HoverSection declaredMembers(EditorResult.Kind kind) {
    var members = new ArrayList<String>();
    kind.members()
        .forEach((member, type) ->
            members.add(
                "`"
                    + member
                    + "` ("
                    + type
                    + (kind.optional().contains(member) ? ", optional" : ", required")
                    + "): "
                    + Explainer.typeText(type, kind.names().get(member))
                    + choiceText(kind, member)
                    + fieldText(kind, member)));
    return new HoverSection("Members", members);
  }

  /// A member name: its type, whether it is required, and what it means.
  private Optional<EditorQuery.Hover> member(String path, Block block, Token token) {
    String name = token.spelling();
    String type = queries.members(path, block).get(name);
    if (type == null) return Optional.empty();

    boolean optional = queries.optional(path, block).contains(name);
    EditorResult.MemberPresentation facts = presentation(path, block, name);
    Optional<EditorResult.Kind> registered = queries.registered(path, block);
    boolean presented =
        registered.filter(MemberHelp::supplied).isPresent()
            || (queries.group(path, block).isPresent()
                && !facts.equals(EditorResult.MemberPresentation.EMPTY));
    String meaning =
        registered
            .map(kind -> extensionMemberMeaning(kind, name, facts))
            .orElseGet(() -> kernelMemberMeaning(path, block, name));
    EditorResult.LocalNames names = registered.map(kind -> kind.names().get(name)).orElse(null);
    MemberHelp.ValueHelp help =
        presented
            ? MemberHelp.memberHelp(name, facts, type, names)
            : shortHelp(name, facts, type, names);
    List<String> words = queries.choices(path, block).getOrDefault(name, List.of());
    var sections = new ArrayList<HoverSection>();
    if (type.equals("CHOICE") && !(presented && MemberHelp.hasChoiceHelp(facts))) {
      sections.add(new HoverSection("Values", words));
    }
    if (names != null) sections.add(LocalNameQueries.declaration(names));
    if (type.equals("RECORDS")) {
      sections.add(
          new HoverSection(
              "Fields",
              queries.recordFields(path, block).getOrDefault(name, List.of()).stream()
                  .map(field -> field.name() + ": " + field.type())
                  .toList()));
    }
    var notes = new ArrayList<String>();
    if (!presented) help.guidance().ifPresent(notes::add);
    registered.ifPresent(kind ->
        kind.reads().stream()
            .filter(read -> read.member().equals(name))
            .forEach(read -> notes.add("`" + kind.name() + "` " + readText(read))));
    if (type.equals("RESOURCE_ID") && registryMissing()) {
      notes.add(
          "No registry is selected, so the block named here is not checked and block ids are not offered.");
    }
    var doc =
        new HoverDoc(
            memberTitle(name, type, optional ? "optional" : "required", facts),
            (meaning + help.syntax()).stripTrailing()
                + registered.map(kind -> defaultText(kind, name)).orElse(""),
            sections,
            Optional.empty(),
            notes,
            List.of(),
            presented ? MemberHelp.detail(facts, words, help) : facts.text("description"));
    return Optional.of(new EditorQuery.Hover(doc, range(path, token.start(), token.end())));
  }

  /// Keep the short type summary for unpresented members, with row guidance in the notes.
  private static MemberHelp.ValueHelp shortHelp(
      String name,
      EditorResult.MemberPresentation facts,
      String type,
      EditorResult.@Nullable LocalNames names) {
    var guidance =
        type.equals("RECORDS")
            ? MemberHelp.memberHelp(name, facts, type, names).guidance()
            : Optional.<String>empty();
    return new MemberHelp.ValueHelp("Takes " + Explainer.typeText(type, names) + ".", guidance);
  }

  /// What an element or data file member stands for when it is left out, as a design would write
  /// it.
  private static String defaultText(EditorResult.Kind kind, String member) {
    return kind.namedDefault(member)
        .map(named -> "DATA_FILE".equals(kind.members().get(member)) ? "\"" + named + "\"" : named)
        .map(written -> " Default: `" + written + "`.")
        .orElse("");
  }

  /// Settings take their member meanings from the scoped group, the other kernel blocks from their
  /// fixed definitions.
  private String kernelMemberMeaning(String path, Block block, String name) {
    Optional<EditorResult.Group> group = queries.group(path, block);
    if (group.isPresent()) {
      return "A setting of the group `"
          + group.orElseThrow().name()
          + "` that `"
          + group.orElseThrow().component()
          + "` declares. ";
    }
    return KernelDocs.block(block.kind().spelling())
        .map(doc -> doc.members().get(name))
        .map(text -> text + " ")
        .orElse("");
  }

  /// Presentation prose is rendered by the plain author-text field. Legacy prose is the fallback.
  private static String extensionMemberMeaning(
      EditorResult.Kind kind, String name, EditorResult.MemberPresentation facts) {
    if (facts.text("description").isPresent()) return "";
    return MemberHelp.legacyDescription(kind, name)
        .map(text -> "From `" + kind.component() + "`: " + text + " ")
        .orElseGet(() ->
            MemberHelp.supplied(kind)
                ? ""
                : "`" + kind.component() + "` gives no description of this member. ");
  }

  /// Resolves presentation against the kind chosen for the file, including library files.
  private EditorResult.MemberPresentation presentation(String path, Block block, String name) {
    if (block.kind().spelling().equals("cells")
        && queries.component(path, "cells").filter("kernel"::equals).isPresent()) {
      return EditorResult.Presentation.CELLS.member(name);
    }
    return queries
        .presentation(path, block)
        .map(found -> found.member(name))
        .orElse(EditorResult.MemberPresentation.EMPTY);
  }

  /// Keeps the design signature visible beside an optional authored label.
  private static String memberTitle(
      String name, String type, String presence, EditorResult.MemberPresentation facts) {
    return facts.text("label").map(label -> label + " | ").orElse("")
        + name
        + ": "
        + type
        + " ("
        + presence
        + ")";
  }

  /// A string value that names something: an element, a block id or a data file.
  private Optional<EditorQuery.Hover> value(String path, Block block, Member member, Token token) {
    Optional<HoverDoc> field =
        fieldHover(path, block, member, token).or(() -> localName(path, token));
    if (field.isPresent()) {
      return field.map(doc -> new EditorQuery.Hover(doc, range(path, token.start(), token.end())));
    }
    boolean word = token.kind() == Kind.NAME;
    if (!word && !EditorQueries.completeString(token)) return Optional.empty();
    String type = queries.members(path, block).get(member.name().spelling());
    if (type == null) return Optional.empty();
    boolean names = type.equals("ELEMENT") || type.equals("ELEMENTS");
    if (word && !names) return Optional.empty();
    String value = word ? token.spelling() : EditorQueries.string(token);
    Optional<HoverDoc> doc =
        switch (type) {
          case "ELEMENT", "ELEMENTS" -> Optional.of(referenced(value, token.spelling()));
          case "RESOURCE_ID" -> Optional.of(resource(member.name().spelling(), value));
          case "DATA_FILE" -> Optional.of(dataFile(path, value));
          default -> Optional.empty();
        };
    return doc.map(d -> new EditorQuery.Hover(d, range(path, token.start(), token.end())));
  }

  /// The hover of a value of type `NAME`.
  private Optional<HoverDoc> localName(String path, Token token) {
    Document document = Objects.requireNonNull(queries.documents().get(path));
    return LocalNameQueries.selected(queries, path, token.start())
        .map(selected -> LocalNameQueries.hover(selected, document));
  }

  /// Describes a record field name, never a token inside one of its values. A field has a hover
  /// when its component presents it or when it holds a local name.
  private Optional<HoverDoc> fieldHover(String path, Block block, Member member, Token token) {
    String name = member.name().spelling();
    var facts = presentation(path, block, name);
    if (!recordFieldName(member.value(), token)) {
      return Optional.empty();
    }
    var fieldFacts = facts.field(token.spelling());
    return queries.recordFields(path, block).getOrDefault(name, List.of()).stream()
        .filter(field -> field.name().equals(token.spelling()))
        .filter(field -> facts.fields().containsKey(field.name()) || field.names().isPresent())
        .map(field -> fieldDoc(field, fieldFacts))
        .findFirst();
  }

  /// A field's own presentation guides writing its value within the row.
  private static HoverDoc fieldDoc(
      EditorResult.Field field, EditorResult.MemberPresentation facts) {
    MemberHelp.ValueHelp help =
        MemberHelp.valueHelp(facts, field.type(), field.names().orElse(null));
    return new HoverDoc(
        memberTitle(field.name(), field.type(), field.optional() ? "optional" : "required", facts),
        help.syntax(),
        field.names().map(LocalNameQueries::declaration).stream().toList(),
        Optional.empty(),
        List.of(),
        List.of(),
        MemberHelp.detail(facts, field.choices(), help));
  }

  /// Recognizes a name followed by an equals sign at the top level of a single row.
  private static boolean recordFieldName(List<Token> tokens, Token token) {
    if (token.kind() != Kind.NAME) return false;
    int depth = 0;
    for (int i = 0; i < tokens.size(); i++) {
      Token current = tokens.get(i);
      if (current.equals(token)) {
        return depth == 2 && i + 1 < tokens.size() && tokens.get(i + 1).spelling().equals("=");
      }
      switch (current.spelling()) {
        case "[", "{" -> depth++;
        case "]", "}" -> depth--;
        default -> {}
      }
    }
    return false;
  }

  /// The element a reference names, and whether it is one that can be read. The title of a name no
  /// element has is the reference as it is written.
  private HoverDoc referenced(String name, String written) {
    List<EditorQueries.Declaration> declared =
        queries.elementHeaders().stream()
            .filter(
                d -> queries.identity(d.block().name().spelling()).equals(queries.identity(name)))
            .toList();
    if (declared.isEmpty()) {
      return new HoverDoc(
          written,
          "No design file declares an element named `" + name + "`.",
          List.of(),
          Optional.empty(),
          List.of(),
          List.of());
    }
    if (declared.size() > 1) {
      return new HoverDoc(
          written,
          "More than one design file declares `" + name + "`, so this reference is ambiguous.",
          List.of(),
          Optional.empty(),
          List.of(),
          List.of());
    }
    EditorQueries.Declaration target = declared.getFirst();
    String kind = target.block().kind().spelling();
    boolean extension =
        queries.component(target.path(), kind).filter(c -> !c.equals("kernel")).isPresent();
    return new HoverDoc(
        kind + " " + name,
        "Names "
            + Explainer.label(target.block())
            + " in `"
            + target.path()
            + "`"
            + (extension
                ? "."
                : ", a kernel element, which publishes no facets or features, so no kind can read it."),
        List.of(),
        Optional.empty(),
        List.of(),
        List.of());
  }

  /// A resource id, and whether the selected registry lists it.
  private HoverDoc resource(String member, String id) {
    String summary;
    List<String> notes = new ArrayList<>();
    if (member.equals("dimension")) {
      summary =
          "The dimension `" + id + "`. A stored snapshot used with this assembly must be of it.";
    } else if (registryMissing()) {
      summary = "The block `" + id + "`.";
      notes.add("No registry is selected, so whether the server knows this block is not checked.");
    } else {
      boolean listed = result.metadata().map(m -> m.blockIds().contains(id)).orElse(false);
      summary =
          "The block `"
              + id
              + "`, which the selected registry "
              + (listed ? "lists." : "does not list, so a plan cannot set it.");
    }
    return new HoverDoc("\"" + id + "\"", summary, List.of(), Optional.empty(), notes, List.of());
  }

  /// A data file a string in a design file names, and whether it exists. Only the file it names
  /// counts, not one of the same path that belongs to another owner.
  private HoverDoc dataFile(String design, String written) {
    Optional<LibraryPath> named = LibraryPath.read(written);
    String summary =
        named
            .map(this::libraryFile)
            .orElseGet(() ->
                "The file `data/"
                    + written
                    + "`"
                    + presence(queries.namedFile(design, written).orElse("")));
    return new HoverDoc(
        "\"" + written + "\"", summary, List.of(), Optional.empty(), List.of(), List.of());
  }

  /// What a string that names a library's file says of the file.
  private String libraryFile(LibraryPath named) {
    String said = "The file `data/" + named.path() + "` of the library `" + named.library() + "`";
    Optional<String> directory =
        result.metadata().map(metadata -> metadata.libraryIds().get(named.library()));
    if (directory.isEmpty()) return said + ", which `world.lock` does not lock.";
    return said + presence(named.file(directory.orElseThrow()).orElse(""));
  }

  /// Ends the sentence about a file with what the compile captured at its path.
  private String presence(String file) {
    return queries.captured(file) ? ", which the lowerer reads." : ", which does not exist.";
  }

  /// An element's name in its header: its kind, and its cells when they are known.
  private Optional<EditorQuery.Hover> element(String path, Block block, Token token) {
    if (queries.element(path, block).isEmpty()) return Optional.empty();
    String name = token.spelling();
    var notes = new ArrayList<String>();
    String cells;
    Optional<EditorResult.Element> bound =
        result.bound().stream()
            .flatMap(b -> b.elements().stream())
            .filter(e -> e.name().equals(queries.identity(name)))
            .findFirst();
    if (bound.flatMap(EditorResult.Element::box).isPresent()) {
      EditorResult.Box box = bound.flatMap(EditorResult.Element::box).orElseThrow();
      cells =
          " It sets cells from ["
              + box.minX()
              + ", "
              + box.minY()
              + ", "
              + box.minZ()
              + "] to ["
              + box.maxX()
              + ", "
              + box.maxY()
              + ", "
              + box.maxZ()
              + "].";
    } else {
      cells = "";
      if (worldUnavailable()) {
        notes.add(
            "Its cells are not known: lowering needs a stored snapshot and registry, and one or both are not selected or usable.");
      }
    }
    cells += takenSentences(bound.flatMap(EditorResult.Element::cells).orElse(List.of()), path);
    var doc =
        new HoverDoc(
            block.kind().spelling() + " " + name,
            "The element `" + name + "`, " + Explainer.label(block) + " in `" + path + "`." + cells,
            List.of(),
            Optional.empty(),
            notes,
            List.of());
    return Optional.of(new EditorQuery.Hover(doc, range(path, token.start(), token.end())));
  }

  /// One sentence for each element written later in the same file that takes some of the element's
  /// cells, in code point order of the taking element's name. Empty when no cell is taken.
  private static String takenSentences(List<EditorResult.Cell> cells, String path) {
    var counts = new TreeMap<String, Long>(CodePointOrder.INSTANCE);
    cells.forEach(cell -> cell.takenBy().ifPresent(by -> counts.merge(by, 1L, Long::sum)));
    var text = new StringBuilder();
    counts.forEach((by, count) ->
        text.append(" `")
            .append(by)
            .append("`, written later in `")
            .append(path)
            .append("`, takes ")
            .append(count)
            .append(" of its cells."));
    return text.toString();
  }

  /// A component's registered kind of a name.
  private Optional<EditorResult.Kind> registered(String component, String name) {
    return result.metadata().stream()
        .flatMap(m -> m.kinds().stream())
        .filter(k -> k.component().equals(component) && k.name().equals(name))
        .findFirst();
  }

  /// What a read takes, as a sentence about its member.
  static String readText(EditorResult.KindRead read) {
    String what =
        switch (read.read()) {
          case DIGEST -> "the digest";
          case FEATURE -> "the feature `" + read.target() + "`";
          case FACET ->
              "the cells it sets under the role `"
                  + read.target()
                  + "` (its `"
                  + read.target()
                  + "` facet)";
          case COMPOSED_FACET -> "the cells composition awards it under `" + read.target() + "`";
        };
    return "reads, through `"
        + read.member()
        + "`, "
        + what
        + " of the element `"
        + read.member()
        + "` names, which must be an extension element of the assembly"
        + (read.read() == EditorResult.ReadKind.FEATURE
            ? " whose kind publishes that feature."
            : ".");
  }

  /// A kind's members as a one-line block signature, optional ones marked.
  private static String signature(String kind, Map<String, String> members, Set<String> optional) {
    var parts = new ArrayList<String>();
    members.forEach(
        (name, type) -> parts.add(name + (optional.contains(name) ? "?" : "") + ": " + type));
    return kind + " <name> { " + String.join(", ", parts) + " }";
  }

  /// The words of a choice member, for a line about the member, and none for any other member.
  private static String choiceText(EditorResult.Kind kind, String member) {
    List<String> words = kind.choices().getOrDefault(member, List.of());
    return words.isEmpty()
        ? ""
        : ", one of " + String.join(", ", words.stream().map(word -> "`" + word + "`").toList());
  }

  /// The fields of a records member, for a line about the member, and none for any other member.
  private static String fieldText(EditorResult.Kind kind, String member) {
    List<EditorResult.Field> fields = kind.fields().getOrDefault(member, List.of());
    return fields.isEmpty()
        ? ""
        : ", each record holding "
            + String.join(
                ", ",
                fields.stream()
                    .map(field -> "`" + field.name() + "` (" + field.type() + ")")
                    .toList());
  }

  /// A block of the kind with a placeholder for each member, and the first word for a choice.
  private static String skeleton(EditorResult.Kind kind) {
    var text = new StringBuilder(kind.name()).append(" <name> {\n");
    kind.members()
        .forEach((name, type) ->
            text.append("  ")
                .append(name)
                .append(" = ")
                .append(
                    kind.choices().getOrDefault(name, List.of()).stream()
                        .findFirst()
                        .orElseGet(() -> Explainer.exampleValue(type)))
                .append('\n'));
    return text.append("}").toString();
  }

  private boolean registryMissing() {
    return !(result.status().registry() instanceof EditorResult.Stored.Loaded);
  }

  /// Whether lowering could not run for want of a stored file.
  private boolean worldUnavailable() {
    return result.status().checks().stream()
        .anyMatch(c ->
            c.name() == EditorResult.CheckName.WORLD
                && c.state() == EditorResult.CheckState.UNAVAILABLE);
  }

  private static EditorQuery.Range range(String path, int start, int end) {
    return new EditorQuery.Range(path, start, end);
  }
}
