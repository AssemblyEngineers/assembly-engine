package org.assemblyengine.engine.language;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.SourceChain;
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.language.syntax.BlockEdit;
import org.assemblyengine.engine.language.syntax.Canonical;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.Syntax;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Utf8;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.solve.DesignRewrite;
import org.jspecify.annotations.Nullable;

/// Prints the changes a solve or a survey proposes into the captured design files. A block that
/// exists is rewritten where it stands and a new one goes to the end of its file, so the text that
/// no change names stays as it was. A survey only adds elements.
public final class DesignPrinter {
  private static final String PROTECTION = "protection";
  private static final String BOX = "box";
  private static final String ALLOWS = "allows";

  // The blocks whose names are not held apart from the others.
  private static final Set<String> UNNAMED = Set.of("settings", "owns", "downgrade");

  private static final String NOT_UNICODE = "a text is not valid Unicode";

  private final Path site;
  private final @Nullable WorldView layout;
  private final DesignRewrite.Request request;
  private final List<String> libraries;
  private final List<EditorResult.Input> inputs;
  private final Map<String, Found> named = new LinkedHashMap<>();
  private final Map<String, List<Span>> spans = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<String, List<String>> appended = new TreeMap<>(CodePointOrder.INSTANCE);

  /// A named block and the file it is in.
  private record Found(Parsed file, Syntax.Block block) {
    String path() {
      return file.source().path();
    }
  }

  /// The code points of a block and the text that takes their place, which is empty to delete it.
  private record Span(int start, int end, String text) {}

  /// Indexes the captured blocks by name. A captured design that the site bound has no file that
  /// fails to parse, so such a file holds no block that a change could be of.
  private DesignPrinter(Path site, DesignRewrite.Request request, @Nullable WorldView layout) {
    this.site = site;
    this.layout = layout;
    this.request = request;
    this.libraries = List.copyOf(request.metadata().libraries().keySet());
    this.inputs = inputs(request, layout);
    named.putAll(index(request.sources(), layout, libraries));
  }

  /// The captured inputs, with the data files that a survey proposes, so that a value of a new
  /// element can name one.
  private static List<EditorResult.Input> inputs(
      DesignRewrite.Request request, @Nullable WorldView layout) {
    String prefix = layout == null ? "" : layout.assembly() + "/";
    var inputs = localInputs(request.inputs(), prefix);
    if (!(request.origin() instanceof DesignRewrite.Origin.Surveyed survey)) {
      return inputs;
    }
    for (var file : survey.data()) {
      var digest = Fingerprint.of(file.bytes().bytes()).digits();
      inputs.add(new EditorResult.Input("data", "data/" + file.path(), Optional.of(digest)));
    }
    return inputs;
  }

  /// Both printing a proposal and digesting it must resolve data references in assembly scope.
  public static List<EditorResult.Input> localInputs(
      List<EditorResult.Input> captured, String prefix) {
    var inputs = new ArrayList<EditorResult.Input>();
    for (var input : captured) {
      String path = input.path();
      if (path.startsWith(prefix + "data/")) {
        inputs.add(
            new EditorResult.Input(input.kind(), path.substring(prefix.length()), input.digest()));
      } else {
        inputs.add(input);
      }
    }
    return inputs;
  }

  /// What a refusal calls what proposes the changes.
  private String proposer() {
    return switch (request.origin()) {
      case DesignRewrite.Origin.Solved _ -> "solver";
      case DesignRewrite.Origin.Surveyed _ -> "survey";
    };
  }

  /// The element being solved. A survey proposes no change that has one.
  private EditorResult.Element solved() {
    return ((DesignRewrite.Origin.Solved) request.origin()).element();
  }

  /// The name of the element being solved, which a change to it is labeled with.
  private String subject() {
    return switch (request.origin()) {
      case DesignRewrite.Origin.Solved solve -> solve.element().name();
      case DesignRewrite.Origin.Surveyed _ -> "";
    };
  }

  /// The design file for a new block that names none.
  private String defaultFile() {
    return switch (request.origin()) {
      case DesignRewrite.Origin.Solved solve -> solve.element().start().path();
      case DesignRewrite.Origin.Surveyed survey -> survey.file();
    };
  }

  /// Index the selected assembly and the locked libraries it binds. A library cannot shadow a local
  /// declaration, even when its path sorts later.
  private static Map<String, Found> index(
      Map<String, EditorResult.Source> sources,
      @Nullable WorldView layout,
      List<String> libraries) {
    var found = new LinkedHashMap<String, Found>();
    var paths = new TreeSet<String>(CodePointOrder.INSTANCE);
    paths.addAll(sources.keySet());
    for (String path : paths) {
      if (layout != null && !Language.worldFile(layout, libraries, path)) continue;
      var bytes = Objects.requireNonNull(sources.get(path)).bytes();
      boolean world = layout != null || sources.containsKey("world.ae");
      if (world ? isWorldHeader(path) : path.equals(Language.SITE_FILE)) continue;
      var read = SourceReader.readDesign(path, bytes);
      if (!(read instanceof Outcome.Done<Parsed> done)) continue;
      for (Syntax.Block block : done.value().blocks()) {
        if (block.declaration().isPresent() || !UNNAMED.contains(block.type().text())) {
          String written = block.name().text();
          var name = world ? localName(path, written, layout) : Optional.of(written);
          if (name.isEmpty()) continue;
          var entry = new Found(done.value(), block);
          if (layout != null && !path.startsWith(layout.assembly() + "/")) {
            found.putIfAbsent(name.orElseThrow(), entry);
          } else {
            found.put(name.orElseThrow(), entry);
          }
        }
      }
    }
    return found;
  }

  private static boolean isWorldHeader(String path) {
    return path.equals("world.ae")
        || (path.endsWith("/assembly.ae") && path.indexOf('/') == path.lastIndexOf('/'));
  }

  /// A qualified declaration can reserve a name only in the assembly that contains its file.
  private static Optional<String> localName(String path, String name, @Nullable WorldView layout) {
    if (!name.contains(".")) return Optional.of(name);
    if (layout != null) {
      return name.startsWith(layout.assembly() + ".")
          ? Optional.of(layout.scope().local(name))
          : Optional.empty();
    }
    int slash = path.indexOf('/');
    if (slash < 0 || !name.startsWith(path.substring(0, slash) + ".")) return Optional.empty();
    return Optional.of(ElementScope.of(path.substring(0, slash)).local(name));
  }

  /// The names that the named blocks of the captured design files hold, which no new block takes.
  public static Set<String> names(Map<String, EditorResult.Source> sources) {
    return names(sources, null);
  }

  /// Include local names of already bound qualified declarations in the reservation namespace.
  public static Set<String> names(
      Map<String, EditorResult.Source> sources, @Nullable WorldView layout) {
    return names(sources, layout, List.of());
  }

  /// Reservations use the same locked declarations as the printer.
  public static Set<String> names(
      Map<String, EditorResult.Source> sources,
      @Nullable WorldView layout,
      List<String> libraries) {
    return Collections.unmodifiableSet(index(sources, layout, libraries).keySet());
  }

  /// The binding also owns names with no top-level spelling, such as generated nested paths.
  public static Set<String> names(
      Map<String, EditorResult.Source> sources,
      @Nullable WorldView layout,
      List<String> libraries,
      ExpansionIndex expansion) {
    var names = new TreeSet<>(CodePointOrder.INSTANCE);
    names.addAll(names(sources, layout, libraries));
    names.addAll(expansion.generated().keySet());
    return Collections.unmodifiableSet(names);
  }

  /// A retained tool binding carries the same paths by member. Only inferred names from generated
  /// rows reserve paths, including when an ordinary parent contains a nested instance.
  public static Set<String> reservations(
      Set<String> written, EditorResult.Metadata metadata, List<EditorResult.Element> elements) {
    var names = new TreeSet<>(CodePointOrder.INSTANCE);
    names.addAll(written);
    names.addAll(generated(metadata, elements).keySet());
    return Collections.unmodifiableSet(names);
  }

  /// Recover only names with written origins, using the declaration of the inferred name field.
  private static Map<String, SourceChain> generated(
      EditorResult.Metadata metadata, List<EditorResult.Element> elements) {
    var names = new LinkedHashMap<String, SourceChain>();
    for (var element : elements) {
      if (element.origin().isEmpty()) continue;
      var chain = element.origin().orElseThrow();
      if (ExpansionIndex.generated(chain)) {
        String name = element.name();
        names.put(name.substring(name.indexOf('.') + 1), chain);
      }
      for (var kind : metadata.kinds()) {
        if (!kind.component().equals(element.component()) || !kind.name().equals(element.kind()))
          continue;
        for (var nested : kind.nestedBlocks()) {
          var value = element.members().get(nested.member().text());
          if (value != null) reserveRows(names, value, nested.nameField().text());
        }
      }
    }
    return names;
  }

  /// Reserve each generated row name at its first occurrence so a new block cannot claim it.
  private static void reserveRows(
      Map<String, SourceChain> names, EditorResult.Value member, String field) {
    if (member.rowSources().isEmpty()) return;
    if (!(member.value() instanceof JsonArray rows)) return;
    for (int index = 0; index < rows.elements().size(); index++) {
      var chain = member.origins().get("[" + index + "]");
      if (chain != null
          && ExpansionIndex.generated(chain)
          && rows.elements().get(index) instanceof JsonObject row
          && row.members().get(field) instanceof JsonString name) {
        names.putIfAbsent(name.value(), chain);
      }
    }
  }

  /// Check the whole captured namespace before a scratch tool opens. Definitions and kernel blocks
  /// can reserve a name without contributing an editor element.
  public static Optional<MemberEdit.Template> refusedName(
      Map<String, EditorResult.Source> sources,
      @Nullable WorldView layout,
      EditorResult.Metadata metadata,
      List<EditorResult.Element> elements,
      String name) {
    var chain = generated(metadata, elements).get(name);
    if (chain != null)
      return Optional.of(new MemberEdit.Template(TemplateWrites.reason(name, chain)));
    var held = index(sources, layout, List.copyOf(metadata.libraries().keySet())).get(name);
    return held == null ? Optional.empty() : TemplateWrites.refusal(held.file(), held.block());
  }

  /// Why a new block cannot go to a file, or nothing. A file that the capture has takes it, unless
  /// it is `site.ae` or a library's, and any other file has to be one to create.
  ///
  /// @param libraries the roots of the site's locked libraries
  /// @param captured the captured design files
  /// @param others the files that a new one must not collide with
  public static String refusedFile(
      Path site,
      Collection<String> libraries,
      Set<String> captured,
      Collection<String> others,
      String file)
      throws EngineIoException {
    if (captured.contains("world.ae")) {
      try {
        return refusedFile(OpenedWorld.readCapture(site, captured), captured, others, file);
      } catch (java.io.IOException failure) {
        throw new EngineIoException("world.ae", "opening the captured world", failure);
      }
    }
    boolean held =
        captured.contains(file)
            && !file.equals(Language.SITE_FILE)
            && libraries.stream().noneMatch(library -> file.startsWith(library + "/"));
    return held ? "" : SiteDirectory.refusedCreation(site, List.copyOf(libraries), others, file);
  }

  /// The files the changes rewrite, or the first change that cannot be made and why. Each change is
  /// judged against the captured design, since no two changes are of one block.
  public static DesignRewrite print(Path site, DesignRewrite.Request request)
      throws EngineIoException {
    return print(site, request, null);
  }

  /// Print in the assembly's namespace and keep the original visible paths and source positions.
  public static DesignRewrite print(
      Path site, DesignRewrite.Request request, @Nullable WorldView layout)
      throws EngineIoException {
    return print(site, request, layout, Map.of());
  }

  /// Validate all targets against the same capture before any proposal enters nested editing.
  public static DesignRewrite print(
      Path site,
      DesignRewrite.Request request,
      @Nullable WorldView layout,
      Map<String, SourceChain> generated)
      throws EngineIoException {
    var printer = new DesignPrinter(site, request, layout);
    for (DesignChange change : request.changes()) {
      String refusal = printer.templateRefusal(change, generated);
      if (!refusal.isEmpty()) {
        return new DesignRewrite.Refused(change.label(printer.subject()) + ": " + refusal);
      }
    }
    for (DesignChange change : request.changes()) {
      String refusal = printer.apply(change);
      if (!refusal.isEmpty()) {
        return new DesignRewrite.Refused(change.label(printer.subject()) + ": " + refusal);
      }
    }
    return printer.written();
  }

  /// A generated path has no top-level block. A written owner can also contain a nested instance,
  /// so check the enclosing list even when the capture cannot be bound.
  private String templateRefusal(DesignChange change, Map<String, SourceChain> generated) {
    String name = change.block(subject());
    var view = layout;
    if (view != null && name.startsWith(view.assembly() + ".")) {
      name = view.scope().local(name);
    }
    var chain = generated.get(name);
    if (chain != null) return TemplateWrites.reason(name, chain);
    // A retained solve can supply its own written origin without a fresh expansion index.
    if (change instanceof DesignChange.Members
        && request.origin() instanceof DesignRewrite.Origin.Solved solve) {
      var origin = solve.element().origin().filter(ExpansionIndex::generated);
      if (origin.isPresent()) return TemplateWrites.reason(name, origin.orElseThrow());
    }
    var held = named.get(name);
    if (held == null) return "";
    return TemplateWrites.refusal(held.file(), held.block())
        .map(MemberEdit.Template::reason)
        .orElse("");
  }

  /// The member texts that the digest of an element covers once member values are written in its
  /// block, or empty when the block cannot be written with them.
  ///
  /// @param path the element's design file
  /// @param source the captured text of that file
  /// @param start where the element's block starts
  /// @param kind the captured declaration of the element's kind
  public static Optional<Map<String, String>> digestTexts(
      String path,
      byte[] source,
      Place.Position start,
      EditorResult.Kind kind,
      Map<String, String> values,
      List<EditorResult.Input> inputs,
      Map<String, List<String>> libraries,
      Map<String, String> libraryIds) {
    if (!values.values().stream().allMatch(value -> beyondLimits(value).isEmpty())) {
      return Optional.empty();
    }
    String prefix = path.substring(0, path.indexOf('/') + 1);
    MemberEdit printed =
        MemberPrinter.proposal(
            path,
            source,
            start,
            declarations(kind),
            values,
            localInputs(inputs, prefix),
            libraries,
            libraryIds);
    if (!(printed instanceof MemberEdit.Edited edited)) return Optional.empty();
    var proposed = scopedBlock(path, edited.block(), kind, inputs);
    if (proposed.isEmpty()) return Optional.empty();
    var elementDefaults = new LinkedHashMap<String, String>();
    kind.members()
        .forEach((member, type) -> {
          if (type.equals(Kinds.Type.ELEMENT.name())) {
            kind.namedDefault(member).ifPresent(element -> elementDefaults.put(member, element));
          }
        });
    return Optional.of(
        Sites.digestTexts(
            proposed.orElseThrow(),
            member -> Kinds.Type.DATA_FILE.name().equals(kind.members().get(member)),
            elementDefaults));
  }

  /// Digest the same local element references as binding, leaving opaque values untouched.
  private static Optional<Syntax.Block> scopedBlock(
      String path, String text, EditorResult.Kind kind, List<EditorResult.Input> inputs) {
    var parsed =
        (Outcome.Done<Parsed>) SourceReader.readDesign(path, text.getBytes(StandardCharsets.UTF_8));
    var written = parsed.value().blocks().getFirst();
    var fields = new LinkedHashMap<String, Kinds.Declared>();
    declarations(kind).forEach((name, value) -> fields.put(name, MemberPrinter.declared(value)));
    var findings = new ArrayList<org.assemblyengine.engine.core.Finding>();
    var source = parsed.value().source();
    var declared = Binder.fields(fields);
    var local = written;
    if (inputs.stream().anyMatch(input -> input.path().equals("world.ae"))) {
      int slash = path.indexOf('/');
      if (slash < 1) return Optional.empty();
      var scope = ElementScope.of(path.substring(0, slash));
      local =
          new ScopedDesign(scope, source, findings)
              .extension(written, declared, kind.nestedBlocks());
    }
    var expanded = NestedRows.expand(source, local, kind.nestedBlocks(), declared, findings);
    return findings.isEmpty() ? Optional.of(expanded.block()) : Optional.empty();
  }

  /// Records what one change does to its file, and gives why it cannot, or nothing.
  private String apply(DesignChange change) throws EngineIoException {
    return switch (change) {
      case DesignChange.Members members -> {
        String refusal = members(members.values());
        yield refusal.isEmpty() ? members.refusal() : refusal;
      }
      case DesignChange.NewElement added -> newElement(added);
      case DesignChange.Guard guard -> guard(guard);
      case DesignChange.RemoveGuard removed -> remove(removed.name());
    };
  }

  /// Why a value is beyond what an edit may hold, or nothing. This reads no more than the tokens of
  /// the value, since what reads it afterwards recurses once for each level.
  static String beyondLimits(String value) {
    if (!unicode(value)) return NOT_UNICODE;
    var source = Utf8.decode("value", value.getBytes(StandardCharsets.UTF_8)).source();
    int braces = 0;
    int brackets = 0;
    for (var token : Tokens.scan(source)) {
      switch (token.spelling()) {
        case "{" -> braces++;
        case "}" -> braces = Math.max(0, braces - 1);
        case "[" -> brackets++;
        case "]" -> brackets = Math.max(0, brackets - 1);
        default -> {}
      }
      // The limit the parser reads by, so what is written here can be read back.
      if (braces + brackets > Parser.NESTING_LIMIT) {
        return "a value nests more than " + Parser.NESTING_LIMIT + " levels";
      }
    }
    return "";
  }

  /// Why a refusal may not quote a text, or nothing: a report cannot hold half of a surrogate pair.
  public static String refusedText(String text) {
    return unicode(text) ? "" : NOT_UNICODE;
  }

  /// Whether a text has no half of a surrogate pair, which UTF-8 cannot write.
  private static boolean unicode(String text) {
    return StandardCharsets.UTF_8.newEncoder().canEncode(text);
  }

  /// Why the member values of a block cannot be written, or nothing: the reason of the first
  /// member, in the order of the values, whose value cannot.
  private String refusedValues(
      String path, String name, EditorResult.Kind kind, Map<String, String> values) {
    for (var value : values.entrySet()) {
      String beyond = beyondLimits(value.getValue());
      if (!beyond.isEmpty()) return beyond;
      MemberEdit alone = scratch(path, name, kind, Map.of(value.getKey(), value.getValue()));
      if (!(alone instanceof MemberEdit.Edited)) return refusal(alone);
    }
    return "";
  }

  /// A new block with member values written, as a tool's proposal prints it.
  private MemberEdit scratch(
      String path, String name, EditorResult.Kind kind, Map<String, String> values) {
    return MemberPrinter.scratch(
        path,
        new byte[0],
        kind.name(),
        name,
        declarations(kind),
        values,
        inputs,
        request.metadata().libraries(),
        request.metadata().libraryIds());
  }

  /// Rewrites the solved element's block with the values that differ from what it holds.
  private String members(Map<String, String> values) {
    var element = solved();
    String local = layout == null ? element.name() : layout.scope().local(element.name());
    Found target = named.get(local);
    var kind = kind(element.component(), element.kind());
    if (target == null || kind.isEmpty()) return "the solved element has no block to edit";

    String refused = refusedValues(target.path(), local, kind.orElseThrow(), values);
    if (!refused.isEmpty()) return refused;
    MemberEdit printed = proposal(target, kind.orElseThrow(), values);
    if (!(printed instanceof MemberEdit.Edited edited)) return refusal(printed);
    if (NestedEdits.nested(target.block())) {
      return replace(target, edited.block());
    }
    var changed = changed(target.block(), edited.block(), values);
    if (changed.isEmpty()) return "";
    var block = (MemberEdit.Edited) proposal(target, kind.orElseThrow(), changed);
    return replace(target, block.block());
  }

  /// The values that the block does not already hold, so that writing what it holds moves no
  /// comment and rewrites no line.
  private static Map<String, String> changed(
      Syntax.Block original, String printed, Map<String, String> values) {
    var held = texts(original);
    var written = texts(block(original.name().text(), printed));
    var changed = new LinkedHashMap<String, String>();
    values.forEach((member, value) -> {
      if (!Objects.equals(written.get(member), held.get(member))) changed.put(member, value);
    });
    return changed;
  }

  /// The canonical text of each member of a block, which is what a digest covers.
  private static Map<String, String> texts(Syntax.Block block) {
    var texts = new LinkedHashMap<String, String>();
    Shapes.members(block.body())
        .forEach(member -> texts.put(member.name().text(), Canonical.memberText(member)));
    return texts;
  }

  /// Appends a block for a new element, or nothing when the site already has that element.
  private String newElement(DesignChange.NewElement added) throws EngineIoException {
    String component = added.component();
    if (!unicode(component) || !unicode(added.file().orElse(""))) return NOT_UNICODE;
    if (!request.components().contains(component)) {
      return component + " is neither the " + proposer() + "'s component nor one that it requires";
    }
    if (!request.load().uses().contains(component)) {
      return "The uses list in world.ae omits " + component;
    }
    var kind = kind(component, added.kind());
    if (kind.isEmpty()) return component + " registers no kind " + added.kind();
    Found existing = named.get(added.name());
    if (existing != null) {
      String held = existing.block().type().text();
      // A solve runs again over what it added before, and a survey does not.
      boolean again =
          request.origin() instanceof DesignRewrite.Origin.Solved && held.equals(added.kind());
      if (again
          && request.origin() instanceof DesignRewrite.Origin.Solved solve
          && solve.links().filter(proposal -> proposal.requiresExact(added.name())).isPresent()) {
        return exact(existing, added, kind.orElseThrow());
      }
      return again ? "" : "the name belongs to a " + held + " block";
    }

    String file = added.file().map(this::designPath).orElse(defaultFile());
    String refusal = refusedFile(file);
    if (!refusal.isEmpty()) return refusal;
    String refused = refusedValues(file, added.name(), kind.orElseThrow(), added.values());
    if (!refused.isEmpty()) return refused;
    MemberEdit printed = scratch(file, added.name(), kind.orElseThrow(), added.values());
    if (!(printed instanceof MemberEdit.Edited edited)) return refusal(printed);
    append(file, edited.block().stripTrailing());
    return "";
  }

  /// Translate an explicit extension path to the captured design path.
  private String designPath(String path) {
    return layout == null ? path : layout.designPath(path);
  }

  /// Compare the proposal as printed, ignoring comments and member order but preserving omissions.
  private String exact(Found existing, DesignChange.NewElement added, EditorResult.Kind kind) {
    String path = existing.path();
    String refused = refusedValues(path, added.name(), kind, added.values());
    if (!refused.isEmpty()) return refused;
    var printed = scratch(path, added.name(), kind, added.values());
    if (!(printed instanceof MemberEdit.Edited edited)) return refusal(printed);
    return MemberPrinter.sameWritten(
            existing.file(),
            existing.block(),
            edited.block(),
            declarations(kind),
            inputs,
            request.metadata().libraries(),
            request.metadata().libraryIds())
        ? ""
        : added.name() + " occupied by a different element";
  }

  /// Sets the box of a protection that lets the solved element through, or appends a new one.
  private String guard(DesignChange.Guard guard) throws EngineIoException {
    if (!unicode(guard.file().orElse(""))) return NOT_UNICODE;
    var box = guard.box();
    var lets = new ArrayList<String>();
    String local = layout == null ? solved().name() : layout.scope().local(solved().name());
    lets.add(local);
    guard.allows().stream().filter(name -> !name.equals(local)).forEach(lets::add);
    String written =
        "protection "
            + guard.name()
            + " { box = { min = ["
            + box.minX()
            + ", "
            + box.minY()
            + ", "
            + box.minZ()
            + "] max = ["
            + box.maxX()
            + ", "
            + box.maxY()
            + ", "
            + box.maxZ()
            + "] } allows = ["
            + String.join(", ", lets)
            + "] }";
    Syntax.Block block = block(guard.name(), written);

    Found existing = named.get(guard.name());
    if (existing == null) {
      String file = guard.file().map(this::designPath).orElse(defaultFile());
      String refusal = refusedFile(file);
      if (!refusal.isEmpty()) return refusal;
      append(file, Canonical.of(new Syntax.FileTree(List.of(block))).stripTrailing());
      return "";
    }
    if (!guards(existing)) return notGuard(guard.name());
    return update(existing, guard, block);
  }

  /// Sets the box of a protection and adds, after the names it lists, the further ones that it
  /// lacks. A block that holds all of it already is left as it is.
  private String update(Found existing, DesignChange.Guard guard, Syntax.Block written) {
    var constraints = request.authoring().constraints().orElseThrow();
    var held = constraints.allows().getOrDefault(guard.name(), Set.of());
    List<Syntax.Value> added =
        guard.allows().stream()
            .filter(name -> !held.contains(name))
            .<Syntax.Value>map(name -> new Syntax.WordValue(0, name))
            .toList();
    boolean moved = !guard.box().equals(constraints.protections().get(guard.name()));
    if (!moved && added.isEmpty()) return "";

    var block =
        added.isEmpty() ? existing.block() : BlockEdit.appended(existing.block(), ALLOWS, added);
    if (!moved) return replace(existing, BlockEdit.text(block));
    var proposed = Shapes.only(written.body(), BOX).orElseThrow().value();
    var value =
        BoxEdits.retain(block.body(), BOX, Kinds.Declared.required(Kinds.Type.BOX), proposed);
    if (value.isEmpty()) return "the protection box cannot be represented exactly";
    return replace(existing, BlockEdit.edit(block, BOX, List.of(value.orElseThrow())).block());
  }

  /// Deletes a protection that lets the solved element through. A site that has no block of the
  /// name is left as it is.
  private String remove(String name) {
    Found existing = named.get(name);
    if (existing == null) return "";
    if (!guards(existing)) return notGuard(name);
    return replace(existing, "");
  }

  /// Whether a block is a protection whose `allows` names the solved element.
  private boolean guards(Found found) {
    var allows = request.authoring().constraints().orElseThrow().allows();
    return found.block().type().text().equals(PROTECTION)
        && allows
            .getOrDefault(found.block().name().text(), Set.of())
            .contains(layout == null ? solved().name() : layout.scope().local(solved().name()));
  }

  private String notGuard(String name) {
    return name + " names a block that is no protection allowing " + solved().name();
  }

  /// Records new text for a block, which is none to delete it.
  private String replace(Found found, String text) {
    if (inLibrary(found.path())) return found.path() + " is a file of a locked library";
    var block = found.block();
    spans
        .computeIfAbsent(found.path(), _ -> new ArrayList<>())
        .add(new Span(block.type().offset(), block.end(), text));
    return "";
  }

  private void append(String file, String block) {
    appended.computeIfAbsent(file, _ -> new ArrayList<>()).add(block);
  }

  private boolean inLibrary(String path) {
    return libraries.stream().anyMatch(library -> path.startsWith(library + "/"));
  }

  /// Why a new block cannot go to a file, or nothing. A file that this solution already creates
  /// takes further blocks, and any other file that the capture lacks has to be one to create.
  private String refusedFile(String file) throws EngineIoException {
    if (appended.containsKey(file)) return "";
    var others = new ArrayList<>(request.sources().keySet());
    others.addAll(appended.keySet());
    if (request.origin() instanceof DesignRewrite.Origin.Surveyed survey) {
      survey.data().forEach(data -> others.add("data/" + data.path()));
    }
    return layout == null
        ? refusedFile(site, libraries, request.sources().keySet(), others, file)
        : refusedFile(layout, request.sources().keySet(), others, file);
  }

  /// Only an ordinary file beneath the selected assembly may receive a proposed block.
  public static String refusedFile(
      WorldView layout, Set<String> captured, Collection<String> others, String file)
      throws EngineIoException {
    String prefix = layout.assembly() + "/";
    if (!file.startsWith(prefix) || file.equals(prefix + "assembly.ae"))
      return "the file is outside the editable assembly designs";
    String path = file.substring(prefix.length());
    if (layout.designPaths().containsValue(path)
        && (!captured.contains(file)
            || !java.nio.file.Files.isRegularFile(
                layout.root().resolve(file), java.nio.file.LinkOption.NOFOLLOW_LINKS))) {
      return "the relocated design is missing";
    }
    if (captured.contains(file)) {
      return SiteDirectory.editorDocumentPath(layout, List.of(), layout.root().resolve(file))
              .equals(Optional.of(file))
          ? ""
          : "the captured design is no longer editable";
    }
    var local =
        others.stream()
            .filter(other -> other.startsWith(prefix))
            .map(other -> other.substring(prefix.length()))
            .toList();
    return SiteDirectory.refusedCreation(layout.assemblyRoot(), List.of(), local, path);
  }

  private Optional<EditorResult.Kind> kind(String component, String name) {
    return request.metadata().kinds().stream()
        .filter(kind -> kind.component().equals(component) && kind.name().equals(name))
        .findFirst();
  }

  /// The canonical block with member values written, as a tool's proposal prints it.
  private MemberEdit proposal(Found target, EditorResult.Kind kind, Map<String, String> values) {
    return MemberPrinter.proposal(
        target.path(),
        bytes(target.path()),
        Positions.at(target.file().source(), target.block().type().offset()),
        declarations(kind),
        values,
        inputs,
        request.metadata().libraries(),
        request.metadata().libraryIds());
  }

  /// Why the printer refused to write a block.
  private static String refusal(MemberEdit refused) {
    return switch (refused) {
      case MemberEdit.UnknownMember _ -> "the kind declares no such member";
      case MemberEdit.InvalidValue _ -> "a value does not fit the declaration of its member";
      case MemberEdit.Template template -> template.reason();
      case MemberEdit.InvalidSettingValue _,
          MemberEdit.RequiredMember _,
          MemberEdit.UnknownBlock _,
          MemberEdit.Edited _ ->
          "the block cannot be written";
    };
  }

  /// The captured declaration of a kind as the printer reads it.
  private static Map<String, MemberEdit.Declaration> declarations(EditorResult.Kind kind) {
    var declarations = new LinkedHashMap<String, MemberEdit.Declaration>();
    kind.members()
        .keySet()
        .forEach(name -> declarations.put(name, MemberEdit.Declaration.of(kind, name)));
    return declarations;
  }

  /// Parses the text of one block that the engine wrote itself.
  private static Syntax.Block block(String name, String text) {
    var read = SourceReader.readDesign(name, text.getBytes(StandardCharsets.UTF_8));
    return ((Outcome.Done<Parsed>) read).value().blocks().getFirst();
  }

  private byte[] bytes(String path) {
    var source = request.sources().get(path);
    return source == null ? new byte[0] : source.bytes();
  }

  /// The changed files in code point order of path.
  private DesignRewrite written() {
    var paths = new TreeSet<String>(CodePointOrder.INSTANCE);
    paths.addAll(spans.keySet());
    paths.addAll(appended.keySet());
    return new DesignRewrite.Written(paths.stream().map(this::file).toList());
  }

  /// Turns the spans of one file into replacements of its captured text, the new blocks last.
  private DesignRewrite.File file(String path) {
    var before = Optional.ofNullable(request.sources().get(path));
    String text = new String(bytes(path), StandardCharsets.UTF_8);
    var splices = new ArrayList<DesignRewrite.Splice>();
    var removed = new ArrayList<DesignRewrite.Splice>();
    for (Span span : spans.getOrDefault(path, List.of())) {
      int start = text.offsetByCodePoints(0, span.start());
      int end = text.offsetByCodePoints(0, span.end());
      var splice = new DesignRewrite.Splice(start, end, span.text());
      (span.text().isEmpty() ? removed : splices).add(splice);
    }
    for (var run : runs(text, removed)) splices.add(deletion(text, run.start(), run.end()));

    var blocks = appended.getOrDefault(path, List.of());
    if (!blocks.isEmpty()) {
      String separator = separator(path, applied(text, joined(splices)));
      splices.add(
          new DesignRewrite.Splice(
              text.length(), text.length(), separator + String.join("\n\n", blocks) + "\n"));
    }
    var joined = joined(splices);
    var after = applied(text, joined).getBytes(StandardCharsets.UTF_8);
    return new DesignRewrite.File(path, before, new EditorResult.Source(after), joined);
  }

  /// The stretches that blocks to delete cover, in order, taking blocks with nothing but space
  /// between them as one. The blank lines around them depend on what stands on each side of them
  /// all.
  private static List<DesignRewrite.Splice> runs(String text, List<DesignRewrite.Splice> blocks) {
    var runs = new ArrayList<DesignRewrite.Splice>();
    var ordered =
        blocks.stream().sorted(Comparator.comparingInt(DesignRewrite.Splice::start)).toList();
    for (var next : ordered) {
      if (!runs.isEmpty() && text.substring(runs.getLast().end(), next.start()).isBlank()) {
        next = new DesignRewrite.Splice(runs.removeLast().start(), next.end(), "");
      }
      runs.add(next);
    }
    return runs;
  }

  /// The range that leaves a file in canonical form once blocks are gone: the blocks, their last
  /// line, and the blank lines that would be left beside each other or at the end.
  private static DesignRewrite.Splice deletion(String text, int start, int end) {
    int stop = end;
    while (stop < text.length() && " \t\r".indexOf(text.charAt(stop)) >= 0) stop++;
    if (stop < text.length() && text.charAt(stop) == '\n') {
      stop++;
      for (int next = stop; next < text.length(); next++) {
        if (!Character.isWhitespace(text.charAt(next))) break;
        if (text.charAt(next) == '\n' || next == text.length() - 1) stop = next + 1;
      }
    }
    if (stop < text.length()) return new DesignRewrite.Splice(start, stop, "");

    int from = text.substring(0, start).stripTrailing().length();
    int line = from == 0 ? -1 : text.indexOf('\n', from);
    int first = from == 0 ? 0 : line >= 0 && line < start ? line + 1 : start;
    return new DesignRewrite.Splice(first, stop, "");
  }

  /// Orders the replacements and makes one of any that meet.
  private static List<DesignRewrite.Splice> joined(List<DesignRewrite.Splice> splices) {
    var ordered =
        splices.stream()
            .sorted(
                Comparator.comparingInt(DesignRewrite.Splice::start)
                    .thenComparingInt(DesignRewrite.Splice::end))
            .toList();
    var joined = new ArrayList<DesignRewrite.Splice>();
    for (var next : ordered) {
      if (!joined.isEmpty() && next.start() <= joined.getLast().end()) {
        var last = joined.removeLast();
        next =
            new DesignRewrite.Splice(
                last.start(), Math.max(last.end(), next.end()), last.text() + next.text());
      }
      joined.add(next);
    }
    return joined;
  }

  private static String applied(String text, List<DesignRewrite.Splice> splices) {
    var out = new StringBuilder(text);
    for (var splice : splices.reversed()) out.replace(splice.start(), splice.end(), splice.text());
    return out.toString();
  }

  /// What goes before blocks appended to a text: a blank line after a block and none after a
  /// comment, as canonical form has it.
  private static String separator(String path, String text) {
    var read = SourceReader.read(path, text.getBytes(StandardCharsets.UTF_8));
    var items = ((Outcome.Done<Parsed>) read).value().tree().items();
    if (items.isEmpty()) return "";
    int wanted = items.getLast() instanceof Syntax.Block ? 2 : 1;
    String tail = text.substring(text.stripTrailing().length());
    int held = Math.toIntExact(tail.chars().filter(character -> character == '\n').count());
    return "\n".repeat(Math.max(0, wanted - held));
  }
}
