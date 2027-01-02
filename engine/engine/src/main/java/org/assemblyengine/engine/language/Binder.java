package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.NameRule;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.language.BoundFile.Accepted;
import org.assemblyengine.engine.language.BoundFile.Members;
import org.assemblyengine.engine.language.BuiltIn.Field;
import org.assemblyengine.engine.language.BuiltIn.Kind;
import org.assemblyengine.engine.language.syntax.Recovery;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Name;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Scalar;
import org.assemblyengine.engine.language.syntax.Syntax.StringValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.extension.api.Member.LocalNames;
import org.jspecify.annotations.Nullable;

/// The binding stage of reading a site: the findings about blocks, members and values that the
/// grammar cannot see. Diagnostic recovery checks independently complete blocks and keeps unread
/// declarations out of the bound model.
///
/// The walk is here: which blocks a file may hold, which members each block must and may hold, and
/// the checks that need every file read first, such as duplicate names and the `owns` and
/// `downgrade` blocks that name an element. [MemberChecks] judges a single member's value. A
/// library's design files bind against the components its `library.json` lists, not against the
/// site's.
public final class Binder {
  // The characters of the Unicode categories Zs, Zl and Zp, of which a blank reason holds only
  // these. Listed rather than taken from the JDK's tables, which change with its Unicode version.
  private static final Pattern BLANK =
      Pattern.compile(
          "[\\x{20}\\x{A0}\\x{1680}\\x{2000}-\\x{200A}\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}]*");

  /// The kernel block types accepted in a file.
  public static List<String> editorKinds(String path) {
    return BuiltIn.typesIn(path);
  }

  /// The declared kernel member types for a block in declaration order, or an empty map for an
  /// extension kind.
  public static Map<String, String> editorMembers(String kind) {
    var members = new LinkedHashMap<String, String>();
    kernelFields(kind).forEach(field -> members.put(field.name(), field.kind().name()));
    return Collections.unmodifiableMap(members);
  }

  /// The declared type of one kernel member, including an unwritten optional member.
  public static Optional<String> editorMemberType(String kind, String member) {
    for (var field : kernelFields(kind)) {
      if (field.name().equals(member)) return Optional.of(field.kind().name());
    }
    return Optional.empty();
  }

  /// The kernel members a block may leave out, such as a `cells` block's `adopt`.
  public static Set<String> editorOptionalMembers(String kind) {
    var optional = new LinkedHashSet<String>();
    kernelFields(kind).stream().filter(Field::optional).forEach(f -> optional.add(f.name()));
    return Collections.unmodifiableSet(optional);
  }

  /// The members of a box, which every `box` and `bounds` value holds.
  public static Map<String, String> editorBoxMembers() {
    var members = new LinkedHashMap<String, String>();
    BOX_FIELDS.forEach(field -> members.put(field.name(), field.kind().name()));
    members.put("at", Kind.POINT.name());
    members.put("size", Kind.POINT.name());
    return Collections.unmodifiableMap(members);
  }

  /// The fields of a kernel block type, or none for an extension kind.
  private static List<Field> kernelFields(String kind) {
    if (kind.equals(BuiltIn.SITE_TYPE)) return BuiltIn.siteFields();
    if (kind.equals("world")) return Headers.worldFields();
    if (kind.equals("assembly")) return Headers.assemblyFields();
    return BuiltIn.of(kind).map(BuiltIn::fields).orElse(List.of());
  }

  private static final List<Field> BOX_FIELDS =
      List.of(new Field("min", Kind.POINT), new Field("max", Kind.POINT));

  private final Kinds kinds;
  private @Nullable WorldView world;
  private @Nullable ElementScope scope;
  private final Predicate<String> dataFile;
  private final Map<String, Boolean> unclaimed = new LinkedHashMap<>();
  private final List<Finding> findings = new ArrayList<>();
  private final TemplateSources sources = new TemplateSources(findings);
  private @Nullable TemplateExpansion expansion;
  private Map<String, List<Recovery.Unread>> unavailable = Map.of();
  // The places of the names of the design files' blocks, which share one set of names.
  private final Map<String, List<Place>> designNames = new LinkedHashMap<>();
  // The components the site's own design files use: those its uses values name that the lock
  // locks. A library's design files use those of its `library.json` instead.
  private final List<String> used = new ArrayList<>();
  // The names of the design files' `cells` and extension elements, which an `owns` block names.
  private final Set<String> elements = new LinkedHashSet<>();
  private final FieldNames names;
  private final List<FieldNames.Open> open = new ArrayList<>();
  private final List<Reference> references = new ArrayList<>();

  /// A target to check after binding has collected all element names.
  private record Reference(NameRule rule, String word, Place.Position place) {}

  // The site's settings blocks that are for a group, by the group's name, which are checked for a
  // second block of one group once every file is read.
  private final Map<String, List<FileBlock>> settingBlocks = new LinkedHashMap<>();
  // The design files' `owns` blocks, checked once every element is known.
  private final List<FileBlock> owns = new ArrayList<>();
  // The design files' `downgrade` blocks, checked once every element is known.
  private final List<FileBlock> downgrades = new ArrayList<>();
  // The design files' `protection` blocks, whose `allows` are checked once every element is known.
  private final List<FileBlock> protections = new ArrayList<>();
  // The members of the site block, which stay empty when `site.ae` has no site block.
  private Members siteMembers = Members.NONE;
  // The name of the site block, which stays empty when `site.ae` has no site block.
  private String siteName = "";

  /// A block and the file it is in.
  private record FileBlock(SourceText source, Block block) {}

  /// Separates spelling errors from entries that a declared slot can claim.
  Binder(Kinds kinds, Predicate<String> dataFile, List<SolvedFiles.Entry> solvedEntries) {
    this.kinds = kinds;
    names = new FieldNames(kinds.aspects().orElse(EditorResult.Aspects.UNAVAILABLE));
    this.dataFile = dataFile;
    for (var entry : solvedEntries) {
      if (entry.requiredSpelling().isEmpty()) unclaimed.put(entry.path(), entry.regular());
      else findings.add(entry.spellingFinding());
    }
  }

  /// Header checks precede registry loading. Component membership is checked when binding designs.
  static Members header(Parsed file, List<Field> fields) {
    var binder = new Binder(Kinds.NONE, path -> false, List.of());
    Block block = file.blocks().getFirst();
    Members members =
        binder.checkMembers(file.source(), block.body(), fields, block.type().offset());
    if (!binder.findings.isEmpty()) {
      throw new Headers.Refusal(binder.findings.getFirst());
    }
    return members;
  }

  /// Only a proven refusal eliminates a reading. A missing fact leaves it in contention.
  public enum Trial {
    VALID,
    INVALID,
    UNVERIFIED
  }

  /// Check a complete syntax trial against the same declarations as binding. A block that depends
  /// on a template, an external name or a file cannot establish its members from this trial alone.
  public static Trial trial(Parsed file, EditorResult.@Nullable Kind registered) {
    var block = file.blocks().getFirst();
    if (TemplateExpansion.needed(block)) return Trial.UNVERIFIED;
    var binder = new Binder(Kinds.NONE, _ -> false, List.of());
    var kind = BuiltIn.of(block.type().text());
    if (kind.isPresent()) {
      // These declarations need the supplying group, the named element or catalog checks.
      if (kind.get() == BuiltIn.SETTINGS
          || kind.get() == BuiltIn.OWNS
          || kind.get() == BuiltIn.DOWNGRADE) return Trial.UNVERIFIED;
      var fields = kind.get().fields();
      if (needsFacts(block, fields)) return Trial.UNVERIFIED;
      binder.checkBlockMembers(file.source(), block, fields, new LinkedHashMap<>());
      return binder.findings.isEmpty() ? Trial.VALID : Trial.INVALID;
    }
    if (registered == null || !registered.name().equals(block.type().text())) {
      return Trial.UNVERIFIED;
    }
    return binder.trialExtension(file, block, registered);
  }

  /// Reuse the editor's captured declaration, including any alternate spelling of record rows.
  private Trial trialExtension(Parsed file, Block block, EditorResult.Kind kind) {
    if (kind.solved().isEmpty() || !kind.solved().get().isEmpty()) return Trial.UNVERIFIED;
    var declarations = new LinkedHashMap<String, Kinds.Declared>();
    kind.members()
        .keySet()
        .forEach(name ->
            declarations.put(name, MemberPrinter.declared(MemberEdit.Declaration.of(kind, name))));
    var fields = fields(declarations);
    var expanded = NestedRows.expand(file.source(), block, kind.nestedBlocks(), fields, findings);
    if (!findings.isEmpty()) return Trial.INVALID;
    if (needsFacts(expanded.block(), fields)) return Trial.UNVERIFIED;
    extensionMembers(file.source(), expanded.block(), fields);
    return findings.isEmpty() ? Trial.VALID : Trial.INVALID;
  }

  /// Check written names before binding so a file unavailable to the trial cannot count as absent.
  private static boolean needsFacts(Block block, List<Field> fields) {
    var written = Shapes.members(block.body());
    return fields.stream()
        .anyMatch(field ->
            external(field)
                && written.stream().anyMatch(member -> member.name().text().equals(field.name())));
  }

  /// External references and files require facts beyond this block, even inside record fields.
  private static boolean external(Field field) {
    return switch (field.kind()) {
      case ELEMENT, ELEMENTS, DATA_FILE, SOLVED_DATA_FILE, KIT_DATA_FILE, ROLES -> true;
      case RECORDS -> field.fields().stream().anyMatch(Binder::external);
      case LANGUAGE_VERSION,
          WORLD_FORMAT,
          COMPONENT_IDS,
          STRING,
          RESOURCE_ID,
          SLOT,
          POSITIONS,
          CHOICE,
          INTEGERS,
          ADOPTION,
          PROPERTIES,
          LOOK,
          USES,
          INTEGER,
          NUMBER,
          BOX,
          POINT,
          NAME ->
          false;
    };
  }

  /// Project one block's written members through the same checks as a bound site. References need
  /// no lookup here, since exactness compares their written names, including omissions.
  static Optional<JsonObject> written(
      Parsed file,
      Block block,
      Map<String, Kinds.Declared> declared,
      Kinds kinds,
      Predicate<String> dataFile) {
    var binder = new Binder(kinds, dataFile, List.of());
    var fields = fields(declared);
    var members = binder.checkMembers(file.source(), block.body(), fields, block.type().offset());
    if (!binder.findings.isEmpty()) return Optional.empty();
    if (!LocalNameChecks.check(file.source(), block.body(), fields).isEmpty())
      return Optional.empty();
    var values = new LinkedHashMap<String, JsonValue>();
    for (var member : Shapes.members(block.body())) {
      String name = member.name().text();
      values.put(name, BindingProjection.value(members.get(name).value(), member.value()));
    }
    return Optional.of(new JsonObject(values));
  }

  /// Binds a site's files, which all parsed without a finding, against the element kinds of its
  /// locked components, returning the bound site or the findings in no particular order. `dataFile`
  /// says whether a path relative to the site, such as `data/road.json`, is a regular file of the
  /// site.
  static Outcome<BoundSite> bind(
      List<Parsed> files,
      Kinds kinds,
      Predicate<String> dataFile,
      List<SolvedFiles.Entry> solvedEntries) {
    var binder = new Binder(kinds, dataFile, solvedEntries);
    var bound = new ArrayList<BoundFile>();

    Optional<Parsed> site = files.stream().filter(Binder::isSiteFile).findFirst();
    site.ifPresentOrElse(binder::siteFile, binder::missingSiteFile);
    binder.expand(files.stream().filter(file -> !isSiteFile(file)).toList());

    for (Parsed file : files) {
      bound.add(isSiteFile(file) ? new BoundFile(file, List.of()) : binder.designFile(file));
    }
    return binder.finish(bound);
  }

  /// Bind the validated headers separately from design blocks with the same kind names.
  static Outcome<BoundSite> bindWorld(
      WorldView layout,
      List<Parsed> files,
      Kinds kinds,
      Predicate<String> dataFile,
      List<SolvedFiles.Entry> solvedEntries) {
    var binder = new Binder(kinds, dataFile, solvedEntries);
    var designs = binder.worldDesigns(layout, files);
    String assembly = layout.assembly() + "/assembly.ae";
    var bound = new ArrayList<BoundFile>();
    binder.expand(designs);
    for (Parsed file : files) {
      String path = file.source().path();
      boolean header = path.equals("world.ae") || path.equals(assembly);
      bound.add(header ? new BoundFile(file, List.of()) : binder.designFile(file));
    }
    return binder.finish(bound);
  }

  /// Only complete blocks can supply values. Keep all partial bindings local to this pass.
  static List<Finding> diagnostics(
      WorldView layout,
      List<Parsed> files,
      Kinds kinds,
      Predicate<String> dataFile,
      List<SolvedFiles.Entry> solvedEntries,
      Map<String, List<Recovery.Unread>> unavailable) {
    var binder = new Binder(kinds, dataFile, solvedEntries);
    var designs = binder.worldDesigns(layout, files);
    if (!binder.findings.isEmpty()) return List.copyOf(binder.findings);
    binder.unavailable = unavailable;
    binder.expansion = new TemplateExpansion(designs, binder);
    var bound = designs.stream().map(binder::designFile).toList();
    binder.duplicateNames();
    binder.severalSettings();
    binder.owns();
    binder.downgrades();
    binder.allowances();
    binder.defaults(bound);
    binder.checkReferences();
    return List.copyOf(binder.findings);
  }

  Map<String, List<Recovery.Unread>> unavailable() {
    return unavailable;
  }

  /// Establish the selected assembly's scope and check its headers before binding the designs.
  private List<Parsed> worldDesigns(WorldView layout, List<Parsed> files) {
    world = layout;
    scope = layout.scope();
    siteName = layout.world();
    String assembly = layout.assembly() + "/assembly.ae";
    boolean hasWorld = false;
    var designs = new ArrayList<Parsed>();
    for (Parsed file : files) {
      String path = file.source().path();
      if (path.equals("world.ae")) {
        hasWorld = true;
        for (Member member : Shapes.members(file.blocks().getFirst().body())) {
          if (member.name().text().equals(Language.USES)) checkUses(file.source(), member);
        }
      } else if (path.equals(assembly)) {
        Block block = file.blocks().getFirst();
        siteMembers =
            checkMembers(
                file.source(), block.body(), Headers.assemblyFields(), block.type().offset());
      } else {
        designs.add(file);
      }
    }
    if (!hasWorld) missingHeader("world.ae");
    if (siteMembers.equals(Members.NONE)) missingHeader(assembly);
    return designs;
  }

  /// A retained solve needs only kernel protections. Keep all declarations in the graph for
  /// visibility and collision checks, without requiring extension schemas to replay their values.
  static Optional<List<BoundFile.Classified.Kernel>> capturedProtections(
      List<Parsed> designs, @Nullable ElementScope scope) {
    var libraries = new LinkedHashMap<String, List<String>>();
    for (var file : designs) {
      String path = file.source().path();
      int start = SolvedFiles.libraryStart(path);
      if (start > 0) libraries.put(path.substring(0, start - 1), List.of());
    }
    var binder = new Binder(new Kinds(Map.of(), Map.of(), libraries), path -> false, List.of());
    binder.scope = scope;
    var writtenProtections =
        designs.stream()
            .flatMap(file -> file.blocks().stream())
            .filter(block -> block.type().text().equals(BuiltIn.PROTECTION.type()));
    if (writtenProtections.anyMatch(TemplateExpansion::needed)) binder.expand(designs);
    var protections = new ArrayList<BoundFile.Classified.Kernel>();
    for (var file : designs) {
      for (var written : file.blocks()) {
        if (!written.type().text().equals(BuiltIn.PROTECTION.type())) continue;
        if (binder.expansion != null && !binder.expansion.valid(written)) return Optional.empty();
        if (written.declaration().isPresent()) continue;
        var blocks = binder.materialize(written);
        if (blocks.isEmpty()) return Optional.empty();
        for (var materialized : blocks) {
          int before = binder.findings.size();
          var block = binder.scoped(file.source(), materialized, BuiltIn.PROTECTION, List.of());
          var members =
              binder.checkBlockMembers(
                  file.source(), block, BuiltIn.PROTECTION.fields(), new LinkedHashMap<>());
          if (binder.findings.size() != before) return Optional.empty();
          protections.add(new BoundFile.Classified.Kernel(block, BuiltIn.PROTECTION, members));
        }
      }
    }
    return Optional.of(protections);
  }

  /// Ordinary designs bypass template validation and allocation.
  private void expand(List<Parsed> designs) {
    if (designs.stream()
        .flatMap(file -> file.blocks().stream())
        .noneMatch(TemplateExpansion::needed)) {
      return;
    }
    expansion = new TemplateExpansion(designs, this);
  }

  TemplateSources sources() {
    return sources;
  }

  Kinds kinds() {
    return kinds;
  }

  List<String> used(SourceText source) {
    return kinds.used(source.path(), used);
  }

  String localElement(String name) {
    var assembly = scope;
    if (assembly == null || !name.startsWith(assembly.assembly() + ".")) return name;
    return assembly.local(name);
  }

  boolean validLiteral(SourceText source, Field field, Value value) {
    var checks = new Binder(kinds, dataFile, List.of());
    checks.checkLiteral(source, field, new Member(new Name(value.offset(), field.name()), value));
    return checks.findings.isEmpty();
  }

  void checkLiteral(SourceText source, Field field, Member member) {
    checkValue(source, field, member);
  }

  /// Resolve cross-file references only after every design has contributed its local names.
  private Outcome<BoundSite> finish(List<BoundFile> bound) {
    // These need every block of every file, so they wait for the walk.
    duplicateNames();
    severalSettings();
    owns();
    downgrades();
    allowances();
    var defaults = defaults(bound);
    for (String path : unclaimed.keySet()) {
      findings.add(
          new Finding.Named(
              Code.ORPHAN_SOLVED_FILE,
              Cause.NOT_ACCEPTED,
              new Place.WholeFile(world != null ? "world.ae" : Language.SITE_FILE),
              world == null ? path : SiteDirectory.dataPath(world, path)));
    }

    checkReferences();
    return findings.isEmpty()
        ? new Outcome.Done<>(boundSite(bound, defaults))
        : new Outcome.Refused<>(findings);
  }

  private Map<String, Map<String, Site.Default>> defaults(List<BoundFile> bound) {
    return new Defaults(elements, kinds, dataFile, findings, names, this::failedTarget).of(bound);
  }

  private static boolean isSiteFile(Parsed file) {
    return file.source().path().equals(Language.SITE_FILE);
  }

  /// The site the files bind to, once no finding is left.
  private BoundSite boundSite(
      List<BoundFile> files, Map<String, Map<String, Site.Default>> defaults) {
    return new BoundSite(
        siteName,
        siteMembers.get(Language.DIMENSION).resourceId(),
        siteMembers.get(Language.BOUNDS).box(),
        files,
        used,
        defaults,
        names.unmatched(open),
        sources.build());
  }

  /// Binds `site.ae`, whose blocks must be `site` blocks, exactly one of them.
  private void siteFile(Parsed file) {
    SourceText source = file.source();
    var sites = new ArrayList<Block>();
    for (Block block : file.blocks()) {
      if (block.type().text().equals(BuiltIn.SITE_TYPE)) {
        sites.add(block);
      } else {
        blockType(source, block, Cause.NOT_ACCEPTED);
      }
    }

    if (sites.isEmpty()) {
      Place start = Positions.at(source, 0);
      findings.add(new Finding.Plain(Code.SITE_FILE, Cause.NO_SITE_BLOCK, start));
    }
    for (int i = 0; i < sites.size(); i++) {
      Block block = sites.get(i);
      if (i == 0) {
        siteName = block.name().text();
        siteMembers =
            checkMembers(source, block.body(), BuiltIn.siteFields(), block.type().offset());
      } else {
        Place place = Positions.at(source, block.type().offset());
        findings.add(new Finding.Plain(Code.SITE_FILE, Cause.SEVERAL_SITE_BLOCKS, place));
      }
    }
  }

  private void missingSiteFile() {
    missingHeader(Language.SITE_FILE);
  }

  private void missingHeader(String path) {
    Place place = new Place.WholeFile(path);
    findings.add(new Finding.Plain(Code.SITE_FILE, Cause.MISSING, place));
  }

  /// Ordinary declarations keep their exact syntax and contribute a single block.
  private List<Block> materialize(Block written) {
    return expansion == null ? List.of(written) : expansion.materialize(written);
  }

  private Block scoped(
      SourceText source, Block block, @Nullable BuiltIn kind, List<String> fileUses) {
    if (scope == null) return block;
    return new ScopedDesign(scope, source, findings, sources).block(block, kind, kinds, fileUses);
  }

  /// Binds a design file, whose blocks must be `cells` or `protection` blocks or of an element kind
  /// exactly one component the file uses registers.
  private BoundFile designFile(Parsed file) {
    SourceText source = file.source();
    List<String> fileUses = kinds.used(source.path(), used);
    var blocks = new ArrayList<BoundFile.Classified>();
    for (Block written : file.blocks()) {
      for (var sourceBlock : materialize(written)) {
        classify(source, fileUses, sourceBlock, blocks);
      }
    }
    return new BoundFile(file, List.copyOf(blocks));
  }

  /// Classify the expanded blocks in the same order as written declarations.
  private void classify(
      SourceText source,
      List<String> fileUses,
      Block sourceBlock,
      List<BoundFile.Classified> blocks) {
    String type = sourceBlock.type().text();
    BuiltIn kind = BuiltIn.of(type).orElse(null);
    Block block = scoped(source, sourceBlock, kind, fileUses);
    if (kind == BuiltIn.SETTINGS) {
      // A settings block is named for a group, which can repeat an element's name, so it is
      // no block of the names that must be unique, and it is no element.
      settings(source, block, fileUses).ifPresent(blocks::add);
      return;
    }
    String component = "kernel";
    if (kind == null) {
      List<String> registering = kinds.registering(type, fileUses);
      if (registering.size() > 1) {
        names.uncertain(block.name().text());
        blockType(source, block, Cause.AMBIGUOUS);
        return;
      }
      if (registering.isEmpty()) {
        names.uncertain(block.name().text());
        blockType(source, block, Cause.NOT_ACCEPTED);
        return;
      }
      component = registering.getFirst();
      var fields = declared(component, type);
      var expanded =
          NestedRows.expand(
              source, block, kinds.nestedBlocks(component, type), fields, findings, sources);
      sources.index(expanded.block(), ExpansionIndex.Namespace.ELEMENT);
      Members members = extensionMembers(source, expanded.block(), fields);
      blocks.add(
          new BoundFile.Classified.Extension(
              expanded.block(), type, component, members, expanded.sources()));
    } else {
      sources.index(
          block,
          kind == BuiltIn.OWNS || kind == BuiltIn.DOWNGRADE
              ? ExpansionIndex.Namespace.ANCILLARY
              : ExpansionIndex.Namespace.ELEMENT);
      Members members = checkBlockMembers(source, block, kind.fields(), new LinkedHashMap<>());
      blocks.add(new BoundFile.Classified.Kernel(block, kind, members));
    }

    if (kind == BuiltIn.OWNS) {
      // An `owns` block has the name of the element it describes, so it is no block of the
      // names that must be unique.
      owns.add(new FileBlock(source, block));
      return;
    }
    if (kind == BuiltIn.DOWNGRADE) {
      // So is a `downgrade` block, and an element may have several.
      downgrades.add(new FileBlock(source, block));
      return;
    }

    registerName(source, block, kind, component);
  }

  /// Views and protections share the declaration namespace but cannot serve as elements.
  private void registerName(
      SourceText source, Block block, @Nullable BuiltIn kind, String component) {
    String text = block.name().text();
    Place name = Positions.at(source, block.name().offset());
    var places = designNames.computeIfAbsent(text, _ -> new ArrayList<>());
    if (!places.isEmpty() || (expansion != null && expansion.conflict(text))) names.uncertain(text);
    places.add(name);
    if (kind == BuiltIn.VIEW) {
      // A built-in view name would make `--view` mean two views.
      if (Language.KERNEL_VIEWS.contains(text)) {
        findings.add(new Finding.Named(Code.VIEW, Cause.KERNEL_NAME, name, text));
      }
    } else if (kind == BuiltIn.PROTECTION) {
      protections.add(new FileBlock(source, block));
    } else {
      elements.add(text);
      names.element(text, component, block.type().text());
    }
  }

  /// Binds a `settings` block of a design file. A library's design file may hold none, since its
  /// block would join the site's blocks of the group and the site could not undo it. A site's block
  /// is named for a group exactly one component the file uses declared, and is then checked against
  /// that group as an element is against its kind. A block that is none of these is not looked
  /// into, as no declaration says what its members are.
  private Optional<BoundFile.Classified> settings(
      SourceText source, Block block, List<String> fileUses) {
    String group = block.name().text();
    if (kinds.library(source.path()).isPresent()) {
      settingsBlock(source, block.type().offset(), Cause.IN_LIBRARY, group);
      return Optional.empty();
    }

    List<String> declaring = kinds.declaring(group, fileUses);
    if (declaring.size() != 1) {
      Cause cause = declaring.isEmpty() ? Cause.UNKNOWN_GROUP : Cause.AMBIGUOUS_GROUP;
      settingsBlock(source, block.name().offset(), cause, group);
      return Optional.empty();
    }

    String component = declaring.getFirst();
    Members members =
        checkBlockMembers(
            source, block, fields(groupOf(component).members()), new LinkedHashMap<>());
    settingBlocks.computeIfAbsent(group, _ -> new ArrayList<>()).add(new FileBlock(source, block));
    return Optional.of(new BoundFile.Classified.Settings(block, group, component, members));
  }

  /// The group a component declared, which the caller found it did.
  private Kinds.Group groupOf(String component) {
    Kinds.Group group = kinds.groups().get(component);
    if (group == null) {
      throw new EngineFault(
          "declaring-component-declares-its-group", component + " declares no group");
    }

    return group;
  }

  /// Reports every settings block of a group that another settings block of the design files also
  /// holds, which would leave the site two answers for it.
  private void severalSettings() {
    settingBlocks.forEach((group, blocks) -> {
      if (blocks.size() > 1) {
        for (FileBlock held : blocks) {
          settingsBlock(held.source(), held.block().name().offset(), Cause.SEVERAL, group);
        }
      }
    });
  }

  private void settingsBlock(SourceText source, int offset, Cause cause, String group) {
    Place place = Positions.at(source, offset);
    findings.add(new Finding.Named(Code.SETTINGS_BLOCK, cause, place, group));
  }

  /// Solved files belong to the data root of the element's design file. They have no source range
  /// of their own, so findings about their values point at the element name.
  private Members extensionMembers(SourceText source, Block block, List<Field> fields) {
    var held = new LinkedHashMap<String, Accepted>();
    for (Field field : fields) {
      if (field.kind() != Kind.SOLVED_DATA_FILE) continue;
      String path =
          kinds.dataFile(source.path(), "solved/" + block.name().text() + "." + field.name());
      if (unclaimed.remove(path, true)) {
        var at = Positions.at(source, block.name().offset());
        held.put(field.name(), new Accepted(new Site.MemberValue.DataFileValue(path), at, at));
      }
    }

    int before = findings.size();
    Members members = checkBlockMembers(source, block, fields, held);
    // A refused value may be the missing definition, so only a block that bound is checked.
    if (findings.size() == before) {
      findings.addAll(LocalNameChecks.check(source, block.body(), fields));
      collectNames(source, block.body(), fields);
    }
    return members;
  }

  /// Walk expanded rows so generated definitions and open names share the same source offsets.
  private void collectNames(SourceText source, RecordValue body, List<Field> fields) {
    for (Member member : Shapes.members(body)) {
      for (Field field : fields) {
        if (!field.name().equals(member.name().text())) continue;
        if (field.kind() == Kind.RECORDS) {
          Shapes.records(member.value())
              .orElseThrow()
              .forEach(row -> collectNames(source, row, field.fields()));
        } else if (field.names().isPresent() && member.value() instanceof WordValue word) {
          LocalNames local = field.names().orElseThrow();
          String scope = local.scope().text();
          if (local.use() == LocalNames.Use.DEFINES) names.define(scope, word.text());
          if (field.rule().warn()) {
            open.add(
                new FieldNames.Open(
                    scope, word.text(), sources.position(source, word, word.offset())));
          }
        }
      }
    }
  }

  private void reference(SourceText source, NameRule rule, WordValue word) {
    // ScopedDesign already refused any qualifier that was not the selected assembly.
    if (word.text().contains(".")) return;
    references.add(new Reference(rule, word.text(), sources.position(source, word, word.offset())));
  }

  /// A valid reference is independent of refusals elsewhere in the same element or assembly.
  private void checkReferences() {
    for (Reference target : references) {
      if (!visible(target.place().path(), target.word())) {
        findings.add(
            new Finding.Named(
                Code.ELEMENT_REFERENCE, Cause.UNKNOWN_ELEMENT, target.place(), target.word()));
        continue;
      }
      if (failedTarget(target.word())) continue;
      names
          .refusal(target.rule(), target.word())
          .ifPresent(cause ->
              findings.add(
                  new Finding.Named(Code.ELEMENT_REFERENCE, cause, target.place(), target.word())));
    }
  }

  private boolean visible(String path, String name) {
    return unavailable.isEmpty() || expansion == null || expansion.visibleElement(path, name);
  }

  /// The fields of an element kind: each member it declares, optional or not. The caller found a
  /// component that registers the kind, so a component without it is a broken engine invariant.
  private List<Field> declared(String component, String kind) {
    Map<String, Kinds.Declared> members =
        kinds
            .members(component, kind)
            .orElseThrow(() ->
                new EngineFault(
                    "registering-component-declares-its-kind",
                    component + " registers no " + kind));

    return fields(members);
  }

  /// The fields that members declared as binding sees them stand for.
  static List<Field> fields(Map<String, Kinds.Declared> members) {
    var fields = new ArrayList<Field>();
    members.forEach((name, member) ->
        fields.add(
            new Field(
                name,
                fieldKind(member),
                member.optional(),
                member.choices(),
                member.fields().stream()
                    .map(field ->
                        new Field(
                            field.name(),
                            kind(field.type()),
                            field.optional(),
                            field.choices(),
                            List.of(),
                            field.names(),
                            field.rule()))
                    .toList(),
                member.names(),
                member.rule())));

    return fields;
  }

  /// What a value of a member must be, which for a data file says how the file is read.
  private static Kind fieldKind(Kinds.Declared member) {
    if (member.solved()) return Kind.SOLVED_DATA_FILE;
    return member.kit() ? Kind.KIT_DATA_FILE : kind(member.type());
  }

  /// What a value of a declared type must be.
  private static Kind kind(Kinds.Type type) {
    return switch (type) {
      case BOX -> Kind.BOX;
      case INTEGER -> Kind.INTEGER;
      case RESOURCE_ID -> Kind.RESOURCE_ID;
      case ELEMENT -> Kind.ELEMENT;
      case SLOT -> Kind.SLOT;
      case DATA_FILE -> Kind.DATA_FILE;
      case POSITIONS -> Kind.POSITIONS;
      case CHOICE -> Kind.CHOICE;
      case RECORDS -> Kind.RECORDS;
      case NUMBER -> Kind.NUMBER;
      case ELEMENTS -> Kind.ELEMENTS;
      case INTEGERS -> Kind.INTEGERS;
      case PROPERTIES -> Kind.PROPERTIES;
      case NAME -> Kind.NAME;
    };
  }

  /// Checks that a record holds each of the fields once, or an optional one at most once, and no
  /// other member, and checks the values of the members it holds. A missing member is placed at
  /// `missingAt`, which is the type of a block or the name of the member whose value is the box.
  /// Gives each member whose value was accepted, which are all of them when no finding was raised.
  private Members checkMembers(
      SourceText source, RecordValue record, List<Field> fields, int missingAt) {
    return checkMembers(source, record, fields, missingAt, null, new LinkedHashMap<>());
  }

  /// A missing field on a generated block belongs to its written instance name.
  private Members checkBlockMembers(
      SourceText source, Block block, List<Field> fields, Map<String, Accepted> held) {
    var chain = sources.chain(block.name());
    var instance = chain == null ? null : new Origin("Instance", chain.token());
    return checkMembers(source, block.body(), fields, block.type().offset(), instance, held);
  }

  /// Adds values from design text to the values supplied by conventional files.
  private Members checkMembers(
      SourceText source,
      RecordValue record,
      List<Field> fields,
      int missingAt,
      @Nullable Origin instance,
      Map<String, Accepted> held) {
    rejectBlocks(source, record);
    var byName = new LinkedHashMap<String, List<Member>>();
    for (Member member : Shapes.members(record)) {
      byName.computeIfAbsent(member.name().text(), _ -> new ArrayList<>()).add(member);
    }

    for (Map.Entry<String, List<Member>> group : byName.entrySet()) {
      String name = group.getKey();
      Optional<Field> field = fields.stream().filter(f -> f.name().equals(name)).findFirst();
      for (Member member : group.getValue()) {
        if (group.getValue().size() > 1) {
          member(source, Cause.DUPLICATE, member.name().offset(), name);
        }
        // Each value of a repeated member is checked as if it were the only one.
        field.ifPresentOrElse(
            known ->
                checkValue(source, known, member)
                    .ifPresent(value -> held.put(name, accepted(source, member, value))),
            () -> member(source, Cause.UNKNOWN, member.name().offset(), name));
      }
    }

    for (Field field : fields) {
      if (!field.optional() && !byName.containsKey(field.name())) {
        if (instance == null) {
          member(source, Cause.MISSING, missingAt, field.name());
        } else {
          sources.named(Code.MEMBER, Cause.MISSING, field.name(), List.of(instance));
        }
      }
    }

    return new Members(held);
  }

  /// Only a declared spelling can consume a nested block. A box, ordinary row or kernel block must
  /// diagnose it even though the member collector only visits assignments.
  private void rejectBlocks(SourceText source, RecordValue record) {
    for (var entry : record.entries()) {
      if (entry instanceof Block child) {
        member(source, Cause.UNKNOWN, child.type().offset(), child.type().text());
      }
    }
  }

  /// A member with its value and the places of its name and its value.
  private Accepted accepted(SourceText source, Member member, Site.MemberValue value) {
    return new Accepted(
        value,
        sources.position(source, member.name(), member.name().offset()),
        sources.position(source, member.value(), member.value().offset()));
  }

  /// Checks a member's value against the kind its field gives, and gives the value when the kind
  /// has one and the check accepts it.
  private Optional<Site.MemberValue> checkValue(SourceText source, Field field, Member member) {
    return switch (field.kind()) {
      case LANGUAGE_VERSION -> {
        MemberChecks.language(source, member).ifPresent(findings::add);
        yield Optional.empty();
      }
      case STRING -> taken(MemberChecks.string(source, member));
      case RESOURCE_ID -> taken(MemberChecks.resourceId(source, member));
      case ELEMENT, ELEMENTS -> checkElement(source, field, member);
      case SLOT -> taken(MemberChecks.name(source, member, Site.MemberValue.SlotValue::new));
      case NAME -> taken(MemberChecks.name(source, member, Site.MemberValue.NameValue::new));
      case DATA_FILE ->
          taken(
              MemberChecks.dataFile(
                  sources.supplying(source, member.value()), member, kinds, dataFile));
      case KIT_DATA_FILE ->
          taken(
              MemberChecks.kitFile(
                  sources.supplying(source, member.value()), member, kinds, dataFile));
      case SOLVED_DATA_FILE -> {
        findings.add(
            new Finding.Named(
                Code.WRITTEN_SOLVED_MEMBER,
                Cause.NOT_ACCEPTED,
                Positions.at(source, member.name().offset()),
                member.name().text()));
        // A solved member is a string member, so a word as its value is of the wrong type too.
        if (member.value() instanceof WordValue) {
          findings.add(MemberChecks.wrongType(source, member));
        }
        yield Optional.empty();
      }
      case POSITIONS -> taken(MemberChecks.positions(source, member));
      case CHOICE -> taken(MemberChecks.choice(source, member, field.choices()));
      case RECORDS -> checkRecords(source, field, member);
      case INTEGERS -> taken(MemberChecks.integers(source, member));
      case ADOPTION -> taken(MemberChecks.adoption(source, member));
      case LOOK -> taken(MemberChecks.look(source, member));
      case USES -> {
        checkUses(source, member);
        yield Optional.empty();
      }
      case ROLES, COMPONENT_IDS -> taken(MemberChecks.listOfStrings(source, member));
      case INTEGER, WORLD_FORMAT -> taken(MemberChecks.integer(source, member));
      case NUMBER -> taken(MemberChecks.number(source, member));
      case BOX -> checkBox(source, member);
      case PROPERTIES -> checkProperties(source, member);
      case POINT -> {
        MemberChecks.point(source, member).ifPresent(findings::add);
        yield Optional.empty();
      }
    };
  }

  /// A quoted item has its own finding. Each word alongside it still names a target.
  private Optional<Site.MemberValue> checkElement(SourceText source, Field field, Member member) {
    var value =
        field.kind() == Kind.ELEMENT
            ? taken(MemberChecks.name(source, member, Site.MemberValue.ElementValue::new))
            : taken(MemberChecks.elements(source, member));
    if (!field.rule().requiresTarget()) return value;
    if (field.kind() == Kind.ELEMENTS && member.value() instanceof ListValue list) {
      for (var item : list.items()) {
        if (item instanceof WordValue word) reference(source, field.rule(), word);
      }
    } else if (field.kind() == Kind.ELEMENT && member.value() instanceof WordValue word) {
      reference(source, field.rule(), word);
    }
    return value;
  }

  /// The value a check accepted, or none with the finding it raised kept.
  private Optional<Site.MemberValue> taken(Outcome<Site.MemberValue> checked) {
    return switch (checked) {
      case Outcome.Done<Site.MemberValue>(var value) -> Optional.of(value);
      case Outcome.Refused<Site.MemberValue>(var refusals) -> {
        findings.addAll(refusals);
        yield Optional.empty();
      }
    };
  }

  /// Checks that a `uses` value is a list of strings, each naming a locked component and none
  /// repeated, and keeps each one that names a locked component as used. A word among the items is
  /// of the wrong type, and the value then makes the site use no component.
  private void checkUses(SourceText source, Member member) {
    Optional<List<Scalar>> items = MemberChecks.textItems(member);
    if (items.isEmpty()) {
      findings.add(MemberChecks.wrongType(source, member));
      return;
    }

    List<Finding> words = MemberChecks.wordItems(source, member, items.get());
    if (!words.isEmpty()) {
      findings.addAll(words);
      return;
    }

    List<StringValue> uses = items.get().stream().map(StringValue.class::cast).toList();

    for (Map.Entry<String, List<StringValue>> group : groupByText(uses).entrySet()) {
      String id = group.getKey();
      boolean locked = kinds.locks(id);
      if (locked && !used.contains(id)) {
        used.add(id);
      }
      for (StringValue string : group.getValue()) {
        Place place = Positions.at(source, string.offset());
        if (!locked) {
          findings.add(new Finding.Named(Code.USES, Cause.NOT_LOCKED, place, id));
        }
        if (group.getValue().size() > 1) {
          findings.add(new Finding.Named(Code.USES, Cause.DUPLICATE, place, id));
        }
      }
    }
  }

  /// Checks that a value is a list of records, which may be none, and that each holds the member's
  /// fields once and no other, each of the type its field gives. A record is checked as a block is,
  /// except that a missing field is placed at the record's brace. A value that is no list of
  /// records is not looked into. Gives the records when they are all there, as a site with a
  /// finding is refused and these are read only when none was raised.
  private Optional<Site.MemberValue> checkRecords(SourceText source, Field field, Member member) {
    Optional<List<RecordValue>> records = Shapes.records(member.value());
    if (records.isEmpty()) {
      findings.add(MemberChecks.wrongType(source, member));
      return Optional.empty();
    }

    var held = new ArrayList<Map<String, Site.MemberValue>>();
    for (RecordValue record : records.get()) {
      var values = new LinkedHashMap<String, Site.MemberValue>();
      checkMembers(
              source,
              record,
              field.fields(),
              record.offset(),
              sources.rowOrigin(record),
              new LinkedHashMap<>())
          .byName()
          .forEach((name, accepted) -> values.put(name, accepted.value()));
      held.add(values);
    }

    return Optional.of(new Site.MemberValue.RecordsValue(held));
  }

  /// Normalize a box at the typed field, before the form and projection stages read it.
  private Optional<Site.MemberValue> checkBox(SourceText source, Member member) {
    if (!(member.value() instanceof RecordValue box)) {
      findings.add(MemberChecks.wrongType(source, member));
      return Optional.empty();
    }

    if (SizedBox.used(box)) {
      return SizedBox.check(box, source, sources).map(Site.MemberValue.BoxValue::new);
    }
    checkMembers(source, box, BOX_FIELDS, member.name().offset());
    MemberChecks.invertedBox(source, member, box).ifPresent(findings::add);

    // A site with a finding is refused, so this box is read only when it raised none.
    return Shapes.box(box).map(Site.MemberValue.BoxValue::new);
  }

  /// Checks that a value is a record whose members are block properties, each given once with a
  /// word or a whole number. Which properties the block has is a plan's check, as binding does not
  /// know the registry. Gives the properties when no finding was raised.
  private Optional<Site.MemberValue> checkProperties(SourceText source, Member member) {
    if (!(member.value() instanceof RecordValue record)) {
      findings.add(MemberChecks.wrongType(source, member));
      return Optional.empty();
    }

    rejectBlocks(source, record);
    List<Member> properties = Shapes.members(record);
    var counts = new LinkedHashMap<String, Long>();
    properties.forEach(property -> counts.merge(property.name().text(), 1L, Long::sum));

    var values = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    var refused = new ArrayList<Finding>();
    for (Member property : properties) {
      String name = property.name().text();
      if (counts.getOrDefault(name, 0L) > 1) {
        member(source, Cause.DUPLICATE, property.name().offset(), name);
        continue;
      }
      if (name.length() > MemberChecks.MAX_PROPERTY_TEXT) {
        refused.add(
            MemberChecks.value(source, property, property.name().offset(), Cause.WRONG_TYPE));
        continue;
      }

      MemberChecks.propertyValue(source, property, refused)
          .ifPresent(value -> values.put(name, value));
    }

    findings.addAll(refused);
    return refused.isEmpty() && values.size() == properties.size()
        ? Optional.of(new Site.MemberValue.PropertiesValue(values))
        : Optional.empty();
  }

  /// The first declaration in binding order represents the whole conflicting group.
  private void duplicateNames() {
    var layout = world;
    for (Map.Entry<String, List<Place>> element : designNames.entrySet()) {
      if (element.getValue().size() > 1
          && (expansion == null || !expansion.conflict(element.getKey()))) {
        findings.add(
            new Finding.Named(
                Code.DUPLICATE_ELEMENT,
                Cause.DUPLICATE_NAME,
                element.getValue().getFirst(),
                layout != null && elements.contains(element.getKey())
                    ? layout.scope().qualify(element.getKey())
                    : element.getKey()));
      }
    }
  }

  /// Checks the `owns` blocks once every element of the design files is known: each names an
  /// element, an element has at most one, and the roles each lists exist and are listed once.
  private void owns() {
    var byElement = new LinkedHashMap<String, List<FileBlock>>();
    for (FileBlock owned : owns) {
      String element = owned.block().name().text();
      if (elements.contains(element) && visible(owned.source().path(), element)) {
        byElement.computeIfAbsent(element, _ -> new ArrayList<>()).add(owned);
      } else if (!failedElement(element) || !visible(owned.source().path(), element)) {
        Place place = Positions.at(owned.source(), owned.block().name().offset());
        findings.add(new Finding.Named(Code.OWNS, Cause.UNKNOWN_ELEMENT, place, element));
      }
      roles(owned);
    }

    byElement.forEach((element, blocks) -> {
      if (blocks.size() > 1) {
        for (FileBlock owned : blocks) {
          Place place = Positions.at(owned.source(), owned.block().name().offset());
          findings.add(new Finding.Named(Code.OWNS, Cause.SEVERAL, place, element));
        }
      }
    });
  }

  /// Avoid a second unknown-name finding when a declared element failed to expand.
  private boolean failedElement(String name) {
    return expansion != null && expansion.failedElement(name);
  }

  /// The graph reserves all instance names. Only an absent instance skips reference checks.
  private boolean failedTarget(String name) {
    return !elements.contains(name) && failedElement(name);
  }

  /// Checks every `allows` value of a protection that is a list, once every element of the design
  /// files is known. A name that no element has would let nothing through while reading as if it
  /// did, which is also what an element deleted from under its protection leaves behind.
  private void allowances() {
    for (FileBlock held : protections) {
      for (Member member : Shapes.members(held.block().body())) {
        if (member.name().text().equals(Language.ALLOWS)) {
          MemberChecks.textItems(member).ifPresent(items -> allowed(held, member, items));
        }
      }
    }
  }

  /// Refuses an empty list, and each name that no element has or that the list already holds.
  private void allowed(FileBlock held, Member member, List<Scalar> items) {
    SourceText source = held.source();
    String protection = held.block().name().text();
    if (items.isEmpty()) {
      protection(source, Cause.NO_NAMES, member.value().offset(), protection);
    }

    var seen = new LinkedHashSet<String>();
    for (Scalar item : items) {
      // A quoted word has its finding from the check of the member's value.
      if (!(item instanceof WordValue word)) {
        continue;
      }
      if (!visible(source.path(), word.text())
          || (!elements.contains(word.text()) && !failedElement(word.text()))) {
        protection(source, Cause.UNKNOWN_ELEMENT, word.offset(), protection);
      }
      if (!seen.add(word.text())) {
        protection(source, Cause.DUPLICATE_NAME, word.offset(), protection);
      }
    }
  }

  private void protection(SourceText source, Cause cause, int offset, String name) {
    Place place = Positions.at(source, offset);
    findings.add(new Finding.Named(Code.PROTECTION, cause, place, name));
  }

  /// Checks every `roles` value of an `owns` block that is a list of strings: it lists a role, each
  /// string is `core:base` or a role a used component registered, and none is listed twice. Each
  /// value of a repeated member is checked as if it were the only one.
  private void roles(FileBlock owned) {
    SourceText source = owned.source();
    String element = owned.block().name().text();
    List<String> fileUses = kinds.used(source.path(), used);
    for (Member member : Shapes.members(owned.block().body())) {
      Optional<List<StringValue>> roles =
          member.name().text().equals(Language.ROLES)
              ? MemberChecks.strings(member)
              : Optional.empty();
      if (roles.isEmpty()) {
        continue;
      }
      if (roles.get().isEmpty()) {
        Place place = Positions.at(source, member.value().offset());
        findings.add(new Finding.Named(Code.OWNS, Cause.NO_ROLES, place, element));
      }

      for (Map.Entry<String, List<StringValue>> group : groupByText(roles.get()).entrySet()) {
        String role = group.getKey();
        boolean registered = role.equals(Language.BASE_ROLE) || kinds.registers(role, fileUses);
        for (StringValue string : group.getValue()) {
          Place place = Positions.at(source, string.offset());
          if (!registered) {
            findings.add(new Finding.Named(Code.OWNS, Cause.UNKNOWN_ROLE, place, role));
          }
          if (group.getValue().size() > 1) {
            findings.add(new Finding.Named(Code.OWNS, Cause.DUPLICATE_ROLE, place, role));
          }
        }
      }
    }
  }

  /// The strings grouped by their text, each text with its strings in order, and the texts in the
  /// order they first appear.
  private static Map<String, List<StringValue>> groupByText(List<StringValue> strings) {
    var byText = new LinkedHashMap<String, List<StringValue>>();
    for (StringValue string : strings) {
      byText.computeIfAbsent(string.text(), _ -> new ArrayList<>()).add(string);
    }

    return byText;
  }

  /// Checks the `downgrade` blocks once every element of the design files is known: each names an
  /// element, each string `code` is a downgradable code and each string `reason` is not blank, and
  /// no two blocks of one element hold one code. A block that downgrades the finding of a deleted
  /// element that is still built names none, so it is not refused for that. A value of the wrong
  /// type has its `wrong_type` already and is not looked at here.
  private void downgrades() {
    // The `code` strings of the blocks of each element, by their text and then by block. A block
    // is keyed with its file, since two files can hold equal blocks at one offset.
    var codes = new LinkedHashMap<String, Map<String, Map<FileBlock, List<StringValue>>>>();
    for (FileBlock downgrade : downgrades) {
      SourceText source = downgrade.source();
      Block block = downgrade.block();
      String element = block.name().text();
      boolean known =
          ofDeletedElement(block)
              || (visible(source.path(), element)
                  && (elements.contains(element) || failedElement(element)));
      if (!known) {
        Place place = Positions.at(source, block.name().offset());
        findings.add(new Finding.Named(Code.DOWNGRADE, Cause.UNKNOWN_ELEMENT, place, element));
      }
      for (Member member : Shapes.members(block.body())) {
        if (!(member.value() instanceof StringValue string)) {
          continue;
        }
        Place place = Positions.at(source, string.offset());
        String name = member.name().text();
        if (name.equals(Language.CODE)) {
          if (!downgradable(string.text())) {
            findings.add(new Finding.Named(Code.DOWNGRADE, Cause.NOT_DOWNGRADABLE, place, element));
          }
          if (known) {
            codes
                .computeIfAbsent(element, _ -> new LinkedHashMap<>())
                .computeIfAbsent(string.text(), _ -> new LinkedHashMap<>())
                .computeIfAbsent(downgrade, _ -> new ArrayList<>())
                .add(string);
          }
        } else if (name.equals(Language.REASON) && BLANK.matcher(string.text()).matches()) {
          findings.add(new Finding.Named(Code.DOWNGRADE, Cause.BLANK_REASON, place, element));
        }
      }
    }

    duplicateCodes(codes);
  }

  /// Whether a `downgrade` block is for the code whose element the design no longer has.
  private static boolean ofDeletedElement(Block block) {
    return Shapes.members(block.body()).stream()
        .anyMatch(member ->
            member.name().text().equals(Language.CODE)
                && member.value() instanceof StringValue string
                && string.text().equals(Code.PLAN_STILL_BUILT.text()));
  }

  /// Whether a string is the text of a code the catalog marks downgradable.
  private static boolean downgradable(String text) {
    for (Code code : Code.values()) {
      if (code.text().equals(text)) {
        return code.downgradable();
      }
    }

    return false;
  }

  /// Reports each code that two blocks of one element hold, on every string that holds it.
  private void duplicateCodes(Map<String, Map<String, Map<FileBlock, List<StringValue>>>> codes) {
    for (Map.Entry<String, Map<String, Map<FileBlock, List<StringValue>>>> element :
        codes.entrySet()) {
      for (Map<FileBlock, List<StringValue>> byBlock : element.getValue().values()) {
        // A code a block repeats has `duplicate` for its member, and is a duplicate code only
        // when another block holds it too.
        if (byBlock.size() < 2) {
          continue;
        }
        for (Map.Entry<FileBlock, List<StringValue>> block : byBlock.entrySet()) {
          for (StringValue string : block.getValue()) {
            Place place = Positions.at(block.getKey().source(), string.offset());
            findings.add(
                new Finding.Named(Code.DOWNGRADE, Cause.DUPLICATE_CODE, place, element.getKey()));
          }
        }
      }
    }
  }

  private void blockType(SourceText source, Block block, Cause cause) {
    Place place = Positions.at(source, block.type().offset());
    findings.add(new Finding.Named(Code.BLOCK_TYPE, cause, place, block.type().text()));
  }

  private void member(SourceText source, Cause cause, int offset, String name) {
    findings.add(new Finding.Named(Code.MEMBER, cause, Positions.at(source, offset), name));
  }
}
