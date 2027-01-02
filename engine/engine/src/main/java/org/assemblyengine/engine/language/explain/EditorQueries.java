package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.language.Binder;
import org.assemblyengine.engine.language.BuiltIn;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.FieldNames;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Language;
import org.assemblyengine.engine.language.LibraryPath;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.EditorSyntax.Document;
import org.assemblyengine.engine.language.explain.EditorSyntax.Member;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;
import org.assemblyengine.engine.language.syntax.Utf8;
import org.assemblyengine.engine.layout.ElementScope;
import org.jspecify.annotations.Nullable;

/// Answers editor requests only from a compile's captured inputs and metadata.
public final class EditorQueries {
  private final EditorResult result;
  private volatile @Nullable FieldNames names;
  private final Map<String, Document> documents;
  private final List<String> siteUses;
  private final String assembly;
  private final TemplateQueries templates;

  /// Builds an index of the effective source bytes of one compile.
  public EditorQueries(EditorResult result) {
    this.result = result;
    var read = new TreeMap<String, Document>(CodePointOrder.INSTANCE);
    var kinds = result.metadata().map(EditorResult.Metadata::kinds).orElse(List.of());
    result
        .sources()
        .forEach((path, source) -> read.put(path, EditorSyntax.read(path, source.bytes(), kinds)));
    documents = Collections.unmodifiableMap(read);
    String worldHeader = worldHeader();
    assembly = scope(read).map(ElementScope::assembly).orElse("");
    siteUses =
        Optional.ofNullable(read.get(worldHeader)).map(EditorQueries::uses).orElse(List.of());
    templates = new TemplateQueries(this);
  }

  /// Use only the selected top-level assembly directory, even when a buffer is incomplete.
  private static Optional<ElementScope> scope(Map<String, Document> files) {
    // An opening failure can supply just the refused assembly header.
    if (!files.containsKey("world.ae") && files.size() != 1) return Optional.empty();
    var headers =
        files.keySet().stream().filter(path -> path.matches("[^/]+/assembly[.]ae")).toList();
    if (headers.size() != 1) return Optional.empty();
    try {
      String path = headers.getFirst();
      return Optional.of(ElementScope.of(path.substring(0, path.indexOf('/'))));
    } catch (IllegalArgumentException _) {
      return Optional.empty();
    }
  }

  /// Only original captures combine both headers in one file.
  String worldHeader() {
    return documents.containsKey("world.ae") ? "world.ae" : Language.SITE_FILE;
  }

  String assemblyHeader() {
    return assembly.isEmpty() ? Language.SITE_FILE : assembly + "/assembly.ae";
  }

  /// Normalize only typed element references. Foreign qualifiers cannot select local declarations.
  String identity(String name) {
    return name.contains(".") ? name : elementPrefix() + name;
  }

  /// The binder strips the selected qualifier only from element declarations. A dotted view or
  /// protection name is invalid and keeps its spelling in the shared namespace.
  String designName(Block block) {
    String name = block.instanceName();
    String kind = block.kind().spelling();
    if (kind.equals("view") || kind.equals("protection")) return name;
    String prefix = elementPrefix();
    return name.startsWith(prefix) ? name.substring(prefix.length()) : name;
  }

  private String elementPrefix() {
    return assembly.isEmpty() ? "" : assembly + ".";
  }

  /// Compare local spellings without changing the identities used for matches and exclusions.
  Near.Names elementNames(Collection<String> identities) {
    return new Near.Names(identities, elementPrefix());
  }

  boolean header(String path) {
    return path.equals(Language.SITE_FILE)
        || path.equals("world.ae")
        || (!assembly.isEmpty() && path.equals(assembly + "/assembly.ae"));
  }

  private List<String> kernelKinds(String path) {
    if (path.equals("world.ae")) return List.of("world");
    if (!assembly.isEmpty() && path.equals(assembly + "/assembly.ae")) return List.of("assembly");
    return Binder.editorKinds(path);
  }

  /// Gives the binder's declared type of a kernel member.
  public static Optional<String> kernelMemberType(String kind, String member) {
    return Binder.editorMemberType(kind, member);
  }

  /// The recovered syntax of each captured source, by path.
  Map<String, Document> documents() {
    return documents;
  }

  TemplateQueries templates() {
    return templates;
  }

  /// A library sees only its own declarations. A design sees its assembly and locked libraries.
  boolean visible(String path, String target) {
    if (header(target)) return false;
    if (library(path).isPresent()) return library(path).equals(library(target));
    return library(target).isPresent() || assembly.isEmpty() || target.startsWith(assembly + "/");
  }

  /// The compile these queries answer from.
  EditorResult result() {
    return result;
  }

  /// Formats a captured source without writing it, or gives nothing for a file of a locked library.
  public Optional<String> format(String path) {
    EditorResult.Source source = result.sources().get(path);
    if (source == null || isLibraryFile(path)) return Optional.empty();
    var formatted =
        assembly.isEmpty()
            ? Formatter.format(path, source.bytes())
            : Formatter.formatDesign(path, source.bytes());
    return switch (formatted) {
      case Outcome.Done<CanonicalText> done -> Optional.of(done.value().text());
      case Outcome.Refused<CanonicalText> _ -> Optional.empty();
    };
  }

  /// Lists complete, named top-level elements in source order.
  public List<EditorQuery.Symbol> symbols(String path) {
    Document document = documents.get(path);
    if (document == null) return List.of();
    return document.blocks().stream()
        .filter(block -> block.complete() && element(path, block).isPresent())
        .flatMap(block -> block.instances().stream())
        .map(block ->
            new EditorQuery.Symbol(
                identity(block.instanceName()), range(path, block.start(), block.end())))
        .toList();
  }

  /// Offers names appropriate to the cursor's recovered header, member or value.
  public List<EditorQuery.Completion> completion(String path, int offset) {
    if (result.kits().containsKey(path)) return new KitQueries(this, path).completion(offset);
    Document document = documents.get(path);
    if (document == null || offset < 0 || offset > document.source().length()) return List.of();
    var cursor = new Cursor(document, offset, tokenAt(document, offset));
    if (cursor.suppressesCompletion()) return List.of();

    var items = new LinkedHashMap<String, EditorQuery.Completion>();
    if (!header(path) && inSettingsName(document, offset)) {
      String prefix = prefix(document, offset, Tokens.Kind.NAME);
      groups(path)
          .forEach(group ->
              add(
                  items,
                  prefix,
                  group.name(),
                  EditorQuery.CompletionKind.BLOCK,
                  group.component()));
    } else {
      Optional<Block> enclosing = cursor.enclosingBlock();
      if (enclosing.isEmpty() || offset <= enclosing.get().kind().end()) {
        if (enclosing.isEmpty() && !header(document, offset)) return List.of();
        if (cursor.acceptsName()) completeHeader(path, cursor, items);
      } else if (offset <= enclosing.get().open()) {
        templates.complete(path, enclosing.get(), enclosing.get(), cursor, items);
      } else {
        completeBody(path, enclosing.get().at(offset), cursor, items);
      }
    }
    if (items.values().stream().anyMatch(EditorQueries::keepsOrder)) {
      return List.copyOf(items.values());
    }
    return items.values().stream()
        .sorted(Comparator.comparing(EditorQuery.Completion::label, CodePointOrder.INSTANCE))
        .toList();
  }

  /// Field and choice declarations have an order, as do the elements visible to a reference.
  private static boolean keepsOrder(EditorQuery.Completion item) {
    return item.info().isPresent()
        || item.kind() == EditorQuery.CompletionKind.ELEMENT
        || item.kind() == EditorQuery.CompletionKind.LOCAL_NAME;
  }

  /// A cursor may sit just past a token or an incomplete block while its value is being typed.
  record Cursor(Document document, int offset, Optional<Token> under) {
    /// A comment reaching the end of the document still owns the insertion point.
    boolean suppressesCompletion() {
      if (under.isPresent()) {
        Token token = under.get();
        return token.kind() == Tokens.Kind.COMMENT || token.spelling().equals("}");
      }
      return atEnd()
          && document.tokens().stream()
              .anyMatch(token -> token.kind() == Tokens.Kind.COMMENT && token.end() == offset);
    }

    boolean acceptsName() {
      return under.isEmpty() || under.get().kind() == Tokens.Kind.NAME;
    }

    boolean before(String delimiter) {
      return under
          .filter(token -> token.start() == offset && token.spelling().equals(delimiter))
          .isPresent();
    }

    private boolean atEnd() {
      return offset == document.source().length();
    }

    /// A missing closing brace keeps the last block open at the end of the document.
    Optional<Block> enclosingBlock() {
      return document.blocks().stream()
          .filter(block ->
              block.start() <= offset
                  && (offset < block.end()
                      || (offset == block.end()
                          && ((block.header().call().isPresent() && block.open() == block.end())
                              || (!block.complete() && atEnd())))))
          .findFirst();
    }

    /// Empty values stop before the next field. An unfinished record list owns its trailing space.
    boolean inValue(Block block, int index, @Nullable String type) {
      Member member = block.members().get(index);
      if (offset < member.valueStart()) return false;
      if (member.value().isEmpty()) {
        int end = nextMemberOrEnd(block, index);
        return offset < end || (offset == end && end == block.end());
      }
      return offset <= member.value().getLast().end()
          || (("RECORDS".equals(type) || "PROPERTIES".equals(type) || "ELEMENTS".equals(type))
              && unclosed(member));
    }
  }

  /// Kernel kinds are always available. Other kinds require a component visible to this file.
  private void completeHeader(
      String path, Cursor cursor, Map<String, EditorQuery.Completion> items) {
    String prefix = prefix(cursor.document(), cursor.offset(), Tokens.Kind.NAME);
    for (String kind : kernelKinds(path))
      add(items, prefix, kind, EditorQuery.CompletionKind.BLOCK, "kernel");
    if (header(path)) return;
    var components = used(path);
    for (EditorResult.Kind kind :
        result.metadata().stream().flatMap(metadata -> metadata.kinds().stream()).toList()) {
      if (components.contains(kind.component()))
        add(items, prefix, kind.name(), EditorQuery.CompletionKind.BLOCK, kind.component());
    }
  }

  /// A row header takes arguments from the template, not members from the kind.
  private boolean completeNamedRow(
      String path, Block block, Cursor cursor, Map<String, EditorQuery.Completion> items) {
    if (TemplateQueries.inInvalidRow(block, cursor.offset())) return true;
    if (block.row().isEmpty() || cursor.offset() > block.open()) return false;
    templates.complete(path, block, block, cursor, items);
    return true;
  }

  /// A recovered value takes precedence over field names even when its type is unknown.
  private void completeBody(
      String path, Block block, Cursor cursor, Map<String, EditorQuery.Completion> items) {
    if (completeNamedRow(path, block, cursor, items)) return;
    var kind = registered(path, block);
    if (kind.isPresent()) {
      var row = NestedQueries.completionScope(kind.orElseThrow(), block, null, cursor.offset());
      if (row.isPresent()) {
        completeRow(path, block, kind.orElseThrow(), row.orElseThrow(), cursor, items);
        return;
      }
    } else if (completeRowTemplate(path, block, cursor, items)) {
      return;
    }
    Map<String, String> fields = members(path, block);
    var supplied = templates.supplied(path, block);
    var literal = new TreeSet<String>(CodePointOrder.INSTANCE);
    literal.addAll(supplied.fields());
    for (int i = 0; i < block.members().size(); i++) {
      Member member = block.members().get(i);
      literal.add(member.name().spelling());
      String type = fields.get(member.name().spelling());
      if (cursor.inValue(block, i, type)) {
        if (type != null) completeValue(path, block, member, type, cursor, items);
        return;
      }
    }
    if (!cursor.acceptsName()) return;
    String prefix = prefix(cursor.document(), cursor.offset(), Tokens.Kind.NAME);
    var presentation = presentation(path, block);
    var optional = optional(path, block);
    var rows = kind.map(found -> NestedQueries.rows(found, block)).orElse(List.of());
    var assigned = assigned(block.members(), rows);
    assigned.addAll(supplied.fields());
    kind.ifPresent(found -> {
      for (var word : found.nestedBlocks()) {
        if (word.root() && !literal.contains(word.member().text())) {
          add(
              items,
              prefix,
              word.word().text(),
              EditorQuery.CompletionKind.BLOCK,
              word.member().text());
        }
      }
    });

    assigned.addAll(supplied.rows());
    fields.forEach((name, type) -> {
      if (assigned.contains(name) || !name.startsWith(prefix)) return;
      if (presentation.isPresent()) {
        var facts = presentation.orElseThrow().member(name);
        var description =
            facts
                .text("description")
                .or(() -> kind.flatMap(found -> MemberHelp.legacyDescription(found, name)));
        items.put(
            name,
            new WritableField(name, type, !optional.contains(name), facts, description)
                .completion());
      } else {
        add(items, prefix, name, EditorQuery.CompletionKind.MEMBER, type);
      }
    });
  }

  /// A field supplied by a nested spelling is already assigned in the enclosing element.
  static Set<String> assigned(List<Member> members, List<NestedQueries.Row> rows) {
    var assigned = new TreeSet<String>(CodePointOrder.INSTANCE);
    members.forEach(member -> assigned.add(member.name().spelling()));
    rows.forEach(row -> assigned.add(row.word().member().text()));
    return assigned;
  }

  /// A row template has no enclosing element to identify its record declaration.
  private boolean completeRowTemplate(
      String path, Block block, Cursor cursor, Map<String, EditorQuery.Completion> items) {
    var schema = nestedSchema(path, block);
    if (schema.isEmpty()) return false;
    var nested = schema.orElseThrow();
    var row =
        NestedQueries.completionScope(nested.kind(), block, nested.word(), cursor.offset())
            .orElseGet(nested::root);
    completeRow(path, block, nested.kind(), row, cursor, items);
    return true;
  }

  /// A nested body uses its records member's own fields and presentation. The parent and name
  /// supplied by this header cannot be written again.
  private void completeRow(
      String path,
      Block root,
      EditorResult.Kind kind,
      NestedQueries.Row row,
      Cursor cursor,
      Map<String, EditorQuery.Completion> items) {
    var block = row.block();
    if (cursor.offset() <= block.open()) {
      templates.complete(path, root, block, cursor, items);
      return;
    }
    var fields = row.fields(kind);
    var facts = kind.presentation().member(row.word().member().text());
    for (int index = 0; index < block.members().size(); index++) {
      var member = block.members().get(index);
      String name = member.name().spelling();
      var field = fields.stream().filter(candidate -> candidate.name().equals(name)).findFirst();
      if (!cursor.inValue(block, index, field.map(EditorResult.Field::type).orElse(""))) continue;
      field.ifPresent(found -> {
        if (found.type().equals("RESOURCE_ID")) {
          completeValue(path, root, member, found.type(), cursor, items);
        } else if (found.type().equals("ELEMENT")) {
          offerElements(
              path,
              root,
              name,
              found.rule(),
              valuePrefix(cursor.document(), cursor.offset()),
              items);
        } else {
          offerChoices(items, found.choices(), facts.field(name));
          found
              .names()
              .ifPresent(names ->
                  offerNames(
                      names,
                      localNames(path, root),
                      valuePrefix(cursor.document(), cursor.offset()),
                      items));
        }
      });
      return;
    }
    if (!cursor.acceptsName()) return;
    String prefix = prefix(cursor.document(), cursor.offset(), Tokens.Kind.NAME);
    var supplied = literalFields(path, block);
    var rootFields = root.equals(block) ? supplied : literalFields(path, root);
    for (var field : fields) {
      String name = field.name();
      if (row.inferred(name) || !name.startsWith(prefix) || supplied.contains(name)) {
        continue;
      }
      var info = facts.field(name);
      items.put(
          name,
          new WritableField(name, field.type(), !field.optional(), info, info.text("description"))
              .completion());
    }
    offerChildren(kind, row, rootFields, prefix, items);
  }

  /// A literal list excludes child headers. Other child headers can share the list.
  private static void offerChildren(
      EditorResult.Kind kind,
      NestedQueries.Row row,
      Set<String> rootFields,
      String prefix,
      Map<String, EditorQuery.Completion> items) {
    for (var word : kind.nestedBlocks()) {
      if (word.parents().containsKey(row.word().word())
          && !rootFields.contains(word.member().text())) {
        add(
            items,
            prefix,
            word.word().text(),
            EditorQuery.CompletionKind.BLOCK,
            word.member().text());
      }
    }
  }

  /// Include the written assignments and the fields inherited through a call.
  private Set<String> literalFields(String path, Block block) {
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    names.addAll(templates.supplied(path, block).fields());
    block.members().forEach(member -> names.add(member.name().spelling()));
    return names;
  }

  /// A setting and an element member both get their facts from the declaration in scope.
  Optional<EditorResult.Presentation> presentation(String path, Block block) {
    return registered(path, block)
        .map(EditorResult.Kind::presentation)
        .or(() -> group(path, block).map(EditorResult.Group::presentation));
  }

  private EditorResult.MemberPresentation memberFacts(String path, Block block, Member member) {
    return presentation(path, block)
        .map(found -> found.member(member.name().spelling()))
        .orElse(EditorResult.MemberPresentation.EMPTY);
  }

  /// A member or a record field with its resolved description and exact presentation facts.
  private record WritableField(
      String name,
      String type,
      boolean required,
      EditorResult.MemberPresentation facts,
      Optional<String> description) {
    /// Keep numeric facts in their declared representation, including exact rational strings.
    EditorQuery.Completion completion() {
      var values = facts.facts().members();
      var info =
          new EditorQuery.FieldInfo(
              required,
              description,
              facts.text("unit"),
              Optional.ofNullable(values.get("minimum")),
              Optional.ofNullable(values.get("maximum")),
              Optional.ofNullable(values.get("default")),
              MemberHelp.memberHelp(name, facts, type, null).guidance());
      return new EditorQuery.Completion(
          name, EditorQuery.CompletionKind.MEMBER, type, Optional.of(info));
    }
  }

  /// A choice offers every declared word, whatever part of one has been typed.
  static void offerChoices(
      Map<String, EditorQuery.Completion> items,
      List<String> words,
      EditorResult.MemberPresentation facts) {
    var help = MemberHelp.choiceFacts(facts);
    var preferred = facts.text("default");
    var socket = SocketFacts.from(facts.facts());
    for (String word : words) {
      var description = MemberHelp.text(help.get(word), "description");
      if (socket.isPresent()) {
        var provider = socket.orElseThrow().providers().get(new org.assemblyengine.extension.api.Name(word));
        description = Optional.of("Offered by " + provider + "." + description.map(text -> " " + text).orElse(""));
      }
      var info =
          new EditorQuery.ChoiceInfo(
              description,
              preferred.filter(word::equals).isPresent());
      items.putIfAbsent(
          word,
          new EditorQuery.Completion(
              word, EditorQuery.CompletionKind.CHOICE, "CHOICE", Optional.of(info)));
    }
  }

  /// The declared member type selects the candidate vocabulary and its prefix rules.
  private void completeValue(
      String path,
      Block block,
      Member member,
      String type,
      Cursor cursor,
      Map<String, EditorQuery.Completion> items) {
    Document document = cursor.document();
    int offset = cursor.offset();
    String prefix = valuePrefix(document, offset);
    if ("RESOURCE_ID".equals(type)) {
      offerResources(prefix, items);
    } else if ("ELEMENT".equals(type) || ("ELEMENTS".equals(type) && inList(member, offset))) {
      String field = member.name().spelling();
      var rule =
          registered(path, block)
              .map(kind -> kind.rules().getOrDefault(field, EditorResult.NameRule.NONE))
              .orElse(EditorResult.NameRule.NONE);
      offerElements(path, block, field, rule, prefix, items);
    } else if ("CHOICE".equals(type)) {
      offerChoices(
          items,
          choices(path, block).getOrDefault(member.name().spelling(), List.of()),
          memberFacts(path, block, member));
    } else if ("NAME".equals(type)) {
      registered(path, block)
          .map(kind -> kind.names().get(member.name().spelling()))
          .ifPresent(names -> offerNames(names, localNames(path, block), prefix, items));
    } else if ("RECORDS".equals(type)) {
      recordCompletion(
          block,
          document,
          member,
          offset,
          recordFields(path, block).getOrDefault(member.name().spelling(), List.of()),
          memberFacts(path, block, member),
          localNames(path, block),
          items);
    } else if ("PROPERTIES".equals(type)) {
      propertiesCompletion(document, block, member, offset, items);
    }
  }

  /// Offer block ids from the captured registry.
  void offerResources(String prefix, Map<String, EditorQuery.Completion> items) {
    result
        .metadata()
        .ifPresent(metadata ->
            metadata
                .blockIds()
                .forEach(id ->
                    add(items, prefix, id, EditorQuery.CompletionKind.RESOURCE_ID, "RESOURCE_ID")));
  }

  /// The id a `cells` block's `block` member names, when its value is one complete string.
  static Optional<String> blockId(Block block) {
    return block.members().stream()
        .filter(member -> member.name().spelling().equals("block"))
        .findFirst()
        .flatMap(
            member -> member.value().stream().filter(EditorQueries::completeString).findFirst())
        .map(EditorQueries::string);
  }

  /// Offers, inside the braces of a `properties` member, the properties the named block has and the
  /// member does not hold yet, or the values of the property the cursor is assigning. A cursor
  /// outside the braces or inside something nested offers nothing, as does a block the registry
  /// dump gives no properties or no block id.
  private void propertiesCompletion(
      Document document,
      Block block,
      Member member,
      int offset,
      Map<String, EditorQuery.Completion> items) {
    Optional<Map<String, List<String>>> states =
        blockId(block)
            .flatMap(id -> result.metadata().flatMap(metadata -> metadata.blockStates().of(id)));
    if (states.isEmpty()) return;

    List<Token> before = member.value().stream().filter(token -> token.start() < offset).toList();
    int start = openProperties(before);
    if (start < 0) return;
    Optional<String> active = activeField(before, start, offset);
    if (active.isPresent()) {
      states
          .get()
          .getOrDefault(active.get(), List.of())
          .forEach(value ->
              add(items, "", value, EditorQuery.CompletionKind.CHOICE, active.orElseThrow()));
      return;
    }

    String prefix = prefix(document, offset, Tokens.Kind.NAME);
    Set<String> held = assignedFields(before, start);
    states
        .get()
        .forEach((name, values) -> {
          if (!held.contains(name)) {
            add(items, prefix, name, EditorQuery.CompletionKind.MEMBER, String.join(", ", values));
          }
        });
  }

  /// Returns the one open brace of a `properties` value, or -1 when the cursor is outside it or in
  /// something nested.
  private static int openProperties(List<Token> before) {
    var open = new ArrayList<Integer>();
    for (int i = 0; i < before.size(); i++) {
      String text = before.get(i).spelling();
      if (text.equals("{") || text.equals("[")) open.add(i);
      if ((text.equals("}") || text.equals("]")) && !open.isEmpty()) open.removeLast();
    }
    if (open.size() != 1 || !before.get(open.getLast()).spelling().equals("{")) return -1;
    return open.getLast();
  }

  /// A list also accepts a name in the gaps between its items.
  private static boolean inList(Member member, int offset) {
    if (inName(member, offset)) return true;
    var tokens = member.value();
    if (tokens.isEmpty() || !tokens.getFirst().spelling().equals("[")) return false;
    if (tokens.stream().anyMatch(token -> token.kind() == Tokens.Kind.STRING)) return false;
    return offset >= tokens.getFirst().end()
        && (!tokens.getLast().spelling().equals("]") || offset <= tokens.getLast().start());
  }

  /// Whether the cursor is inside a string of the member's value, after its opening quote and not
  /// after its closing one, or in a word of it, from its first character to the one after its last.
  private static boolean inName(Member member, int offset) {
    return member.value().stream()
        .anyMatch(token ->
            (token.kind() == Tokens.Kind.STRING
                    && token.start() < offset
                    && offset <= (completeString(token) ? token.end() - 1 : token.end()))
                || (token.kind() == Tokens.Kind.NAME
                    && token.start() <= offset
                    && offset <= token.end()));
  }

  /// The words and strings of a member's value that may name an element: the one token of a member
  /// of type `ELEMENT`, and the tokens of the list of a member of type `ELEMENTS`, which sit
  /// directly in the list. A string that is not complete names nothing.
  static List<Token> elementNames(String type, Member member) {
    if ("ELEMENT".equals(type)) {
      return member.value().size() == 1 ? member.value() : List.of();
    }
    if (!"ELEMENTS".equals(type)) return List.of();

    var names = new ArrayList<Token>();
    int depth = 0;
    for (Token token : member.value()) {
      String text = token.spelling();
      if (text.equals("[") || text.equals("{")) depth++;
      if (text.equals("]") || text.equals("}")) depth--;
      if (depth == 1 && (token.kind() == Tokens.Kind.STRING || token.kind() == Tokens.Kind.NAME)) {
        names.add(token);
      }
    }
    return names;
  }

  /// The name a token holds when it is a word or a complete string.
  static Optional<String> named(Token token) {
    if (token.kind() == Tokens.Kind.NAME) return Optional.of(token.spelling());
    return completeString(token) ? Optional.of(string(token)) : Optional.empty();
  }

  /// Whether the cursor is in the name of a `settings` block: after the type, with at most the part
  /// of the name typed so far between them, and before the opening brace.
  private static boolean inSettingsName(Document document, int offset) {
    List<Token> before =
        document.tokens().stream()
            .filter(token -> token.kind() != Tokens.Kind.COMMENT && token.start() < offset)
            .toList();
    if (before.isEmpty()) return false;

    Token last = before.getLast();
    boolean naming = last.kind() == Tokens.Kind.NAME && last.end() >= offset && before.size() > 1;
    Token type = naming ? before.get(before.size() - 2) : last;
    return (naming || offset > type.end())
        && type.kind() == Tokens.Kind.NAME
        && type.spelling().equals(BuiltIn.SETTINGS.type())
        && header(document, type.end());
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

  /// A reference sees its own element's definitions. An open field sees the assembly and its kits.
  void offerNames(
      EditorResult.LocalNames names,
      List<LocalNameQueries.Written> element,
      String prefix,
      Map<String, EditorQuery.Completion> items) {
    var words = candidates(names, element);
    if (names.use() == EditorResult.NameUse.REFERS
        && element.stream().anyMatch(word -> !word.text().equals(word.word().spelling()))) {
      words = words.stream().sorted(CodePointOrder.INSTANCE).toList();
    }
    words.forEach(
        word -> add(items, prefix, word, EditorQuery.CompletionKind.LOCAL_NAME, names.scope()));
  }

  /// Definitions belong to their author. Reference candidates depend on the declared use.
  List<String> candidates(EditorResult.LocalNames scope, List<LocalNameQueries.Written> element) {
    return switch (scope.use()) {
      case DEFINES -> List.of();
      case REFERS -> LocalNameQueries.defined(element, scope.scope());
      case OPEN -> names().open(scope.scope());
    };
  }

  /// The declarations in the recovered assembly, in source order. Only a successfully parsed
  /// effective kit contributes names, even if another kit failed.
  FieldNames names() {
    var cached = names;
    if (cached != null) return cached;
    var aspects = result.metadata().flatMap(EditorResult.Metadata::aspects);
    var found = new FieldNames(aspects.orElse(EditorResult.Aspects.UNAVAILABLE));
    for (var declaration : designHeaders()) {
      Block block = declaration.block();
      var local = designName(block);
      String kind = block.kind().spelling();
      if (kind.equals("view") || kind.equals("protection")) {
        found.uncertain(local);
        continue;
      }
      var owner = element(declaration.path(), block);
      if (owner.isEmpty()) {
        // As in binding, an unresolved type can hide a second declaration of this name.
        if (!kernelKinds(declaration.path()).contains(kind)) found.uncertain(local);
        continue;
      }
      found.element(local, owner.orElseThrow(), kind);
      for (var word : localNames(declaration.path(), block)) {
        if (word.names().use() == EditorResult.NameUse.DEFINES) {
          found.define(word.names().scope(), word.text());
        }
      }
    }
    result
        .metadata()
        .ifPresent(metadata ->
            metadata
                .kitNames()
                .forEach((scope, words) -> words.forEach(word -> found.define(scope, word))));
    names = found;
    return found;
  }

  /// Match the prefix against local spellings only after ordering all permitted elements.
  void offerElements(
      String path,
      Block block,
      String field,
      EditorResult.NameRule rule,
      String prefix,
      Map<String, EditorQuery.Completion> items) {
    String local =
        prefix.startsWith(elementPrefix()) ? prefix.substring(elementPrefix().length()) : prefix;
    if (local.contains(".")) return;
    for (String name : elementTargets(path, block, field, rule)) {
      add(items, local, name, EditorQuery.CompletionKind.ELEMENT, names().kind(name));
    }
  }

  /// A library's template can refer only to elements in that library.
  List<String> elementTargets(String path, Block block, String field, EditorResult.NameRule rule) {
    var targets = names().targets(rule, block.kind().spelling(), field);
    if (scoped(block) && library(path).isPresent()) {
      var visibleNames = new LinkedHashSet<String>();
      for (var declaration : elementHeaders()) {
        if (visible(path, declaration.path())) visibleNames.add(designName(declaration.block()));
      }
      targets = targets.stream().filter(visibleNames::contains).toList();
    }
    if (scoped(block) && !rule.requiresTarget()) {
      targets = targets.stream().sorted(CodePointOrder.INSTANCE).toList();
    }
    return targets;
  }

  /// Offers, inside a record of a member of type `RECORDS`, the fields the record does not hold
  /// yet, or the words of a field of type `CHOICE`, `ELEMENT` or `NAME` at the cursor. A cursor
  /// anywhere else in the value, such as between two records or inside a box field, offers nothing.
  private void recordCompletion(
      Block block,
      Document document,
      Member member,
      int offset,
      List<EditorResult.Field> declared,
      EditorResult.MemberPresentation facts,
      List<LocalNameQueries.Written> element,
      Map<String, EditorQuery.Completion> items) {
    List<Token> before = member.value().stream().filter(token -> token.start() < offset).toList();

    int start = openRecord(before);
    if (start < 0) return;
    Optional<String> active = activeField(before, start, offset);
    if (active.isPresent()) {
      String field = active.get();
      declared.stream()
          .filter(candidate -> candidate.name().equals(field))
          .forEach(candidate -> {
            if (candidate.type().equals("ELEMENT")) {
              offerElements(
                  document.source().path(),
                  block,
                  field,
                  candidate.rule(),
                  valuePrefix(document, offset),
                  items);
            }
            offerChoices(items, candidate.choices(), facts.field(field));
            candidate
                .names()
                .ifPresent(
                    names -> offerNames(names, element, valuePrefix(document, offset), items));
          });
      return;
    }

    String prefix = prefix(document, offset, Tokens.Kind.NAME);
    Set<String> held = assignedFields(member.value(), start);
    declared.stream()
        .filter(
            candidate -> !held.contains(candidate.name()) && candidate.name().startsWith(prefix))
        .forEach(candidate -> {
          var field = facts.field(candidate.name());
          var offered =
              new WritableField(
                  candidate.name(),
                  candidate.type(),
                  !candidate.optional(),
                  field,
                  field.text("description"));
          items.put(candidate.name(), offered.completion());
        });
  }

  /// Returns the brace just inside the list, or -1 between rows or inside a nested value.
  private static int openRecord(List<Token> before) {
    // The record the cursor is in is the innermost open brace, when the list is the only thing
    // open around it.
    var open = new ArrayList<Integer>();
    for (int i = 0; i < before.size(); i++) {
      String text = before.get(i).spelling();
      if (text.equals("{") || text.equals("[")) open.add(i);
      if ((text.equals("}") || text.equals("]")) && !open.isEmpty()) open.removeLast();
    }
    if (open.size() != 2 || !before.get(open.getLast()).spelling().equals("{")) return -1;
    return open.getLast();
  }

  /// Count assignments at this depth up to the closing brace, including those after the cursor.
  static Set<String> assignedFields(List<Token> tokens, int start) {
    var held = new TreeSet<String>(CodePointOrder.INSTANCE);
    int depth = 0;
    for (int i = start + 1; i < tokens.size(); i++) {
      String text = tokens.get(i).spelling();
      if (text.equals("{") || text.equals("[")) depth++;
      if (text.equals("}") || text.equals("]")) depth--;
      if (depth < 0) break;
      if (depth == 0
          && tokens.get(i).kind() == Tokens.Kind.NAME
          && i + 1 < tokens.size()
          && tokens.get(i + 1).spelling().equals("=")) {
        held.add(text);
      }
    }

    return held;
  }

  /// A partial word or quoted string after an equals sign still belongs to the same field.
  static Optional<String> activeField(List<Token> before, int start, int offset) {
    int last = before.size() - 1;
    boolean partial =
        before.get(last).kind() == Tokens.Kind.STRING
            || (before.get(last).kind() == Tokens.Kind.NAME
                && last > 0
                && before.get(last - 1).spelling().equals("="));
    if (last > start && partial && before.get(last).end() >= offset) {
      last--;
    }
    boolean inValue =
        last - 1 > start
            && before.get(last).spelling().equals("=")
            && before.get(last - 1).kind() == Tokens.Kind.NAME;
    return inValue ? Optional.of(before.get(last - 1).spelling()) : Optional.empty();
  }

  /// Whether the cursor is at the first name of a new top-level header.
  static boolean header(Document document, int offset) {
    int previous =
        document.blocks().stream()
            .filter(Block::complete)
            .filter(block -> block.end() <= offset)
            .mapToInt(Block::end)
            .max()
            .orElse(0);
    List<Token> since =
        document.tokens().stream()
            .filter(token ->
                token.kind() != Tokens.Kind.COMMENT
                    && token.start() >= previous
                    && token.start() < offset)
            .toList();
    return since.isEmpty()
        || (since.size() == 1
            && since.getFirst().kind() == Tokens.Kind.NAME
            && offset <= since.getFirst().end());
  }

  /// The end of an empty value, before the next recovered member or the block end.
  private static int nextMemberOrEnd(Block block, int index) {
    if (index + 1 < block.members().size()) return block.members().get(index + 1).name().start();
    return block.complete() ? block.end() - 1 : block.end();
  }

  /// Adds one matching completion, retaining the first occurrence of a label.
  static void add(
      Map<String, EditorQuery.Completion> items,
      String prefix,
      String label,
      EditorQuery.CompletionKind kind,
      String detail) {
    if (label.startsWith(prefix))
      items.putIfAbsent(label, new EditorQuery.Completion(label, kind, detail));
  }

  /// The characters of the word or the string the cursor is in that stand before it, and none when
  /// nothing is written yet at the cursor.
  static String valuePrefix(Document document, int offset) {
    String word = prefix(document, offset, Tokens.Kind.NAME);
    return word.isEmpty() ? prefix(document, offset, Tokens.Kind.STRING) : word;
  }

  /// Reads the part of a token before the cursor, excluding a string's opening quote.
  static String prefix(Document document, int offset, Tokens.Kind kind) {
    return document.tokens().stream()
        .filter(token -> token.kind() == kind && token.start() <= offset && offset <= token.end())
        .findFirst()
        .map(token -> {
          int count =
              Math.min(
                  offset - token.start(),
                  token.spelling().codePointCount(0, token.spelling().length()));
          String text =
              token.spelling().substring(0, token.spelling().offsetByCodePoints(0, count));
          return kind == Tokens.Kind.STRING && text.startsWith("\"") ? text.substring(1) : text;
        })
        .orElse("");
  }

  /// Names visible in this element or definition, with the source of each written token.
  List<LocalNameQueries.Written> localNames(String path, Block block) {
    var kind = registered(path, block);
    var schema =
        kind.isEmpty() ? nestedSchema(path, block) : Optional.<NestedQueries.Schema>empty();
    if (kind.isEmpty() && schema.isEmpty()) return List.of();
    var values = new TemplateValues(this);
    var names =
        LocalNameQueries.written(
            templates,
            values,
            path,
            kind.orElseGet(() -> schema.orElseThrow().kind()),
            block,
            schema.map(NestedQueries.Schema::word).orElse(null));
    names.addAll(values.localNames(path, block));
    names.sort(Comparator.comparingInt(name -> name.word().start()));
    return names;
  }

  /// The word at a code point offset that a rename would change, when rename is offered there.
  public Optional<EditorQuery.Range> prepareRename(String path, int offset) {
    if (unrenamable(path).isPresent()) return Optional.empty();
    return LocalNameQueries.selected(this, path, offset).flatMap(LocalNameQueries::renamable);
  }

  /// Renames the name local to an element at a code point offset.
  public EditorQuery.Rename rename(String path, int offset, String name) {
    Optional<String> blocked = unrenamable(path);
    if (blocked.isPresent()) return new EditorQuery.Rename.Refused(blocked.orElseThrow());

    Optional<LocalNameQueries.Selected> local = LocalNameQueries.selected(this, path, offset);
    if (local.isPresent()) return LocalNameQueries.rename(local.orElseThrow(), name);

    boolean header =
        elementHeaders().stream()
            .filter(element -> element.path().equals(path))
            .map(element -> element.block().name())
            .anyMatch(token -> token.start() <= offset && offset < token.end());
    return new EditorQuery.Rename.Refused(
        header
            ? "A renamed element is a new element, so an element cannot be renamed."
            : "Only a name that is local to an element can be renamed.");
  }

  /// Whether a path relative to the site is a file of a locked library, which no editor request may
  /// change: the library's lock entry holds the digest of its files. The path alone says so, so the
  /// answer is the same when no compile has loaded the library.
  public static boolean isLibraryFile(String path) {
    return path.startsWith(".ae-world/libraries/") || path.startsWith(".ae/libraries/");
  }

  /// Why no name of a file can be renamed, in one sentence. A locked library's files cannot be
  /// changed, and the values of a name cannot all be found in a file that does not parse, which the
  /// queries otherwise read as far as they can.
  private Optional<String> unrenamable(String path) {
    EditorResult.Source source = result.sources().get(path);
    if (source == null) return Optional.empty();
    if (isLibraryFile(path)) {
      return Optional.of("A file of a locked library cannot be changed, so rename is not offered.");
    }
    boolean parses =
        Utf8.decode(path, source.bytes()) instanceof Utf8.Decoded.Valid valid
            && Parser.parse(valid.source()) instanceof Parser.Result.Matched;
    return parses
        ? Optional.empty()
        : Optional.of("This file does not parse, so not every value of the name can be found.");
  }

  /// Returns the unique declaration for a typed element reference, or the definition of a local
  /// name.
  public List<EditorQuery.Range> definition(String path, int offset) {
    if (result.kits().containsKey(path)) return new KitQueries(this, path).definition(offset);
    var template = templates.definition(path, offset);
    if (template.isPresent()) return template.orElseThrow();
    Optional<LocalNameQueries.Selected> local = LocalNameQueries.selected(this, path, offset);
    if (local.isPresent()) return LocalNameQueries.definition(local.orElseThrow());
    Optional<Declaration> declaration = selected(path, offset, EditorQuery.Declaration.OMIT);
    return declaration
        .map(value -> List.of(range(value.path(), value.block().start(), value.block().end())))
        .orElseGet(() -> namedKit(path, offset));
  }

  /// The start of the kit that the string of a raw data member at an offset names, when the compile
  /// read a file there.
  private List<EditorQuery.Range> namedKit(String path, int offset) {
    Document document = documents.get(path);
    if (document == null) return List.of();
    return document.blocks().stream()
        .flatMap(block -> {
          Map<String, String> fields = members(path, block);
          return block.members().stream()
              .filter(member -> "DATA_FILE".equals(fields.get(member.name().spelling())))
              .filter(member -> member.value().size() == 1)
              .map(member -> member.value().getFirst());
        })
        .filter(token -> token.start() <= offset && offset < token.end())
        .filter(EditorQueries::completeString)
        .map(EditorQueries::string)
        .filter(Formatter::isKit)
        .flatMap(written -> namedFile(path, written).stream())
        .filter(this::captured)
        .map(file -> range(file, 0, 0))
        .toList();
  }

  /// The file that the string of a data member names, relative to the site: a locked library's by
  /// the library's id, and otherwise one under the `data/` of the site or library whose design file
  /// holds the member. Empty for an id the lock does not name.
  Optional<String> namedFile(String design, String written) {
    Optional<LibraryPath> named = LibraryPath.read(written);
    if (named.isPresent()) {
      LibraryPath library = named.orElseThrow();
      return result
          .metadata()
          .map(metadata -> metadata.libraryIds().get(library.library()))
          .flatMap(library::file);
    }
    return Optional.of(dataDirectory(design) + written);
  }

  /// The owner of a design file determines where a relative data member begins.
  String dataDirectory(String design) {
    String owner =
        library(design)
            .map(directory -> directory + "/")
            .orElse(assembly.isEmpty() ? "" : assembly + "/");
    return owner + "data/";
  }

  /// Whether the compile captured a data file at a path.
  boolean captured(String file) {
    return result.inputs().orElse(List.of()).stream()
        .anyMatch(input ->
            input.kind().equals("data") && input.digest().isPresent() && input.path().equals(file));
  }

  /// Returns all typed references to the selected unambiguous declaration, or every value of the
  /// selected local name within its element.
  public List<EditorQuery.Range> references(
      String path, int offset, EditorQuery.Declaration include) {
    if (result.kits().containsKey(path)) {
      return new KitQueries(this, path).references(offset, include);
    }
    var template = templates.references(path, offset, include);
    if (template.isPresent()) return template.orElseThrow();
    Optional<LocalNameQueries.Selected> local = LocalNameQueries.selected(this, path, offset);
    if (local.isPresent()) return LocalNameQueries.references(local.orElseThrow(), include);
    Optional<Declaration> selected = selected(path, offset, EditorQuery.Declaration.INCLUDE);
    if (selected.isEmpty()) return List.of();

    Declaration declaration = selected.orElseThrow();
    String name = identity(declaration.block().instanceName());
    var locations = new ArrayList<EditorQuery.Range>();
    if (include == EditorQuery.Declaration.INCLUDE) {
      Token token = declaration.block().name();
      locations.add(range(declaration.path(), token.start(), token.end()));
    }

    var values = new TemplateValues(this);
    documents.forEach((file, document) ->
        document
            .blocks()
            .forEach(block -> {
              if (scoped(block) && !visible(file, declaration.path())) return;
              elementNames(file, block, values).stream()
                  .filter(
                      token -> named(token).map(this::identity).filter(name::equals).isPresent())
                  .forEach(token -> locations.add(range(file, token.start(), token.end())));
            }));
    return locations.stream()
        .distinct()
        .sorted(
            Comparator.comparing(EditorQuery.Range::path, CodePointOrder.INSTANCE)
                .thenComparingInt(EditorQuery.Range::start))
        .toList();
  }

  /// Collect element references written as arguments, defaults or ordinary members.
  private List<Token> elementNames(String path, Block block, TemplateValues values) {
    var names = new ArrayList<>(values.elementNames(path, block));
    Map<String, String> fields = members(path, block);
    for (var member : block.members()) {
      names.addAll(elementNames(fields.getOrDefault(member.name().spelling(), ""), member));
    }
    if (block.hasRows()) {
      for (var child : block.children()) {
        if (!child.header().row()) continue;
        for (var member : child.members()) {
          names.addAll(elementNames(fields.getOrDefault(member.name().spelling(), ""), member));
        }
      }
    }
    return names;
  }

  /// A declaration and the document that contains it.
  record Declaration(String path, Block block) {}

  private static boolean scoped(Block block) {
    return block.header().definition() || block.header().call().isPresent();
  }

  /// Lists complete declarations from all captured files.
  private List<Declaration> declarations() {
    return elementHeaders().stream().filter(value -> value.block().complete()).toList();
  }

  /// Lists recovered element headers, including a block still being written.
  List<Declaration> elementHeaders() {
    return designHeaders().stream()
        .filter(header -> element(header.path(), header.block()).isPresent())
        .toList();
  }

  /// Views and protections share the declaration namespace without supplying element targets.
  private List<Declaration> designHeaders() {
    var libraries =
        result.metadata().map(metadata -> metadata.libraries().keySet()).orElse(Set.of());
    return documents.entrySet().stream()
        .filter(entry -> Language.editorDesign(assembly, libraries, entry.getKey()))
        .flatMap(entry ->
            entry.getValue().blocks().stream()
                .flatMap(block -> block.instances().stream())
                .filter(block -> !designName(block).contains("."))
                .map(block -> new Declaration(entry.getKey(), block)))
        .toList();
  }

  /// Resolves a typed reference or, when requested, a declaration name without guessing duplicates.
  private Optional<Declaration> selected(
      String path, int offset, EditorQuery.Declaration allowDeclaration) {
    Document document = documents.get(path);
    if (document == null) return Optional.empty();
    Optional<Token> selected = tokenAt(document, offset);
    if (selected.isEmpty()) return Optional.empty();

    Token token = selected.orElseThrow();
    var enclosing =
        EditorSyntax.firstPassing(document.blocks(), block -> offset < block.end())
            .filter(block -> block.start() <= offset);
    if (enclosing.isEmpty()) return Optional.empty();
    var block = enclosing.orElseThrow().at(offset);
    boolean declaration =
        allowDeclaration == EditorQuery.Declaration.INCLUDE
            && block.name().equals(token)
            && !block.hasRows()
            && element(path, block).isPresent();
    if (!declaration && !elementNames(path, block, new TemplateValues(this)).contains(token))
      return Optional.empty();
    var name = named(token);
    if (name.isEmpty()) return Optional.empty();
    String target = identity(declaration ? block.instanceName() : name.orElseThrow());
    List<Declaration> matches =
        declarations().stream()
            .filter(value -> declaration || !scoped(block) || visible(path, value.path()))
            .filter(value -> identity(value.block().instanceName()).equals(target))
            .toList();
    return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
  }

  /// Returns a finding's explanation, or what the block type, member, value or element at a
  /// code-point offset is.
  public Optional<EditorQuery.Hover> hover(String path, int offset) {
    if (result.kits().containsKey(path)) return new KitQueries(this, path).hover(offset);
    return new HoverDocs(this).at(path, offset);
  }

  /// Finds a finding's code-point offset in its source.
  static int offset(Document document, Place.Position position) {
    return document.source().offset(position.line(), position.column());
  }

  /// The token holding an offset, or none between tokens and past the last.
  static Optional<Token> tokenAt(Document document, int offset) {
    return EditorSyntax.firstPassing(document.tokens(), token -> offset < token.end())
        .filter(token -> token.start() <= offset);
  }

  private static EditorQuery.Range range(String path, int start, int end) {
    return new EditorQuery.Range(path, start, end);
  }

  /// The visible owner of an unambiguous kind.
  Optional<String> component(String path, String kind) {
    if (kernelKinds(path).contains(kind)) return Optional.of("kernel");
    if (header(path)) return Optional.empty();
    List<String> used = used(path);
    List<String> components =
        result.metadata().stream()
            .flatMap(metadata -> metadata.kinds().stream())
            .filter(registered ->
                registered.name().equals(kind) && used.contains(registered.component()))
            .map(EditorResult.Kind::component)
            .distinct()
            .toList();
    return components.size() == 1 ? Optional.of(components.getFirst()) : Optional.empty();
  }

  /// The declared members of an unambiguous block kind, or of the group a `settings` block is named
  /// for.
  Map<String, String> members(String path, Block block) {
    String kind = block.kind().spelling();
    if (kernelKinds(path).contains(kind)) {
      return group(path, block)
          .map(EditorResult.Group::members)
          .orElseGet(() -> Binder.editorMembers(kind));
    }
    var registered = registered(path, block);
    if (registered.isPresent()) return registered.orElseThrow().editableMembers();
    var fields = new LinkedHashMap<String, String>();
    nestedSchema(path, block)
        .ifPresent(
            schema -> schema.fields().forEach(field -> fields.put(field.name(), field.type())));
    return fields;
  }

  /// A row template is declared at the top level but uses the visible parent kind's record fields.
  Optional<NestedQueries.Schema> nestedSchema(String path, Block block) {
    if (!block.header().definition()) return Optional.empty();
    var components = used(path);
    var matches =
        result.metadata().stream()
            .flatMap(metadata -> metadata.kinds().stream())
            .filter(kind -> components.contains(kind.component()))
            .flatMap(kind ->
                kind.nestedBlocks().stream()
                    .filter(word -> word.word().text().equals(block.kind().spelling()))
                    .map(word -> new NestedQueries.Schema(kind, block, word)))
            .toList();
    return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
  }

  /// The words of each member of type `CHOICE` of an unambiguous extension kind or of a group, in
  /// the order they are declared.
  Map<String, List<String>> choices(String path, Block block) {
    return registered(path, block)
        .map(EditorResult.Kind::choices)
        .or(() -> group(path, block).map(EditorResult.Group::choices))
        .orElse(Map.of());
  }

  /// The fields of each member of type `RECORDS` of an unambiguous extension kind or of a group, in
  /// the order they are declared.
  Map<String, List<EditorResult.Field>> recordFields(String path, Block block) {
    return registered(path, block)
        .map(EditorResult.Kind::fields)
        .or(() -> group(path, block).map(EditorResult.Group::fields))
        .orElse(Map.of());
  }

  /// The members of an unambiguous block kind or of a group that a block may leave out.
  Set<String> optional(String path, Block block) {
    String kind = block.kind().spelling();
    if (kernelKinds(path).contains(kind)) {
      return group(path, block)
          .map(EditorResult.Group::optional)
          .orElseGet(() -> Binder.editorOptionalMembers(kind));
    }
    return registered(path, block).map(EditorResult.Kind::optional).orElse(Set.of());
  }

  /// The groups of settings that the components a file uses declared, in code point order of the
  /// ids of the components, so that the first of a name is the one with the first id.
  List<EditorResult.Group> groups(String path) {
    List<String> used = used(path);
    return result.metadata().stream()
        .flatMap(metadata -> metadata.groups().stream())
        .filter(group -> used.contains(group.component()))
        .sorted(Comparator.comparing(EditorResult.Group::component, CodePointOrder.INSTANCE))
        .toList();
  }

  /// The group a `settings` block is named for, when exactly one component the file uses declared a
  /// group of that name.
  Optional<EditorResult.Group> group(String path, Block block) {
    if (!block.kind().spelling().equals(BuiltIn.SETTINGS.type())) return Optional.empty();
    List<EditorResult.Group> declared =
        groups(path).stream()
            .filter(group -> group.name().equals(block.name().spelling()))
            .toList();
    return declared.size() == 1 ? Optional.of(declared.getFirst()) : Optional.empty();
  }

  /// The extension kind a block is of, when exactly one component the file uses registers it.
  Optional<EditorResult.Kind> registered(String path, Block block) {
    String kind = block.kind().spelling();
    Optional<String> owner = component(path, kind);
    if (owner.isEmpty()) return Optional.empty();
    return result.metadata().stream()
        .flatMap(metadata -> metadata.kinds().stream())
        .filter(registered ->
            registered.name().equals(kind) && registered.component().equals(owner.orElseThrow()))
        .findFirst();
  }

  /// Only cells and extension blocks are named elements.
  Optional<String> element(String path, Block block) {
    if (block.header().definition()) return Optional.empty();
    return component(path, block.kind().spelling())
        .filter(owner -> !owner.equals("kernel") || block.kind().spelling().equals("cells"));
  }

  /// The directory of the library a file is in, or empty for one of the site's own files.
  Optional<String> library(String path) {
    return result.metadata().stream()
        .flatMap(metadata -> metadata.libraries().keySet().stream())
        .filter(directory -> path.startsWith(directory + "/"))
        .findFirst();
  }

  /// The components visible to a file, including a library's own uses.
  List<String> used(String path) {
    return result.metadata().stream()
        .flatMap(metadata -> metadata.libraries().entrySet().stream())
        .filter(entry -> path.startsWith(entry.getKey() + "/"))
        .map(Map.Entry::getValue)
        .findFirst()
        .orElse(siteUses);
  }

  /// Reads complete uses lists from the first site block.
  private static List<String> uses(Document document) {
    return document.blocks().stream()
        .filter(block ->
            block.kind().spelling().equals("site") || block.kind().spelling().equals("world"))
        .findFirst()
        .stream()
        .flatMap(block -> block.members().stream())
        .filter(member -> member.name().spelling().equals("uses"))
        .filter(member -> stringList(member.value()))
        .flatMap(member -> member.value().stream())
        .filter(EditorQueries::completeString)
        .map(EditorQueries::string)
        .toList();
  }

  /// A uses value is a complete list of strings separated by commas.
  private static boolean stringList(List<Token> tokens) {
    if (tokens.size() < 2
        || !tokens.getFirst().spelling().equals("[")
        || !tokens.getLast().spelling().equals("]")) return false;
    for (int i = 1; i < tokens.size() - 1; i++) {
      if (i % 2 == 1 ? !completeString(tokens.get(i)) : !tokens.get(i).spelling().equals(","))
        return false;
    }
    return tokens.size() % 2 == 1 || tokens.size() == 2;
  }

  /// A string ends only at an unescaped closing quote.
  static boolean completeString(Token token) {
    String text = token.spelling();
    if (token.kind() != Tokens.Kind.STRING || text.length() < 2 || !text.endsWith("\""))
      return false;
    int slashes = 0;
    for (int i = text.length() - 2; i >= 0 && text.charAt(i) == '\\'; i--) slashes++;
    return slashes % 2 == 0;
  }

  /// Decodes the two escapes the language permits in a complete string.
  static String string(Token token) {
    String text = token.spelling();
    var value = new StringBuilder();
    for (int i = 1; i < text.length() - 1; i++) {
      char c = text.charAt(i);
      if (c == '\\' && i + 1 < text.length() - 1) c = text.charAt(++i);
      value.append(c);
    }
    return value.toString();
  }
}
