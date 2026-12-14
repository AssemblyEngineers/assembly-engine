package org.assemblyengine.engine.plan.directory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.core.PlanCell;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.WriteCell;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.Contents;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.store.NameMatch;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;

/// Reads a plan directory by the plan's id and refuses it exactly when it breaks a rule of the plan
/// directory format, so a plan whose bytes changed after it was written is never trusted. It needs
/// neither the site's design nor its stored inputs.
///
/// The reading runs in stages, each on the files of the stage before: the file names and their
/// bytes, the fingerprints the manifest lists, the plan's identity, the schemas, and the cells. A
/// rule broken at any stage aborts the reading and is caught once in [#read] as a refusal.
public final class PlanReader {
  /// What every plan id starts with, before its hexadecimal digits.
  public static final String ID_PREFIX = "p-";

  private static final String REGISTRY = PlanPaths.REGISTRY;
  private static final String ORDER = PlanPaths.ORDER;
  private static final int ID_DIGITS = 16;
  private static final int MAX_UNIT_CELLS = 4096;
  // `renders/` and `ir/` hold what the plan's fingerprints leave out.
  private static final List<String> OUTSIDE_THE_PLAN = List.of("renders/", "ir/");
  private static final Pattern CELL_FILE =
      Pattern.compile("cells/c\\.(0|-?[1-9][0-9]*)\\.(0|-?[1-9][0-9]*)\\.json");
  // A report file is `reports/` and two `Name`s of the language joined by a `.`.
  private static final Pattern REPORT_FILE =
      Pattern.compile("reports/[a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*\\.json");
  private static final Pattern PLAN_ID = Pattern.compile("p-[0-9a-f]{16}");
  private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final Pattern FILE_NAME =
      Pattern.compile(
          "registry\\.json|order\\.json|stages\\.json|downgrades\\.json|views\\.json|"
              + CELL_FILE.pattern()
              + "|"
              + REPORT_FILE.pattern());
  private static final String MAX_CELLS = "max_cells";
  private static final String STAGES = "stages";
  private static final Pattern ELEMENT_NAME = Pattern.compile("[a-z][a-z0-9_]*");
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
  // of segments that are a `Name` and optionally a `.` and an extension.
  private static final Pattern DATA_FILE =
      Pattern.compile(
          "(\\.ae/libraries/[0-9a-f]{64}/)?data/[a-z][a-z0-9_]*(\\.[a-z0-9_]+)?"
              + "(/[a-z][a-z0-9_]*(\\.[a-z0-9_]+)?)*");
  private static final String RELEASES = "releases";
  private static final String RELEASED_THROUGH = "released_through";
  // The highest receipt number, of `r-999999999999`.
  private static final long LAST_RECEIPT = 999_999_999_999L;
  // Margins are 1 to 16 face steps.
  private static final long MAX_MARGIN = 16;
  private static final String CO_OWNERS = "co_owners";
  private static final Comparator<Position> YZX =
      Comparator.comparingLong(Position::y)
          .thenComparingLong(Position::z)
          .thenComparingLong(Position::x);

  private PlanReader() {}

  /// A file of the plan: the fingerprint of its bytes and the canonical JSON value they hold.
  private record PlanFile(String fingerprint, JsonValue value) {}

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
    String relative = PlanPaths.directory(planId);
    Path directory = site.resolve(relative);

    if (!Files.isDirectory(directory)) {
      return new Reading.Refused<>(
          refusalValue(PlanReading.Stage.UNKNOWN, relative + " is not a directory"));
    }
    Map<String, byte[]> raw = rawFiles(directory, relative);

    try {
      return new Reading.Accepted<>(check(planId, raw, readFiles(raw)));
    } catch (Abort e) {
      return new Reading.Refused<>(e.refusal());
    }
  }

  /// Finds the plan directory of the site's `.ae/plans/` whose id starts with `p-` and the prefix's
  /// digits, the way a stored file is found by a prefix of its digest. Only a directory named by a
  /// plan id counts, so a file or a copy of a plan beside it neither is found nor makes a prefix,
  /// or the plan's own id, ambiguous. It opens no plan file, so the plan found is not yet read.
  public static NameMatch find(Path site, DigestPrefix prefix) throws EngineIoException {
    try {
      return NameMatch.find(
          site.resolve(PlanPaths.PLANS),
          prefix,
          ID_PREFIX,
          "",
          entry ->
              Files.isDirectory(entry)
                  && PLAN_ID.matcher(entry.getFileName().toString()).matches());
    } catch (IOException e) {
      throw new EngineIoException(PlanPaths.PLANS, "listing the plans", e);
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

  /// The id of the plan whose manifest has these members besides `plan_id` and `info`: `p-` and the
  /// first 16 hexadecimal digits of their fingerprint.
  public static String idOf(Map<String, JsonValue> identity) {
    return ID_PREFIX + Fingerprint.of(new JsonObject(identity)).digits().substring(0, ID_DIGITS);
  }

  /// The bytes of the files of the plan by path, in code point order, outside `renders/` and `ir/`.
  private static Map<String, byte[]> rawFiles(Path directory, String relative)
      throws EngineIoException {
    var raw = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    try {
      for (Path file : DirectoryTree.paths(directory)) {
        String path = SiteDirectory.relative(directory, file);
        if (!Files.isRegularFile(file) || OUTSIDE_THE_PLAN.stream().anyMatch(path::startsWith)) {
          continue;
        }

        try {
          raw.put(path, Files.readAllBytes(file));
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
  private static Map<String, PlanFile> readFiles(Map<String, byte[]> raw) {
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

      boolean named = path.equals(PlanPaths.MANIFEST) || FILE_NAME.matcher(path).matches();
      if (!named) {
        throw refusal(PlanReading.Stage.FILES, path + " is not a file of a plan");
      }

      byte[] bytes = file.getValue();
      files.put(path, new PlanFile(Fingerprint.of(bytes).text(), canonical(path, bytes)));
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
      return new Reading.Accepted<>(new PlanFile(Fingerprint.of(bytes).text(), object));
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

  /// Checks the stages after the files, each on the files of the stage before.
  private static PlanReading.Accepted check(
      String planId, Map<String, byte[]> raw, Map<String, PlanFile> files) {
    PlanFile manifestFile = present(files, PlanPaths.MANIFEST);
    Manifest manifest = manifest(manifestFile.value());
    fingerprints(manifest, files);
    identity(planId, manifestFile.value(), manifest);

    byte[] registryBytes =
        Objects.requireNonNull(raw.get(REGISTRY), "the registry was checked present");
    registry(registryBytes);
    JsonValue registry = present(files, REGISTRY).value();

    PlanCells planCells = readCells(files, manifest.declared());
    checkOwnership(planCells);
    PlanReading.Cells cells = orderedCells(present(files, ORDER), planCells);

    Optional<Staging> staging =
        files.containsKey(Staging.FILE)
            ? Optional.of(staging(present(files, Staging.FILE), cells.units()))
            : Optional.empty();
    if (files.containsKey(PlanPaths.DOWNGRADES)) {
      downgrades(present(files, PlanPaths.DOWNGRADES));
    }
    List<PlanReading.View> views =
        files.containsKey(PlanPaths.VIEWS) ? views(present(files, PlanPaths.VIEWS)) : List.of();

    return new PlanReading.Accepted(
        planId,
        manifest.dimension(),
        manifest.origin(),
        manifest.blocking(),
        cells,
        BlockFamily.of(
            registryBytes, PlanReading.Accepted.blocksOf(cells.units(), cells.confirms())),
        manifest.declared(),
        supportProjection(
            registry,
            planCells.writes(),
            cells.units(),
            staging.map(Staging::stages).orElse(List.of())),
        staging,
        manifest.releases(),
        manifest.dataFiles(),
        views);
  }

  /// The cells the plan applies in the order of `order.json`, with its confirms, conflicts and
  /// owners.
  private static PlanReading.Cells orderedCells(PlanFile order, PlanCells cells) {
    return new PlanReading.Cells(
        units(order, cells.writes()),
        cells.confirms(),
        cells.conflicts(),
        cells.owners(),
        cells.coOwners());
  }

  /// The supports of the whole request and of each stage's request.
  private static PlanReading.Supports supportProjection(
      JsonValue registry,
      Map<Position, Cell> writes,
      List<List<Cell>> units,
      List<Integer> stages) {
    return new PlanReading.Supports(
        supports(registry, writes), stageSupports(registry, units, stages));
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

  /// The supports of each stage's request: those of the cells of the stage's units that are no
  /// position of the stage's own cells, so a support that is a cell of another stage is one. A plan
  /// without stages has none.
  private static List<List<Position>> stageSupports(
      JsonValue registry, List<List<Cell>> units, List<Integer> stages) {
    var supports = new ArrayList<List<Position>>();
    int next = 0;
    for (int count : stages) {
      var cells = new LinkedHashMap<Position, Cell>();
      for (List<Cell> unit : units.subList(next, next + count)) {
        for (Cell cell : unit) {
          cells.put(cell.at(), cell);
        }
      }

      supports.add(supports(registry, cells));
      next += count;
    }

    return List.copyOf(supports);
  }

  /// Reads `stages.json` against its schema, checking that its stages add up to the units and that
  /// none holds more than `max_cells` cells. How the units were split and how many request bytes a
  /// stage has are not checked.
  private static Staging staging(PlanFile file, List<List<Cell>> units) {
    int maxCells;
    // The schema bounds a count only from below, so a count is read as a long.
    var counts = new ArrayList<Long>();
    Tree root =
        Tree.of(file.value(), PlanReading.Stage.SCHEMA.cause(), Staging.FILE)
            .object(List.of(MAX_CELLS, STAGES), List.of());
    maxCells = (int) root.member(MAX_CELLS).integerBetween(Staging.MIN_CELLS, Staging.MAX_CELLS);
    for (Tree stage : root.member(STAGES).array()) {
      counts.add(stage.integerBetween(1, Long.MAX_VALUE));
    }

    var stages = new ArrayList<Integer>();
    int next = 0;
    for (long count : counts) {
      if (count > units.size() - next) {
        throw refusal(PlanReading.Stage.CELLS, Staging.FILE + " does not add up to the units");
      }

      long cells = 0;
      for (List<Cell> unit : units.subList(next, next + (int) count)) {
        cells += unit.size();
      }

      if (cells > maxCells) {
        throw refusal(
            PlanReading.Stage.CELLS, Staging.FILE + " has a stage of more than max_cells cells");
      }

      next += (int) count;
      stages.add((int) count);
    }

    if (next != units.size()) {
      throw refusal(PlanReading.Stage.CELLS, Staging.FILE + " does not add up to the units");
    }

    return new Staging(maxCells, stages);
  }

  /// Checks `downgrades.json` against its schema and the order of its entries. What it says is read
  /// by no later stage, so whether each entry is a finding the design downgraded is not checked.
  private static void downgrades(PlanFile file) {
    Tree root =
        Tree.of(file.value(), PlanReading.Stage.SCHEMA.cause(), PlanPaths.DOWNGRADES)
            .object(List.of(PlanPaths.DOWNGRADE_ENTRIES), List.of());
    var order = new Tree.Ascending();
    for (Tree entry : root.member(PlanPaths.DOWNGRADE_ENTRIES).array(1)) {
      Tree object = entry.object(DOWNGRADE_MEMBERS, List.of());
      object.member("cause").string(ELEMENT_NAME, NAME_RULE);
      String code = object.member("code").string(CODE, "must be a finding code");
      String element = object.member("element").string(ELEMENT_NAME, NAME_RULE);
      object.member("reason").nonEmptyString();
      // A name has no NUL, so the joined key orders by element and then code.
      String key = element + "\u0000" + code;
      order.accept(entry, key, "must follow the entry before it in order of element and then code");
    }
  }

  /// The support of each write cell's `to` that is no write cell's position, once each, ascending
  /// by y, then z, then x. A block's support is the cell next to it in the direction of the first
  /// rule of its family's `support` trait whose `when` its properties hold, and it has none when
  /// the registry does not list the block or no rule holds. The registry matches its schema and no
  /// more, and a plan is refused for no other reason, so a rule that names a property the block
  /// lacks is read as one that no state holds, where `Registry.read` would refuse the dump.
  private static List<Position> supports(JsonValue registry, Map<Position, Cell> cells) {
    Tree blocks = Tree.of(registry, PlanReading.Stage.SCHEMA.cause(), REGISTRY).member("blocks");
    var supports = new TreeSet<Position>(YZX);

    for (Cell cell : cells.values()) {
      Content write = cell.write();
      blocks
          .optional(write.block())
          .flatMap(block -> block.member("traits").optional("support"))
          .flatMap(rules -> supportOf(rules, write.properties()))
          .map(direction ->
              new Position(
                  cell.at().x() + direction.dx(),
                  cell.at().y() + direction.dy(),
                  cell.at().z() + direction.dz()))
          .filter(at -> !cells.containsKey(at))
          .ifPresent(supports::add);
    }

    return List.copyOf(supports);
  }

  /// The direction of the first rule whose `when` the properties of a state hold.
  private static Optional<Registry.Direction> supportOf(
      Tree rules, Map<String, String> properties) {
    for (Tree rule : rules.array()) {
      boolean holds = true;
      for (Map.Entry<String, Tree> when : rule.member("when").entries().entrySet()) {
        holds &= when.getValue().string().equals(properties.get(when.getKey()));
      }

      if (holds) {
        String name = rule.member("direction").string();
        return Arrays.stream(Registry.Direction.values())
            .filter(direction -> direction.name().toLowerCase(Locale.ROOT).equals(name))
            .findFirst();
      }
    }

    return Optional.empty();
  }

  private static PlanFile present(Map<String, PlanFile> files, String path) {
    return Objects.requireNonNull(files.get(path), path + " was checked present");
  }

  /// Reads the manifest against its schema.
  private static Manifest manifest(JsonValue value) {
    Tree root =
        Tree.of(value, PlanReading.Stage.SCHEMA.cause(), PlanPaths.MANIFEST)
            .object(MANIFEST_MEMBERS, List.of(DATA_FILES, RULE_MARGIN, RELEASES, RELEASED_THROUGH));
    // The member is read for its range and kept in the plan's identity, which covers it.
    root.optional(RULE_MARGIN).ifPresent(margin -> margin.integerBetween(1, MAX_MARGIN));

    String planId = root.member("plan_id").string(PLAN_ID, "must be a plan id");
    boolean blocking = root.member("blocking").bool();
    String dimension = root.member("dimension").resourceId();
    String model = root.member("model").string(FINGERPRINT, "must be a fingerprint");

    Tree info = root.member("info").object(List.of("engine", "snapshot"), List.of());
    String snapshot = info.member("snapshot").string(FINGERPRINT, "must be a fingerprint");
    Tree engine = info.member("engine").object(List.of("build"), List.of());
    engine.member("build").string(FINGERPRINT, "must be a fingerprint");

    Map<String, String> prints = listedFiles(root.member("files"));
    Set<String> elements = elements(root.member("elements"));
    PlanReading.Releases releases = releases(root, elements);
    List<String> dataFiles = root.optional(DATA_FILES).map(PlanReader::dataFiles).orElse(List.of());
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

  /// The fingerprint of each file the manifest lists, by path. It lists at least the order and the
  /// registry.
  private static Map<String, String> listedFiles(Tree listed) {
    if (!(listed.has(ORDER) && listed.has(REGISTRY))) {
      throw listed.mismatch("must list order.json and registry.json");
    }

    var prints = new LinkedHashMap<String, String>();
    for (Map.Entry<String, Tree> file : listed.entries().entrySet()) {
      if (!FILE_NAME.matcher(file.getKey()).matches()) {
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
      Tree declared = role.getValue().object(List.of("class", "scoped"), List.of());
      Tree spatialClass = declared.member("class");
      if (!SPATIAL_CLASSES.contains(spatialClass.string())) {
        throw spatialClass.mismatch("must be a spatial class");
      }

      roles.put(
          role.getKey(),
          new PlanCell.Role(
              role.getKey(), spatialClass.string(), declared.member("scoped").bool()));
    }

    return roles;
  }

  /// The manifest's `releases` and `released_through`, which it has together or not at all. A
  /// release must be no element of the site, so the elements are read first.
  private static PlanReading.Releases releases(Tree root, Set<String> elements) {
    Optional<Tree> released = root.optional(RELEASES);
    List<String> names = released.map(listed -> releaseNames(listed, elements)).orElse(List.of());

    // The point in the index's history the plan released from, in the manifest exactly when it
    // releases.
    Optional<Tree> through = root.optional(RELEASED_THROUGH);
    if (through.isPresent() != released.isPresent()) {
      throw root.mismatch("has released_through exactly when it has releases");
    }
    long receipt = through.map(number -> number.integerBetween(1, LAST_RECEIPT)).orElse(0L);

    return new PlanReading.Releases(names, receipt);
  }

  /// The element names of the manifest, which are in strictly ascending code point order.
  private static Set<String> elements(Tree listed) {
    var names = new LinkedHashSet<String>();
    var order = new Tree.Ascending();
    for (Tree element : listed.array()) {
      String name = element.string(ELEMENT_NAME, "must be an element name");
      order.accept(element, name, NAME_ORDER_RULE);

      names.add(name);
    }

    return names;
  }

  /// The element names of the manifest's `releases`: at least one, in strictly ascending code point
  /// order, and none of the site's elements.
  private static List<String> releaseNames(Tree listed, Set<String> elements) {
    var names = new ArrayList<String>();
    var order = new Tree.Ascending();
    for (Tree element : listed.array(1)) {
      String name = element.string(ELEMENT_NAME, "must be an element name");
      order.accept(element, name, NAME_ORDER_RULE);
      if (elements.contains(name)) {
        throw element.mismatch("must not be an element of the site");
      }

      names.add(name);
    }

    return names;
  }

  /// The paths of the manifest's `data_files`: at least one, each the path of a data file, in
  /// strictly ascending code point order.
  private static List<String> dataFiles(Tree listed) {
    var paths = new ArrayList<String>();
    var order = new Tree.Ascending();
    for (Tree file : listed.array(1)) {
      String path = file.string(DATA_FILE, "must be the path of a data file");
      order.accept(file, path, "must come after the path before it in code point order");

      paths.add(path);
    }

    return paths;
  }

  /// Checks the manifest against contenders and co-owners first, recorded owner problems second,
  /// and finally roles that no owner names.
  private static void checkOwnership(PlanCells cells) {
    PlanReading.Declared declared = cells.declared();
    for (String element : cells.referencedElements()) {
      if (!declared.elements().contains(element)) {
        throw refusal(PlanReading.Stage.CELLS, "a cell names " + element + ", no element");
      }
    }

    if (!cells.ownerProblems().isEmpty()) {
      throw refusal(PlanReading.Stage.CELLS, cells.ownerProblems().getFirst());
    }

    var roles = new LinkedHashSet<String>();
    for (PlanCell.Owner owner : cells.owners().values()) {
      roles.add(owner.role().name());
    }

    if (!roles.equals(declared.roles().keySet())) {
      throw refusal(PlanReading.Stage.CELLS, "the manifest lists a role no owner names");
    }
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

  /// The registry dump is a stored registry dump.
  private static void registry(byte[] bytes) {
    String name = StoredKind.REGISTRY.fileName(StoreReader.digest(bytes));
    if (StoreReader.read(StoredKind.REGISTRY, name, bytes)
        instanceof Reading.Refused<String> refused) {
      throw refusal(PlanReading.Stage.SCHEMA, REGISTRY + " " + refused.refusal().reason());
    }
  }

  /// The kind a cell says it is, with the members the schema gives a cell of that kind.
  private enum CellKind {
    WRITE,
    CLEAR,
    CONFIRM,
    CONFLICT;

    /// The kind a cell's `kind` member names.
    static CellKind of(Tree kind) {
      return switch (kind.string()) {
        case "write" -> WRITE;
        case "clear" -> CLEAR;
        case "confirm" -> CONFIRM;
        case "conflict" -> CONFLICT;
        default -> throw kind.mismatch("must be write, clear, confirm or conflict");
      };
    }

    /// Refuses a cell that lacks a member of its kind or has one outside it.
    void checkMembers(Tree cell) {
      switch (this) {
        case WRITE -> cell.object(List.of("at", "from", "kind", "owner", "to"), List.of(CO_OWNERS));
        // A clear cell and a confirm cell have the same members, and differ in the owner they
        // allow.
        case CLEAR, CONFIRM -> cell.object(List.of("at", "from", "kind", "owner"), List.of());
        case CONFLICT -> cell.object(List.of("at", "elements", "kind"), List.of());
      }
    }
  }

  /// A cell whose members match its schema, before checking its chunk or the manifest.
  private sealed interface CellEntry {
    /// The position used to check chunk membership and detect duplicate entries across cell kinds.
    Position at();

    /// A write or clear cell, which share the same transaction shape once the content is read.
    record Written(Cell cell, Optional<CellOwner> owner) implements CellEntry {
      @Override
      public Position at() {
        return cell.at();
      }
    }

    /// A cell whose content the named owner adopts in place.
    record Confirmed(Position at, Content from, CellOwner owner) implements CellEntry {}

    /// A cell whose contenders prevent it from appearing in a write unit.
    record Conflict(Position at, List<String> contenders) implements CellEntry {}
  }

  /// An owner and its co-owners, with element and role names as written in the cell file.
  private record CellOwner(String element, String roleName, List<String> coOwners) {}

  /// Collects writes, owners, co-owners, confirms and conflicts in the order cells are read.
  /// Referenced elements and owner problems retain that order so [#checkOwnership] can report the
  /// first problem after all cell files pass their schema and chunk checks.
  private record PlanCells(
      PlanReading.Declared declared,
      Map<Position, Cell> writes,
      Map<Position, PlanCell.Owner> owners,
      Map<Position, List<String>> coOwners,
      List<PlanReading.Confirm> confirms,
      List<Position> conflicts,
      Set<String> referencedElements,
      List<String> ownerProblems) {
    /// Nothing read yet, against what the manifest declares.
    PlanCells(PlanReading.Declared declared) {
      this(
          declared,
          new LinkedHashMap<>(),
          new LinkedHashMap<>(),
          new LinkedHashMap<>(),
          new ArrayList<>(),
          new ArrayList<>(),
          new LinkedHashSet<>(),
          new ArrayList<>());
    }

    /// Collects a parsed cell for the ownership and write order checks.
    void add(CellEntry entry) {
      switch (entry) {
        case CellEntry.Written(var write, var owner) -> {
          owner.ifPresent(cellOwner -> recordOwner(write.at(), cellOwner));
          writes.put(write.at(), write);
        }
        case CellEntry.Confirmed(var at, var from, var owner) -> {
          recordOwner(at, owner);
          confirms.add(new PlanReading.Confirm(at, from, owner.element()));
        }
        case CellEntry.Conflict(var at, var contenders) -> {
          conflicts.add(at);
          referencedElements.addAll(contenders);
        }
      }
    }

    /// Resolves an owner against the manifest and retains any problem for the ownership check.
    private void recordOwner(Position at, CellOwner owner) {
      PlanCell.Role role = declared.roles().get(owner.roleName());
      if (!declared.elements().contains(owner.element())) {
        ownerProblems.add("a cell is owned by " + owner.element() + ", no element");
      } else if (role == null) {
        ownerProblems.add("a cell is owned under " + owner.roleName() + ", no listed role");
      } else {
        owners.put(at, new PlanCell.Owner(owner.element(), role));
      }

      if (!owner.coOwners().isEmpty()) {
        coOwners.put(at, owner.coOwners());
        referencedElements.addAll(owner.coOwners());
      }
    }
  }

  /// Reads every cell file against its schema and checks that its cells are in the chunk its name
  /// gives and in ascending order.
  private static PlanCells readCells(Map<String, PlanFile> files, PlanReading.Declared declared) {
    var cells = new PlanCells(declared);
    for (Map.Entry<String, PlanFile> file : files.entrySet()) {
      Matcher name = CELL_FILE.matcher(file.getKey());
      if (!name.matches()) {
        continue;
      }

      var positions = new ArrayList<Position>();
      for (Tree node :
          Tree.of(file.getValue().value(), PlanReading.Stage.SCHEMA.cause(), file.getKey())
              .array(1)) {
        CellEntry entry = readCell(node);
        cells.add(entry);
        positions.add(entry.at());
      }
      inOrderInChunk(file.getKey(), name, positions);
    }

    return cells;
  }

  /// Reads the kind and member set before the position, then the owner and content or the
  /// conflict's contenders, so the first invalid member is deterministic.
  private static CellEntry readCell(Tree node) {
    CellKind kind = CellKind.of(node.member("kind"));
    kind.checkMembers(node);
    Position at = node.member("at").position();

    return switch (kind) {
      case WRITE -> readWrite(node, at);
      case CLEAR -> readClear(node, at);
      case CONFIRM -> readConfirm(node, at);
      case CONFLICT -> new CellEntry.Conflict(at, names(node.member("elements"), 2));
    };
  }

  /// A write cell has a `to` that is not air, an owner or null, and may have `co_owners`.
  private static CellEntry.Written readWrite(Tree node, Position at) {
    Optional<CellOwner> owner = readOwner(node);
    Content from = Contents.read(node.member("from"));
    Tree to = node.member("to");
    Content written = Contents.read(to);
    // A cell the plan sets to air is a clear cell, so a write cell's `to` is never air.
    if (written.equals(WriteCell.AIR)) {
      throw to.mismatch("must not be air, which a clear cell writes");
    }

    return new CellEntry.Written(new Cell(at, from, written), owner);
  }

  /// A clear cell has no `to`, since it writes air, and has an owner or null and no `co_owners`.
  private static CellEntry.Written readClear(Tree node, Position at) {
    Optional<CellOwner> owner = readOwner(node);
    Content from = Contents.read(node.member("from"));

    return new CellEntry.Written(new Cell(at, from, WriteCell.AIR), owner);
  }

  /// A confirm cell has no `to` and always an owner.
  private static CellEntry.Confirmed readConfirm(Tree node, Position at) {
    CellOwner owner =
        readOwner(node).orElseThrow(() -> node.member("owner").mismatch("must be an owner"));
    Content from = Contents.read(node.member("from"));

    return new CellEntry.Confirmed(at, from, owner);
  }

  /// Reads co-owners before the owner's own members. A cell needs an owner to have co-owners.
  private static Optional<CellOwner> readOwner(Tree node) {
    Tree owner = node.member("owner");
    if (owner.value() == JsonNull.NULL) {
      node.optional(CO_OWNERS)
          .ifPresent(coOwners -> {
            throw coOwners.mismatch("must be absent from a cell with no owner");
          });
      return Optional.empty();
    }

    List<String> coOwners =
        node.optional(CO_OWNERS).map(listed -> names(listed, 1)).orElse(List.of());
    owner.object(List.of("element", "role"), List.of());
    String element = owner.member("element").string(ELEMENT_NAME, "must be an element name");
    String roleName = owner.member("role").resourceId();

    return Optional.of(new CellOwner(element, roleName, coOwners));
  }

  /// An array of at least `minimum` element names, no two of them equal.
  private static List<String> names(Tree node, int minimum) {
    var names = new ArrayList<String>();
    for (Tree name : node.array(minimum)) {
      String read = name.string(ELEMENT_NAME, "must be an element name");
      if (names.contains(read)) {
        throw name.mismatch("must not repeat a name");
      }

      names.add(read);
    }

    return names;
  }

  /// The cells of a file are in the chunk its name gives and strictly ascending by y, then z, then
  /// x.
  private static void inOrderInChunk(String file, Matcher name, List<Position> positions) {
    long cx;
    long cz;
    try {
      cx = Long.parseLong(name.group(1));
      cz = Long.parseLong(name.group(2));
    } catch (NumberFormatException _) {
      throw refusal(PlanReading.Stage.FILES, file + " names a chunk beyond the integers");
    }

    for (int i = 0; i < positions.size(); i++) {
      Position at = positions.get(i);
      if (Math.floorDiv(at.x(), Coordinates.CHUNK_SIZE) != cx
          || Math.floorDiv(at.z(), Coordinates.CHUNK_SIZE) != cz) {
        throw refusal(PlanReading.Stage.CELLS, file + " holds a cell outside its chunk");
      }
      if (i > 0 && YZX.compare(positions.get(i - 1), at) >= 0) {
        throw refusal(PlanReading.Stage.CELLS, file + " is not in ascending order");
      }
    }
  }

  /// Reads `order.json` against its schema and returns the write cells as units, checking that the
  /// units hold each write cell exactly once and no other position.
  private static List<List<Cell>> units(PlanFile file, Map<Position, Cell> cells) {
    var units = new ArrayList<List<Cell>>();
    var seen = new LinkedHashSet<Position>();
    Tree root =
        Tree.of(file.value(), PlanReading.Stage.SCHEMA.cause(), ORDER)
            .object(List.of("units"), List.of());

    for (Tree unit : root.member("units").array()) {
      List<Tree> members = unit.array(1);
      if (members.size() > MAX_UNIT_CELLS) {
        throw unit.mismatch("must hold at most 4096 cells");
      }

      var cellsOfUnit = new ArrayList<Cell>();
      for (Tree member : members) {
        cellsOfUnit.add(unitCell(member, cells, seen));
      }
      units.add(cellsOfUnit);
    }

    if (seen.size() != cells.size()) {
      throw refusal(PlanReading.Stage.CELLS, ORDER + " does not hold every cell");
    }

    return units;
  }

  /// The plan's cell at a position of a unit, which no earlier unit held.
  private static Cell unitCell(Tree node, Map<Position, Cell> cells, Set<Position> seen) {
    Position at = node.position();
    Cell cell = cells.get(at);
    if (cell == null) {
      throw refusal(PlanReading.Stage.CELLS, ORDER + " holds a position that is no write cell");
    }

    if (!seen.add(at)) {
      throw refusal(PlanReading.Stage.CELLS, ORDER + " holds a position twice");
    }

    return cell;
  }
}
