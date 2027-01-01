package org.assemblyengine.engine.plan.directory;

import static org.assemblyengine.engine.plan.directory.PlanCellLayout.ELEMENT_NAME;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.cells.ClaimDesign;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.SharedCells;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.store.NameMatch;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;

/// Reads a plan directory by the plan's id and refuses it exactly when it breaks a rule of the plan
/// directory format, so a plan whose bytes changed after it was written is never trusted. It needs
/// neither the site's design nor its stored inputs.
///
/// The reader checks file names and canonical bytes before reading the manifest for fingerprints
/// and identity. The registry, cell layout and optional documents are checked in that order, so
/// [#read] returns the refusal from the first failed check.
public final class PlanReader {
  /// What every plan id starts with, before its hexadecimal digits.
  public static final String ID_PREFIX = "p-";

  private static final String REGISTRY = PlanPaths.REGISTRY;
  private static final String ORDER = PlanPaths.ORDER;
  private static final int ID_DIGITS = 16;
  // `renders/` and `ir/` hold what the plan's fingerprints leave out.
  private static final List<String> OUTSIDE_THE_PLAN = List.of("renders/", "ir/");
  // A report file is `reports/` and two `Name`s of the language joined by a `.`.
  private static final Pattern REPORT_FILE =
      Pattern.compile("reports/[a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*\\.json");
  private static final Pattern PLAN_ID = Pattern.compile("p-[0-9a-f]{16}");
  private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final Pattern FILE_NAME =
      Pattern.compile(
          "registry\\.json|order\\.json|stages\\.json|downgrades\\.json|floating\\.json|views\\.json|"
              + PlanCellLayout.CHUNK_NAME.pattern()
              + "|"
              + REPORT_FILE.pattern());
  private static final Pattern CODE = Pattern.compile("AE[1-8][0-9]{3}");
  private static final String NAME_RULE = "must be a name of the language";
  private static final String NAME_ORDER_RULE =
      "must come after the name before it in code point order";
  private static final List<String> DOWNGRADE_MEMBERS =
      List.of("cause", "code", "element", "reason");
  private static final List<String> VIEW_MEMBERS = List.of("box", "look", "name");
  private static final List<String> BOX_MEMBERS = List.of("max", "min");
  // The looks a view can have, and the names of the views `ae render` builds in, which no view of
  // `views.json` has.
  private static final Pattern LOOK = Pattern.compile("iso|top");
  private static final List<String> SPATIAL_CLASSES =
      List.of("earth", "envelope", "body", "surface", "overlay", "edge", "fixture");
  private static final List<String> MANIFEST_MEMBERS =
      List.of("blocking", "dimension", "elements", "files", "info", "model", "plan_id", "roles");
  private static final String RULE_MARGIN = "rule_margin";
  private static final String DATA_FILES = "data_files";
  // The path of a data file relative to the site: `data/` of the site or of a library, and a path
  // below it.
  static final Pattern DATA_FILE =
      Pattern.compile("(?:\\.ae/libraries/[0-9a-f]{64}/)?data/" + Forms.DATA_PATH.pattern());
  private static final String RELEASES = "releases";
  private static final String RELEASED_THROUGH = "released_through";
  // The highest receipt number, of `r-999999999999`.
  private static final long LAST_RECEIPT = 999_999_999_999L;
  // Margins are 1 to 16 face steps.
  private static final long MAX_MARGIN = 16;

  private PlanReader() {}

  /// The members of the manifest that the later stages use.
  ///
  /// @param files the fingerprint of each file the manifest lists, by path
  private record Manifest(
      String planId,
      boolean blocking,
      String dimension,
      PlanReading.Origin origin,
      Map<String, String> files,
      PlanReading.Declared declared,
      PlanReading.Releases releases,
      List<String> dataFiles) {
    private Manifest {
      files = Collections.unmodifiableMap(new LinkedHashMap<>(files));
      dataFiles = List.copyOf(dataFiles);
    }
  }

  private static Abort refusal(PlanReading.Stage stage, String reason) {
    return new Abort(refusalValue(stage, reason));
  }

  private static Refusal refusalValue(PlanReading.Stage stage, String reason) {
    return new Refusal(stage.cause(), reason);
  }

  /// Reads the plan with the id from the site's `.ae/plans/`. A missing directory or a plan that
  /// breaks the format is a refusal; a file that cannot be read is an I/O failure.
  public static Reading<PlanReading.Accepted> read(Path site, String planId)
      throws EngineIoException {
    return read(site, planId, PlanPaths.directory(planId), PlanScope.SITE);
  }

  /// A historical plan is read only from its declared namespace and checked against its old hash.
  public static Reading<PlanReading.Accepted> read(WorldView layout, String planId)
      throws EngineIoException {
    return readHistorical(layout, planId, layout.assembly(), layout.dimension());
  }

  /// Read a confirmation against the receipt's original scope without opening a current design.
  public static Reading<PlanReading.Accepted> readHistorical(
      WorldView layout, String planId, String assembly, String dimension) throws EngineIoException {
    if (!PLAN_ID.matcher(planId).matches()) {
      return new Reading.Refused<>(refusalValue(PlanReading.Stage.UNKNOWN, "Invalid plan ID"));
    }
    boolean imported = PlanPaths.imported(layout, planId);
    String relative = PlanPaths.source(layout, planId);
    if (imported
        && Files.exists(
            layout.root().resolve(PlanPaths.directory(layout, planId)),
            LinkOption.NOFOLLOW_LINKS)) {
      return new Reading.Refused<>(
          refusalValue(PlanReading.Stage.IDENTITY, "Plan ID occurs in both namespaces"));
    }
    String scope = imported ? layout.origin().orElseThrow().scope().assembly() : assembly;
    return read(
        layout.root(), planId, relative, new PlanScope(layout, imported, scope, dimension, false));
  }

  /// Check private shared plan bytes independently of the sibling proof. Keep the rows with the
  /// checked directory so coverage can use the actual footprint, including empty lookups.
  public record Shared(PlanReading.Accepted plan, List<PlanRow> rows) {}

  /// Read the exact covered files under the publication lock. A shared plan cannot be imported and
  /// a linked entry must never supply or conceal a covered file.
  public static Map<String, byte[]> sharedFiles(OpenedWorld world, String id)
      throws ClaimDesign.Refusal {
    return sharedFiles(world, id, PlanPaths.directory(world, id));
  }

  /// Recovery must check the staged tree even if the publishing assembly has since disappeared.
  public static Map<String, byte[]> stagedSharedFiles(OpenedWorld world, String id)
      throws ClaimDesign.Refusal {
    return sharedFiles(world, id, PlanPaths.plans(world) + "/.publish");
  }

  /// Use the same strict walk for a new directory and its private staging tree.
  private static Map<String, byte[]> sharedFiles(OpenedWorld world, String id, String relative)
      throws ClaimDesign.Refusal {
    if (!PLAN_ID.matcher(id).matches() || PlanPaths.imported(world, id)) {
      throw new ClaimDesign.Refusal("AE4407 Expected a new shared plan ID.");
    }
    Path directory = world.root().resolve(relative);
    try {
      WorldView.checkManagedParent(world.root(), directory);
      if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
        throw new ClaimDesign.Refusal("AE4407 " + relative + " Expected a plan directory.");
      }
      return rawFiles(directory, relative, PlanScope.sharedWorld(world));
    } catch (ClaimDesign.Refusal refusal) {
      throw refusal;
    } catch (IOException failure) {
      throw new ClaimDesign.Refusal("AE4407 " + relative + " " + failure.getMessage());
    }
  }

  /// Require a fully checked stage-zero comparison before using its manifest or footprint.
  public static Shared checkedShared(OpenedWorld world, String id, Map<String, byte[]> bytes)
      throws ClaimDesign.Refusal {
    return switch (readShared(world, id, bytes)) {
      case Reading.Accepted<Shared> accepted -> accepted.value();
      case Reading.Refused<Shared> refused ->
          throw new ClaimDesign.Refusal(
              "AE4407 " + PlanPaths.directory(world, id) + " " + refused.refusal().reason());
    };
  }

  /// The ordinary disk reader still refuses this feature's files.
  public static Reading<Shared> readShared(
      OpenedWorld world, String id, Map<String, byte[]> bytes) {
    try {
      if (!world.features().contains(WorldFormat.SHARED_CLAIMS)) {
        throw refusal(PlanReading.Stage.SCHEMA, "Expected shared_claims");
      }
      var raw = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
      raw.putAll(bytes);
      var scope = PlanScope.sharedWorld(world);
      var files = readFiles(raw, scope);
      return new Reading.Accepted<>(check(id, files, scope));
    } catch (Abort e) {
      return new Reading.Refused<>(e.refusal());
    } catch (IllegalArgumentException e) {
      return new Reading.Refused<>(
          refusalValue(PlanReading.Stage.CELLS, "claims.json " + e.getMessage()));
    }
  }

  /// Read one selected directory without falling back to a second namespace on failure.
  private static Reading<PlanReading.Accepted> read(
      Path site, String planId, String relative, PlanScope scope) throws EngineIoException {
    Path directory = site.resolve(relative);

    if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
      return new Reading.Refused<>(
          refusalValue(PlanReading.Stage.UNKNOWN, relative + " is not a directory"));
    }
    SortedMap<String, byte[]> raw = rawFiles(directory, relative, scope);

    try {
      var world = scope.world();
      if (scope.imported() && world != null) {
        var declared = world.historyPrefix().orElseThrow().plans().get(planId);
        byte[] manifest = raw.get(PlanPaths.MANIFEST);
        if (declared == null
            || manifest == null
            || !declared.manifest().equals(Optional.of(Fingerprint.of(manifest).text()))) {
          throw refusal(
              PlanReading.Stage.FINGERPRINTS,
              relative + "/manifest.json differs from imported evidence");
        }
      }
      return new Reading.Accepted<>(check(planId, readFiles(raw, scope), scope).plan());
    } catch (Abort e) {
      return new Reading.Refused<>(e.refusal());
    }
  }

  /// Finds the plan directory of the site's `.ae/plans/` whose id starts with `p-` and the prefix's
  /// digits, the way a stored file is found by a prefix of its digest. Only a directory named by a
  /// plan id counts, so a file or a copy of a plan beside it neither is found nor makes a prefix,
  /// or the plan's own id, ambiguous. It opens no plan file, so the plan found is not yet read.
  public static NameMatch find(Path site, DigestPrefix prefix) throws EngineIoException {
    return find(site, PlanPaths.PLANS, prefix);
  }

  /// Prefixes have one meaning across both plan directories.
  public static NameMatch find(WorldView layout, DigestPrefix prefix) throws EngineIoException {
    NameMatch current = find(layout.root(), PlanPaths.plans(layout), prefix);
    if (!layout.legacy()) return current;
    NameMatch legacy = find(layout.root(), PlanPaths.legacy(layout), prefix);
    if (current instanceof NameMatch.None) return legacy;
    if (legacy instanceof NameMatch.None) return current;
    return new NameMatch.Several();
  }

  /// Count only directories named by an exact plan ID.
  private static NameMatch find(Path site, String plans, DigestPrefix prefix)
      throws EngineIoException {
    try {
      return NameMatch.find(
          site.resolve(plans),
          prefix,
          ID_PREFIX,
          "",
          entry ->
              Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)
                  && PLAN_ID.matcher(entry.getFileName().toString()).matches());
    } catch (IOException e) {
      throw new EngineIoException(plans, "listing the plans", e);
    }
  }

  /// The finding that every command raises when it cannot read a plan: the reader's refusal at a
  /// stage, or a prefix of an id that no plan directory or several have. It names the plan as the
  /// command line or the `plan_id` of a receipt gave it and is placed at the plan directory of that
  /// name.
  public static Finding unreadable(String plan, Cause cause) {
    return new Finding.Named(
        Code.PLAN_UNREADABLE, cause, new Place.WholeFile(PlanPaths.directory(plan)), plan);
  }

  /// Places the finding at the selected namespace, including an imported plan.
  public static Finding unreadable(WorldView layout, String plan, Cause cause) {
    return new Finding.Named(
        Code.PLAN_UNREADABLE, cause, new Place.WholeFile(PlanPaths.source(layout, plan)), plan);
  }

  /// The id of the plan whose manifest has these members besides `plan_id` and `info`: `p-` and the
  /// first 16 hexadecimal digits of their fingerprint.
  public static String idOf(Map<String, JsonValue> identity) {
    return ID_PREFIX + Fingerprint.of(new JsonObject(identity)).digits().substring(0, ID_DIGITS);
  }

  /// The bytes of the files of the plan by path, in code point order, outside `renders/` and `ir/`.
  private static SortedMap<String, byte[]> rawFiles(
      Path directory, String relative, PlanScope scope) throws EngineIoException {
    var raw = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    try {
      for (Path file : DirectoryTree.paths(directory)) {
        String path = SiteDirectory.relative(directory, file);
        if (scope.shared()) {
          var attributes =
              Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
          if (!attributes.isDirectory() && !attributes.isRegularFile()) {
            throw new EngineIoException(
                relative + "/" + path,
                "checking the file",
                new IOException("Expected a regular file"));
          }
        }
        if (!Files.isRegularFile(file) || OUTSIDE_THE_PLAN.stream().anyMatch(path::startsWith)) {
          continue;
        }

        try {
          raw.put(path, HistoryReads.read(file));
        } catch (IOException e) {
          throw new EngineIoException(relative + "/" + path, "reading the file", e);
        }
      }
    } catch (EngineIoException e) {
      throw e;
    } catch (IOException e) {
      throw new EngineIoException(relative, "listing the plan", e);
    }

    return raw;
  }

  /// Checks the names of the files and reads every file as canonical JSON. A file under `reports/`
  /// is held to its own name and must be a canonical JSON object instead, and what it breaks is
  /// refused after what any other file breaks.
  private static SequencedMap<String, PlanFile> readFiles(
      SortedMap<String, byte[]> raw, PlanScope scope) {
    var files = new LinkedHashMap<String, PlanFile>();
    Refusal report = null;

    for (Map.Entry<String, byte[]> file : raw.entrySet()) {
      String path = file.getKey();
      if (path.startsWith(Reports.DIRECTORY)) {
        switch (reportFile(path, file.getValue())) {
          case Reading.Accepted<PlanFile> accepted -> files.put(path, accepted.value());
          case Reading.Refused<PlanFile> refused -> {
            if (report == null) {
              report = refused.refusal();
            }
          }
        }
        continue;
      }

      boolean named =
          path.equals(PlanPaths.MANIFEST)
              || FILE_NAME.matcher(path).matches()
              || (scope.shared() && path.equals(PlanPaths.CLAIMS));
      if (!named) {
        throw refusal(PlanReading.Stage.FILES, path + " is not a file of a plan");
      }

      byte[] bytes = file.getValue();
      files.put(path, new PlanFile(bytes, canonical(path, bytes)));
    }

    if (scope.shared() && !files.containsKey(PlanPaths.CLAIMS)) {
      throw refusal(PlanReading.Stage.FILES, "claims.json is missing");
    }
    for (String required : List.of(PlanPaths.MANIFEST, REGISTRY, ORDER)) {
      if (!files.containsKey(required)) {
        throw refusal(PlanReading.Stage.FILES, required + " is missing");
      }
    }
    if (report != null) {
      throw new Abort(report);
    }

    return files;
  }

  /// A file under `reports/`: named for two names of the language joined by a `.`, and the
  /// canonical JSON of an object.
  private static Reading<PlanFile> reportFile(String path, byte[] bytes) {
    if (!REPORT_FILE.matcher(path).matches()) {
      return new Reading.Refused<>(
          refusalValue(PlanReading.Stage.REPORTS, path + " is not the name of a report file"));
    }

    if (CanonicalJson.read(bytes) instanceof ReadResult.Accepted(JsonObject object)) {
      return new Reading.Accepted<>(new PlanFile(bytes, object));
    }
    return new Reading.Refused<>(
        refusalValue(PlanReading.Stage.REPORTS, path + " is not a canonical JSON object"));
  }

  /// The value of a file's bytes, which must be canonical JSON.
  private static JsonValue canonical(String path, byte[] bytes) {
    return switch (CanonicalJson.read(bytes)) {
      case ReadResult.Refused _ ->
          throw refusal(PlanReading.Stage.FILES, path + " is not canonical JSON");
      case ReadResult.Accepted accepted -> accepted.value();
    };
  }

  /// Checks identity before the contents it covers, then assembles the result from validated data.
  private static Shared check(
      String planId, SequencedMap<String, PlanFile> files, PlanScope scope) {
    PlanFile manifestFile = present(files, PlanPaths.MANIFEST);
    Manifest manifest = manifest(manifestFile.value(), scope);
    fingerprints(manifest, files);
    identity(planId, manifestFile.value(), manifest);

    PlanFile registry = present(files, REGISTRY);
    checkRegistry(registry.bytes());
    PlanCellLayout layout = PlanCellLayout.read(files, manifest.declared(), scope);

    if (files.containsKey(PlanPaths.DOWNGRADES)) {
      downgrades(present(files, PlanPaths.DOWNGRADES), scope);
    }
    Set<Position> floating =
        files.containsKey(PlanPaths.FLOATING)
            ? floating(present(files, PlanPaths.FLOATING))
            : Set.of();
    List<PlanReading.View> views =
        files.containsKey(PlanPaths.VIEWS) ? views(present(files, PlanPaths.VIEWS)) : List.of();

    PlanReading.Cells cells = layout.cells();
    var families =
        BlockFamily.of(
            registry.bytes(), PlanReading.Accepted.blocksOf(cells.units(), cells.confirms()));
    var plan =
        new PlanReading.Accepted(
            planId,
            manifest.dimension(),
            manifest.origin(),
            manifest.blocking(),
            cells,
            manifest.declared(),
            layout.supports(registry.value()),
            layout.staging(),
            manifest.releases(),
            floating,
            new PlanReading.PlanMetadata(families, manifest.dataFiles(), views));
    if (scope.shared() && scope.world() instanceof OpenedWorld world) {
      if (!(Registry.read(registry.bytes()) instanceof Parsed.Accepted<Registry> accepted)) {
        throw refusal(PlanReading.Stage.SCHEMA, "Invalid registry for shared cells");
      }
      var rows =
          SharedCells.read(
              world,
              plan,
              layout.contenders(),
              present(files, PlanPaths.CLAIMS).bytes(),
              accepted.value());
      return new Shared(plan, rows);
    }
    return new Shared(plan, List.of());
  }

  /// Reads `floating.json` against its schema and the order of its cells: each component from the
  /// bottom up, the components in the order of their lowest cells and no cell twice. Whether the
  /// cells float is not checked, since the plan holds no world.
  private static Set<Position> floating(PlanFile file) {
    Tree root =
        Tree.of(file.value(), PlanReading.Stage.SCHEMA.cause(), PlanPaths.FLOATING)
            .object(List.of(PlanPaths.FLOATING_ENTRIES), List.of());
    var cells = new LinkedHashSet<Position>();
    Position lowest = null;
    for (Tree component : root.member(PlanPaths.FLOATING_ENTRIES).array(1)) {
      Position previous = null;
      for (Tree entry : component.array(1)) {
        Position at = entry.position();
        Position before = previous == null ? lowest : previous;
        if ((before != null && !above(at, before)) || !cells.add(at)) {
          throw refusal(PlanReading.Stage.CELLS, PlanPaths.FLOATING + " is out of order");
        }
        if (previous == null) {
          lowest = at;
        }
        previous = at;
      }
    }

    return Collections.unmodifiableSet(cells);
  }

  /// Whether the first cell comes after the second from the bottom up.
  private static boolean above(Position first, Position second) {
    return Coordinates.BOTTOM_UP.compare(Coordinates.fromSync(first), Coordinates.fromSync(second))
        > 0;
  }

  /// Reads `views.json` against its schema and the order of its entries. Whether each entry is a
  /// view the design declared is not checked, since the plan holds no design.
  private static List<PlanReading.View> views(PlanFile file) {
    var views = new ArrayList<PlanReading.View>();
    Tree root =
        Tree.of(file.value(), PlanReading.Stage.SCHEMA.cause(), PlanPaths.VIEWS)
            .object(List.of(PlanPaths.VIEW_ENTRIES), List.of());
    var order = new Tree.Ascending();
    for (Tree entry : root.member(PlanPaths.VIEW_ENTRIES).array(1)) {
      Tree object = entry.object(VIEW_MEMBERS, List.of());
      String name = object.member("name").string(ELEMENT_NAME, NAME_RULE);
      if (LOOK.matcher(name).matches()) {
        throw entry.mismatch("must not be named top or iso");
      }

      String look = object.member("look").string(LOOK, "must be top or iso");
      Tree box = object.member("box").object(BOX_MEMBERS, List.of());
      order.accept(entry, name, "must follow the entry before it in order of name");

      views.add(
          new PlanReading.View(
              name, look, box.member("min").position(), box.member("max").position()));
    }

    return List.copyOf(views);
  }

  /// Checks `downgrades.json` against its schema and the order of its entries. What it says is read
  /// by no later stage, so whether each entry is a finding the design downgraded is not checked.
  private static void downgrades(PlanFile file, PlanScope scope) {
    Tree root =
        Tree.of(file.value(), PlanReading.Stage.SCHEMA.cause(), PlanPaths.DOWNGRADES)
            .object(List.of(PlanPaths.DOWNGRADE_ENTRIES), List.of());
    var order = new Tree.Ascending();
    for (Tree entry : root.member(PlanPaths.DOWNGRADE_ENTRIES).array(1)) {
      Tree object = entry.object(DOWNGRADE_MEMBERS, List.of());
      object.member("cause").string(ELEMENT_NAME, NAME_RULE);
      String code = object.member("code").string(CODE, "must be a finding code");
      String element = scope.element(object.member("element"));
      object.member("reason").nonEmptyString();
      // A name has no NUL, so the joined key orders by element and then code.
      String key = element + "\u0000" + code;
      order.accept(entry, key, "must follow the entry before it in order of element and then code");
    }
  }

  private static PlanFile present(Map<String, PlanFile> files, String path) {
    return Objects.requireNonNull(files.get(path), path + " was checked present");
  }

  /// Reads the manifest against its schema.
  private static Manifest manifest(JsonValue value, PlanScope scope) {
    Tree root =
        Tree.of(value, PlanReading.Stage.SCHEMA.cause(), PlanPaths.MANIFEST)
            .object(
                scope.fields(MANIFEST_MEMBERS),
                List.of(DATA_FILES, RULE_MARGIN, RELEASES, RELEASED_THROUGH));
    // The member is read for its range and kept in the plan's identity, which covers it.
    root.optional(RULE_MARGIN).ifPresent(margin -> margin.integerBetween(1, MAX_MARGIN));

    String planId = root.member("plan_id").string(PLAN_ID, "must be a plan id");
    boolean blocking = root.member("blocking").bool();
    String dimension = root.member("dimension").resourceId();
    scope.check(root, dimension);
    String model = root.member("model").string(FINGERPRINT, "must be a fingerprint");

    String snapshot = snapshotOf(root);

    Map<String, String> prints = listedFiles(root.member("files"), scope);
    Set<String> elements = elements(root.member("elements"), scope);
    PlanReading.Releases releases = releases(root, elements, scope);
    List<String> dataFiles =
        root.optional(DATA_FILES)
            .map(files -> dataFiles(files, scope.dataFiles()))
            .orElse(List.of());
    Map<String, PlanCell.Role> roles = roles(root.member("roles"));

    return new Manifest(
        planId,
        blocking,
        dimension,
        new PlanReading.Origin(model, snapshot),
        prints,
        new PlanReading.Declared(new TreeSet<>(elements), new TreeMap<>(roles)),
        releases,
        dataFiles);
  }

  /// Reads the snapshot and checks the complete `info` object. Publication can apply these same
  /// schema rules after comparing the rest of the manifest with the plan it just built.
  public static String snapshotOf(Tree manifest) {
    Tree info = manifest.member("info").object(List.of("engine", "snapshot"), List.of());
    String snapshot = info.member("snapshot").string(FINGERPRINT, "must be a fingerprint");
    Tree engine = info.member("engine").object(List.of("build"), List.of());
    engine.member("build").string(FINGERPRINT, "must be a fingerprint");
    return snapshot;
  }

  /// The fingerprint of each file the manifest lists, by path. It lists at least the order and the
  /// registry.
  private static Map<String, String> listedFiles(Tree listed, PlanScope scope) {
    if (!(listed.has(ORDER) && listed.has(REGISTRY))) {
      throw listed.mismatch("must list order.json and registry.json");
    }

    var prints = new LinkedHashMap<String, String>();
    for (Map.Entry<String, Tree> file : listed.entries().entrySet()) {
      if (!FILE_NAME.matcher(file.getKey()).matches()
          && !(scope.shared() && file.getKey().equals(PlanPaths.CLAIMS))) {
        throw file.getValue().mismatch("is not a plan file");
      }

      prints.put(file.getKey(), file.getValue().string(FINGERPRINT, "must be a fingerprint"));
    }

    return prints;
  }

  /// What the manifest declares for each role, by the role's name.
  private static Map<String, PlanCell.Role> roles(Tree listed) {
    var roles = new LinkedHashMap<String, PlanCell.Role>();
    for (Map.Entry<String, Tree> role : listed.resourceIdEntries().entrySet()) {
      Tree declared = role.getValue().object(List.of("class", "scoped"), List.of("running_water"));
      Tree spatialClass = declared.member("class");
      if (!SPATIAL_CLASSES.contains(spatialClass.string())) {
        throw spatialClass.mismatch("must be a spatial class");
      }

      roles.put(
          role.getKey(),
          new PlanCell.Role(
              role.getKey(),
              spatialClass.string(),
              declared.member("scoped").bool(),
              declared.flag("running_water")));
    }

    return roles;
  }

  /// The manifest's `releases` and `released_through`, which it has together or not at all. A
  /// release must be no element of the site, so the elements are read first.
  private static PlanReading.Releases releases(Tree root, Set<String> elements, PlanScope scope) {
    Optional<Tree> released = root.optional(RELEASES);
    List<String> names =
        released.map(listed -> releaseNames(listed, elements, scope)).orElse(List.of());

    // The point in the index's history the plan released from, in the manifest exactly when it
    // releases.
    Optional<Tree> through = root.optional(RELEASED_THROUGH);
    if (scope.shared()) {
      if (through.isPresent()) throw root.mismatch("shared releases use the before rows");
      return new PlanReading.Releases(names, 0);
    }
    if (through.isPresent() != released.isPresent()) {
      throw root.mismatch("has released_through exactly when it has releases");
    }
    long receipt = through.map(number -> number.integerBetween(1, LAST_RECEIPT)).orElse(0L);

    return new PlanReading.Releases(names, receipt);
  }

  /// The element names of the manifest, which are in strictly ascending code point order.
  private static Set<String> elements(Tree listed, PlanScope scope) {
    var names = new LinkedHashSet<String>();
    var order = new Tree.Ascending();
    for (Tree element : listed.array()) {
      String name = scope.element(element);
      order.accept(element, name, NAME_ORDER_RULE);

      names.add(name);
    }

    return names;
  }

  /// The element names of the manifest's `releases`: at least one, in strictly ascending code point
  /// order, and none of the site's elements.
  private static List<String> releaseNames(Tree listed, Set<String> elements, PlanScope scope) {
    var names = new ArrayList<String>();
    var order = new Tree.Ascending();
    for (Tree element : listed.array(1)) {
      String name = scope.element(element);
      order.accept(element, name, NAME_ORDER_RULE);
      if (elements.contains(name)) {
        throw element.mismatch("must not be an element of the assembly");
      }

      names.add(name);
    }

    return names;
  }

  /// The paths of the manifest's `data_files`: at least one, each the path of a data file, in
  /// strictly ascending code point order.
  private static List<String> dataFiles(Tree listed, Pattern pattern) {
    var paths = new ArrayList<String>();
    var order = new Tree.Ascending();
    for (Tree file : listed.array(1)) {
      String path = file.string(pattern, "must be the path of a data file");
      order.accept(file, path, "must come after the path before it in code point order");

      paths.add(path);
    }

    return paths;
  }

  /// The manifest fingerprints every file but itself, each by its bytes.
  private static void fingerprints(Manifest manifest, Map<String, PlanFile> files) {
    for (Map.Entry<String, PlanFile> file : files.entrySet()) {
      if (file.getKey().equals(PlanPaths.MANIFEST)) {
        continue;
      }

      if (!file.getValue().fingerprint().equals(manifest.files().get(file.getKey()))) {
        throw refusal(
            PlanReading.Stage.FINGERPRINTS, file.getKey() + " is not the file the manifest lists");
      }
    }

    for (String listed : manifest.files().keySet()) {
      if (!files.containsKey(listed)) {
        throw refusal(PlanReading.Stage.FINGERPRINTS, listed + " is listed but missing");
      }
    }
  }

  /// The directory is named by the plan id, which is computed from the manifest without its
  /// `plan_id` and `info`.
  private static void identity(String directoryName, JsonValue manifest, Manifest read) {
    if (!read.planId().equals(directoryName)) {
      throw refusal(PlanReading.Stage.IDENTITY, "the directory is not named by the plan id");
    }

    var members = new LinkedHashMap<>(((JsonObject) manifest).members());
    members.remove("plan_id");
    members.remove("info");

    if (!read.planId().equals(idOf(members))) {
      throw refusal(PlanReading.Stage.IDENTITY, "the plan id is not computed from the manifest");
    }
  }

  /// Uses the stored-dump schema and maps its refusal to the plan's registry file.
  private static void checkRegistry(byte[] bytes) {
    String name = StoredKind.REGISTRY.fileName(StoreReader.digest(bytes));
    if (StoreReader.read(StoredKind.REGISTRY, name, bytes)
        instanceof Reading.Refused<String> refused) {
      throw refusal(PlanReading.Stage.SCHEMA, REGISTRY + " " + refused.refusal().reason());
    }
  }
}
