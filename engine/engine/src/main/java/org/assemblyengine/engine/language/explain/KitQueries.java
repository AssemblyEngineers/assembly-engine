package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.kit.KitForm;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.EditorSyntax.Member;
import org.assemblyengine.engine.language.explain.KitOutline.Braced;
import org.assemblyengine.engine.language.explain.KitOutline.Occurrence;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;
import org.jspecify.annotations.Nullable;

/// Answers editor requests on the open text of a kit, from the captured bytes of one compile and
/// the registry it was judged against.
final class KitQueries {
  private final EditorQueries queries;
  private final EditorResult result;
  private final String path;
  private final KitOutline outline;

  /// Reads the open text of a kit that the compile holds.
  KitQueries(EditorQueries queries, String path) {
    this.queries = queries;
    this.result = queries.result();
    this.path = path;
    EditorResult.Source source = Objects.requireNonNull(result.kits().get(path), path);
    this.outline = new KitOutline(EditorSyntax.read(path, source.bytes()));
  }

  /// A finding's explanation, or what the entry type, key, role, brace or letter at an offset is.
  Optional<EditorQuery.Hover> hover(int offset) {
    Optional<EditorQuery.Hover> finding =
        new HoverDocs(queries).finding(outline.document(), path, offset);
    if (finding.isPresent()) return finding;

    for (Block block : outline.document().blocks()) {
      String entry = block.kind().spelling();
      if (!KitForm.entries().contains(entry)) continue;
      if (on(block.kind(), offset)) return Optional.of(hover(KitDocs.entry(entry), block.kind()));
      for (Member member : block.members()) {
        String key = member.name().spelling();
        if (on(member.name(), offset) && KitForm.keys(entry).contains(key)) {
          return Optional.of(hover(KitDocs.key(entry, key), member.name()));
        }
      }
    }
    return nameAt(offset).flatMap(this::nameHover);
  }

  /// The declaration of the role, brace, part or letter used at an offset.
  List<EditorQuery.Range> definition(int offset) {
    Optional<Occurrence> use = nameAt(offset).filter(found -> !found.declaration());
    return use.map(found ->
            occurrences(found, EditorQuery.Declaration.INCLUDE).stream()
                .filter(Occurrence::declaration)
                .map(this::range)
                .toList())
        .orElse(List.of());
  }

  /// The uses of the name at an offset in the order of the file, with its declaration when asked.
  /// The answer is the same from the declaration and from a use.
  List<EditorQuery.Range> references(int offset, EditorQuery.Declaration include) {
    return nameAt(offset)
        .map(found -> occurrences(found, include).stream().map(this::range).toList())
        .orElse(List.of());
  }

  private Optional<Occurrence> nameAt(int offset) {
    return outline.occurrences().stream()
        .filter(occurrence -> occurrence.start() <= offset && offset < occurrence.end())
        .findFirst();
  }

  /// Where the name of an occurrence is written, with its declaration or without.
  private List<Occurrence> occurrences(Occurrence of, EditorQuery.Declaration include) {
    return outline.occurrences().stream()
        .filter(occurrence -> occurrence.name().equals(of.name()))
        .filter(
            occurrence -> include == EditorQuery.Declaration.INCLUDE || !occurrence.declaration())
        .toList();
  }

  private EditorQuery.Range range(Occurrence occurrence) {
    return new EditorQuery.Range(path, occurrence.start(), occurrence.end());
  }

  private static boolean on(Token token, int offset) {
    return token.start() <= offset && offset < token.end();
  }

  private EditorQuery.Hover hover(EditorQuery.HoverDoc doc, Token token) {
    return new EditorQuery.Hover(doc, new EditorQuery.Range(path, token.start(), token.end()));
  }

  /// What a role, a brace or a letter is. A part has no hover.
  private Optional<EditorQuery.Hover> nameHover(Occurrence occurrence) {
    String name = occurrence.name().name();
    Optional<EditorQuery.HoverDoc> doc =
        switch (occurrence.name().sort()) {
          case ROLE -> Optional.of(role(name));
          case BRACE -> Optional.of(brace(name));
          case LETTER -> letter(name);
          case PART -> Optional.empty();
        };
    var range = new EditorQuery.Range(path, occurrence.start(), occurrence.end());
    return doc.map(found -> new EditorQuery.Hover(found, range));
  }

  /// A role's block string and the letters that paint it.
  private EditorQuery.HoverDoc role(String name) {
    var sections = new ArrayList<EditorQuery.HoverSection>();
    addSection(sections, "Block", roleBlock(name));
    addSection(sections, "Letters", letters(name));
    return doc(
        "role " + name,
        "A role: the kit's name for a block, which a letter of the legend and a cell of a part"
            + " paint with.",
        sections);
  }

  /// A brace's four blocks and the letters that paint it.
  private EditorQuery.HoverDoc brace(String name) {
    var sections = new ArrayList<EditorQuery.HoverSection>();
    addSection(sections, "Blocks", braceBlocks(name));
    addSection(sections, "Letters", letters(name));
    return doc(
        "brace " + name,
        "A brace: a block for each slope band, which a letter of the legend paints with.",
        sections);
  }

  /// What a letter of the legend paints, with that role's block or that brace's blocks.
  private Optional<EditorQuery.HoverDoc> letter(String letter) {
    Optional<Token> paint =
        Optional.ofNullable(outline.letters().get(letter))
            .flatMap(member -> KitOutline.word(member.value()));
    if (paint.isEmpty()) return Optional.empty();

    String name = paint.get().spelling();
    var sections = new ArrayList<EditorQuery.HoverSection>();
    String painted;
    if (outline.roles().containsKey(name)) {
      painted = "paints the role `" + name + "`.";
      addSection(sections, "Block", roleBlock(name));
    } else if (outline.named("brace").containsKey(name)) {
      painted = "paints the brace `" + name + "`.";
      addSection(sections, "Blocks", braceBlocks(name));
    } else {
      painted = "names `" + name + "`, which is no role and no brace of the kit.";
    }
    return Optional.of(
        doc(letter + " = " + name, "The letter `" + letter + "` " + painted, sections));
  }

  private static EditorQuery.HoverDoc doc(
      String title, String summary, List<EditorQuery.HoverSection> sections) {
    return new EditorQuery.HoverDoc(
        title, summary, sections, Optional.empty(), List.of(), List.of());
  }

  private static void addSection(
      List<EditorQuery.HoverSection> sections, String heading, List<String> items) {
    if (!items.isEmpty()) sections.add(new EditorQuery.HoverSection(heading, items));
  }

  /// The block string a role is given, when it is one complete string.
  private List<String> roleBlock(String role) {
    return Optional.ofNullable(outline.roles().get(role)).stream()
        .flatMap(member -> written(member.value()).stream())
        .map(block -> "`" + block + "`")
        .toList();
  }

  /// The block string of each band a brace writes, in the order of the bands.
  private List<String> braceBlocks(String brace) {
    Block block = outline.named("brace").get(brace);
    if (block == null) return List.of();
    return KitForm.keys("brace").stream()
        .flatMap(band ->
            KitOutline.member(block.members(), band).stream()
                .flatMap(member -> written(member.value()).stream())
                .map(string -> band + " `" + string + "`"))
        .toList();
  }

  private static Optional<String> written(List<Token> value) {
    return value.size() == 1 && EditorQueries.completeString(value.getFirst())
        ? Optional.of(EditorQueries.string(value.getFirst()))
        : Optional.empty();
  }

  /// The letters of the legend that name a role or a brace, in the order of the legend.
  private List<String> letters(String paint) {
    return outline.letters().entrySet().stream()
        .filter(letter ->
            KitOutline.word(letter.getValue().value())
                .filter(word -> word.spelling().equals(paint))
                .isPresent())
        .map(letter -> "`" + letter.getKey() + "`")
        .toList();
  }

  /// What can stand at an offset: an entry type, a key that is not written, a name of the kit, or a
  /// part of a block string. Nothing is offered in a comment.
  List<EditorQuery.Completion> completion(int offset) {
    if (offset < 0 || offset > outline.document().source().length() || inComment(offset)) {
      return List.of();
    }
    var items = new Items();
    Optional<Block> entry = enclosing(offset);
    if (entry.isEmpty()) {
      if (EditorQueries.header(outline.document(), offset)) entryTypes(offset, null, items);
    } else if (offset <= entry.orElseThrow().kind().end()) {
      entryTypes(offset, entry.orElseThrow(), items);
    } else if (offset > entry.orElseThrow().open()) {
      body(entry.orElseThrow(), offset, items);
    }
    return items.list();
  }

  /// The completions gathered, one for each label, in code point order.
  private static final class Items {
    private final Map<String, EditorQuery.Completion> items =
        new TreeMap<>(CodePointOrder.INSTANCE);

    void add(String prefix, String label, EditorQuery.CompletionKind kind, String detail) {
      if (label.startsWith(prefix)) {
        items.putIfAbsent(label, new EditorQuery.Completion(label, kind, detail));
      }
    }

    List<EditorQuery.Completion> list() {
      return List.copyOf(items.values());
    }
  }

  private boolean inComment(int offset) {
    return outline.document().tokens().stream()
        .anyMatch(token ->
            token.kind() == Tokens.Kind.COMMENT && token.start() < offset && offset <= token.end());
  }

  /// The entry an offset is in, from its type to its closing brace.
  private Optional<Block> enclosing(int offset) {
    int length = outline.document().source().length();
    return outline.document().blocks().stream()
        .filter(block ->
            block.kind().start() <= offset
                && (offset < block.end()
                    || (!block.complete() && offset == block.end() && offset == length)))
        .findFirst();
  }

  /// The entry types, without `kit` when an entry other than the one being written is one.
  private void entryTypes(int offset, @Nullable Block writing, Items items) {
    boolean held = outline.entries("kit").stream().anyMatch(kit -> !kit.equals(writing));
    String prefix = prefix(offset);
    KitForm.entries().stream()
        .filter(type -> !held || !type.equals("kit"))
        .forEach(type -> items.add(prefix, type, EditorQuery.CompletionKind.BLOCK, "kit"));
  }

  /// What an entry offers: its keys, or what the value the offset is in takes.
  private void body(Block block, int offset, Items items) {
    String entry = block.kind().spelling();
    int end = block.complete() ? block.end() - 1 : block.end();
    Optional<Member> value = valueAt(block.members(), end, offset);
    if (value.isEmpty()) {
      var available = KitForm.keys(entry);
      if (entry.equals("kit")
          && KitOutline.member(block.members(), "version")
              .filter(member ->
                  member.value().size() == 1 && member.value().getFirst().spelling().equals("1"))
              .isPresent()) {
        available = available.stream().filter(key -> !key.equals("surfaces")).toList();
      }
      keys(entry, available, block.members(), offset, items);
      return;
    }
    Member member = value.get();
    String key = member.name().spelling();
    switch (entry) {
      case "kit" -> kitValue(member, offset, items);
      case "brace" -> {
        if (KitForm.keys(entry).contains(key)) blockString(member.value(), offset, items);
      }
      case "part" -> {
        if (key.equals("cells")) cells(member, offset, items);
        if (key.equals("else")) parts(block, member.value(), offset, items);
      }
      default -> {}
    }
  }

  /// The member whose value an offset is in. An empty value reaches to the next member, and a value
  /// whose brackets are still open reaches to the end of what holds it.
  private static Optional<Member> valueAt(List<Member> members, int end, int offset) {
    for (int i = 0; i < members.size(); i++) {
      Member member = members.get(i);
      if (offset < member.valueStart()) continue;
      boolean inside;
      if (member.value().isEmpty()) {
        int next = i + 1 < members.size() ? members.get(i + 1).name().start() : end;
        inside = offset < next || (offset == next && next == end);
      } else {
        inside = offset <= member.value().getLast().end() || (unclosed(member) && offset <= end);
      }
      if (inside) return Optional.of(member);
    }
    return Optional.empty();
  }

  /// Whether the value of a member opens more braces and brackets than it closes.
  private static boolean unclosed(Member member) {
    int depth = 0;
    for (Token token : member.value()) {
      String text = token.spelling();
      if (text.equals("{") || text.equals("[")) depth++;
      if (text.equals("}") || text.equals("]")) depth--;
    }
    return depth > 0;
  }

  /// The keys that are not written yet, where one belongs: not on a string, a number or an `=`.
  private void keys(
      String entry, List<String> keys, List<Member> written, int offset, Items items) {
    boolean elsewhere =
        EditorQueries.tokenAt(outline.document(), offset)
            .filter(token ->
                token.kind() != Tokens.Kind.NAME
                    && !token.spelling().equals("}")
                    && !token.spelling().equals("]"))
            .isPresent();
    if (elsewhere) return;

    String prefix = prefix(offset);
    keys.stream()
        .filter(key -> KitOutline.member(written, key).isEmpty())
        .forEach(key ->
            items.add(prefix, key, EditorQuery.CompletionKind.MEMBER, KitDocs.type(entry, key)));
  }

  /// A value of `roles` is a block string and one of `legend` a role or a brace.
  private void kitValue(Member member, int offset, Items items) {
    Optional<Braced> record = outline.braced(member.value()).filter(found -> found.holds(offset));
    if (record.isEmpty()) return;
    if (member.name().spelling().equals("surfaces")) {
      keys("kit", List.copyOf(outline.roles().keySet()), record.get().members(), offset, items);
      return;
    }
    Optional<Member> value = valueAt(record.get().members(), record.get().end(), offset);
    if (value.isEmpty()) return;

    if (member.name().spelling().equals("roles")) {
      blockString(value.get().value(), offset, items);
    } else if (member.name().spelling().equals("legend")) {
      if (!takesWord(value.get().value(), offset)) return;
      String prefix = prefix(offset);
      outline
          .roles()
          .keySet()
          .forEach(role -> items.add(prefix, role, EditorQuery.CompletionKind.LOCAL_NAME, "role"));
      outline
          .named("brace")
          .keySet()
          .forEach(
              brace -> items.add(prefix, brace, EditorQuery.CompletionKind.LOCAL_NAME, "brace"));
    }
  }

  /// Inside a cell, its keys or the role its `role` names.
  private void cells(Member member, int offset, Items items) {
    Optional<Braced> cell =
        outline.records(member.value()).stream().filter(found -> found.holds(offset)).findFirst();
    if (cell.isEmpty()) return;
    Optional<Member> value = valueAt(cell.get().members(), cell.get().end(), offset);
    if (value.isEmpty()) {
      keys("cell", KitForm.cellKeys(), cell.get().members(), offset, items);
      return;
    }
    if (!value.get().name().spelling().equals("role") || !takesWord(value.get().value(), offset)) {
      return;
    }
    String prefix = prefix(offset);
    outline
        .roles()
        .keySet()
        .forEach(role -> items.add(prefix, role, EditorQuery.CompletionKind.LOCAL_NAME, "role"));
  }

  /// The other parts, at an `else`.
  private void parts(Block part, List<Token> value, int offset, Items items) {
    if (!takesWord(value, offset)) return;
    String prefix = prefix(offset);
    String own = part.name().spelling();
    outline.named("part").keySet().stream()
        .filter(name -> !name.equals(own))
        .forEach(name -> items.add(prefix, name, EditorQuery.CompletionKind.LOCAL_NAME, "part"));
  }

  /// Whether a word can be typed at an offset of a value: not inside a string or a number.
  private static boolean takesWord(List<Token> value, int offset) {
    return value.stream()
        .noneMatch(token ->
            token.kind() != Tokens.Kind.NAME && token.start() < offset && offset <= token.end());
  }

  private String prefix(int offset) {
    return EditorQueries.prefix(outline.document(), offset, Tokens.Kind.NAME);
  }

  /// Inside the quotes of a block string: the registry's block ids before the bracket, and after it
  /// the properties of the named block that are not given, or the values of the one being given.
  /// Without a registry, or for a block it does not list, nothing.
  private void blockString(List<Token> value, int offset, Items items) {
    if (value.size() != 1 || value.getFirst().kind() != Tokens.Kind.STRING) return;
    Token string = value.getFirst();
    int close = EditorQueries.completeString(string) ? string.end() - 1 : string.end();
    if (offset <= string.start() || offset > close) return;

    String spelling = string.spelling();
    String content =
        spelling.substring(1, spelling.length() - (EditorQueries.completeString(string) ? 1 : 0));
    String written =
        content.substring(0, content.offsetByCodePoints(0, offset - string.start() - 1));
    int bracket = written.indexOf('[');
    if (bracket < 0) {
      result
          .metadata()
          .ifPresent(metadata ->
              metadata
                  .blockIds()
                  .forEach(id ->
                      items.add(written, id, EditorQuery.CompletionKind.RESOURCE_ID, "block")));
      return;
    }

    if (written.indexOf(']') >= 0) return;
    result
        .metadata()
        .flatMap(metadata -> metadata.blockStates().of(written.substring(0, bracket)))
        .ifPresent(states -> properties(states, content.substring(bracket + 1), written, items));
  }

  /// The properties or property values at the end of what is written inside the brackets.
  private static void properties(
      Map<String, List<String>> states, String listed, String written, Items items) {
    String before = written.substring(written.indexOf('[') + 1);
    String current = before.substring(before.lastIndexOf(',') + 1);
    int equals = current.indexOf('=');
    if (equals >= 0) {
      String name = current.substring(0, equals);
      states
          .getOrDefault(name, List.of())
          .forEach(value -> items.add("", value, EditorQuery.CompletionKind.CHOICE, name));
      return;
    }

    Set<String> given = given(listed, (int) before.chars().filter(c -> c == ',').count());
    states.forEach((name, values) -> {
      if (!given.contains(name)) {
        items.add(current, name, EditorQuery.CompletionKind.MEMBER, String.join(", ", values));
      }
    });
  }

  /// The names of the properties the whole list gives, but for the one at an index.
  private static Set<String> given(String listed, int except) {
    int bracket = listed.indexOf(']');
    var parts =
        new ArrayList<>(
            Arrays.asList(
                listed.substring(0, bracket < 0 ? listed.length() : bracket).split(",", -1)));
    if (except < parts.size()) parts.remove(except);
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    parts.forEach(part -> {
      int equals = part.indexOf('=');
      names.add(equals < 0 ? part : part.substring(0, equals));
    });
    return names;
  }
}
