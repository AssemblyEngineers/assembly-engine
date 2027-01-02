package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.SequencedMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.cells.ClaimPlan;
import org.assemblyengine.engine.plan.compose.ConfirmCell;
import org.assemblyengine.engine.plan.compose.ConflictCell;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.engine.schema.Contents;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// Builds the files of a plan directory and its plan id from the site, the cells and the stored
/// inputs.
///
/// The plan id is `p-` followed by the first 16 hex digits of the fingerprint of the manifest
/// without its `plan_id` and `info`, so it names what the plan says and what it was compiled from,
/// and the manifest fingerprints every other file.
final class PlanFiles {
  static final String MANIFEST = PlanPaths.MANIFEST;
  private static final String INFO = "info";
  private static final String REGISTRY = PlanPaths.REGISTRY;
  private static final String ORDER = PlanPaths.ORDER;

  /// A plan directory's files.
  ///
  /// @param planId the plan id, which names the directory
  /// @param files the bytes of every file by its path in the directory, as they are written
  /// @param findings the findings published with the plan, the downgraded ones and `AE5470`
  ///   included, by path, line, column, code, cause and member name, and then by message
  /// @param downgraded the findings whose severity the site's downgrade blocks changed
  /// @param snapshot the digest written to these manifest bytes, before publication can reuse an
  ///   existing manifest
  record Built(
      String planId,
      SequencedMap<String, byte[]> files,
      List<Finding> findings,
      Set<Finding> downgraded,
      Fingerprint snapshot) {}

  private PlanFiles() {}

  /// Both a built plan and a checked directory have a manifest.
  static byte[] manifest(Map<String, byte[]> files) {
    return java.util.Objects.requireNonNull(files.get(MANIFEST), "Expected a checked manifest");
  }

  /// The manifest without its `info`, which is the part of it that the plan id and the files vouch
  /// for, or nothing when the bytes are not the canonical JSON of an object.
  static Optional<JsonObject> withoutInfo(byte[] manifest) {
    if (CanonicalJson.read(manifest) instanceof ReadResult.Accepted(JsonObject object)) {
      return Optional.of(withoutInfo(object));
    }

    return Optional.empty();
  }

  static JsonObject withoutInfo(JsonObject manifest) {
    var members = new LinkedHashMap<>(manifest.members());
    members.remove(INFO);
    return new JsonObject(members);
  }

  /// What a plan is compiled from: the compiled site, the data files its members name, and the
  /// stored files it is compiled against. A class rather than a record, since the bytes of the
  /// registry dump are an array that a record should not hold.
  static final class Source {
    private final @Nullable WorldView layout;
    private final Site site;
    private final List<Site.ModelFile> data;
    private final List<Site.ModelFile> bindingFiles;
    private final String snapshot;
    private final byte[] dump;

    /// Takes ownership of the dump, which the caller must not change afterwards.
    ///
    /// @param site the compiled site
    /// @param data the data files the site's members name, each with the fingerprint of the bytes
    ///   the plan read, in the order the site names them. The model hash covers them and the
    ///   manifest lists their paths; a site that names none has no `data_files`.
    /// @param snapshot the content hash of the stored snapshot, in its `sha256:` form
    /// @param dump the bytes of the stored registry dump
    Source(Site site, List<Site.ModelFile> data, String snapshot, byte[] dump) {
      this(null, site, data, snapshot, dump);
    }

    /// The compiler keeps local names. The disk writer qualifies only typed element fields.
    Source(
        @Nullable WorldView layout,
        Site site,
        List<Site.ModelFile> data,
        String snapshot,
        byte[] dump) {
      this(layout, site, data, snapshot, dump, List.of());
    }

    /// Only the model covers binding evidence. Manifest data_files names the members' files.
    Source(
        @Nullable WorldView layout,
        Site site,
        List<Site.ModelFile> data,
        String snapshot,
        byte[] dump,
        List<Site.ModelFile> bindingFiles) {
      this.layout = layout;
      this.site = site;
      this.data = List.copyOf(data);
      this.bindingFiles = List.copyOf(bindingFiles);
      this.snapshot = snapshot;
      this.dump = dump;
    }

    Site site() {
      return site;
    }

    /// The same model proves a later write came from the exact solution being checked.
    String model() {
      var files = new ArrayList<>(site.files());
      files.addAll(bindingFiles);
      return ModelHash.of(files, data);
    }

    @Nullable WorldView layout() {
      return layout;
    }

    String element(String name) {
      return layout == null ? name : layout.scope().qualify(name);
    }

    /// Include the world and assembly in the hashed part of a new manifest.
    void identity(Map<String, JsonValue> members) {
      var world = layout;
      if (world == null) return;
      if (!site.dimension().equals(world.dimension())) {
        throw new IllegalArgumentException("The plan dimension differs from the assembly.");
      }
      members.put("format", new JsonInteger(2));
      members.put("world", new JsonString(world.world()));
      members.put("assembly", new JsonString(world.assembly()));
    }

    List<Site.ModelFile> data() {
      return data;
    }

    String snapshot() {
      return snapshot;
    }

    /// The bytes of the registry dump, which no one may change.
    byte[] dump() {
      return dump;
    }
  }

  /// What planning the source gave.
  ///
  /// @param units the planned writes in the order [WriteOrder] gives them
  /// @param staging how a plan made with `--stage` splits the units, empty for one made without it
  /// @param planned what the elements planned to
  /// @param releases the elements the plan releases; the manifest has `releases` and
  ///   `released_through` when it holds a name
  /// @param ruleMargin the manifest's `rule_margin`, when the rules gave one
  record Planning(
      List<List<WriteCell>> units,
      Optional<Staging> staging,
      CellPlanner.Planned planned,
      Releases releases,
      OptionalInt ruleMargin) {}

  /// Builds the plan of what the source planned to, by the engine build `engineBuild`, with what
  /// the site's downgrades made of its findings. The plan blocks when a finding that is not
  /// downgraded is an error. Only [CompiledPlan#files] calls this.
  static Built of(Source source, Planning planning, Downgrades downgrades, String engineBuild) {
    return build(source, planning, downgrades, engineBuild, null);
  }

  /// The ordinary serializer always qualifies local cell names. Shared cells already have their
  /// full identities, including any surviving foreign owners.
  static Built shared(
      Source source,
      Planning planning,
      Downgrades downgrades,
      String engineBuild,
      ClaimPlan claims,
      List<List<WriteCell>> units) {
    if (source.layout() != claims.acting() || planning.staging().isPresent()) {
      throw new IllegalArgumentException("Expected the same locked assembly and an unstaged plan.");
    }
    var checked =
        new Planning(
            units,
            claims.staging(),
            planning.planned(),
            planning.releases(),
            planning.ruleMargin());
    return build(source, checked, downgrades, engineBuild, claims);
  }

  /// Hash the same ordered contents for both formats, keeping coverage outside the plan.
  private static Built build(
      Source source,
      Planning planning,
      Downgrades downgrades,
      String engineBuild,
      @Nullable ClaimPlan claims) {
    Site site = source.site();
    List<Site.ModelFile> data = source.data();
    CellPlanner.Planned planned = planning.planned();
    Releases releases = planning.releases();

    // A position has at most one cell of the plan: its source's write or confirm cell, or its
    // conflict cell. So this order is strict.
    var cells = claims == null ? ordinaryCells(planned) : claims.cells();

    // The bytes of each file but the manifest, by path.
    var contents = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    contents.put(REGISTRY, source.dump());
    contents.put(ORDER, CanonicalJson.write(order(planning.units())));
    planning.staging().ifPresent(stages -> contents.put(Staging.FILE, stages.bytes()));

    // A contributor's file is listed and fingerprinted like any other, so the plan id covers it.
    contents.putAll(planned.reports());
    if (claims != null) contents.put(PlanPaths.CLAIMS, claims.bytes());

    // Listed like any other file, so the plan id covers each reason.
    downgrades
        .file()
        .ifPresent(file -> contents.put(PlanPaths.DOWNGRADES, CanonicalJson.write(file)));

    // Listed like any other file, so the plan id covers each view.
    Views.of(site).ifPresent(file -> contents.put(PlanPaths.VIEWS, CanonicalJson.write(file)));

    // What the plan showed floating, which `ae check` holds the world against. Listed like any
    // other file, so two plans that float differently never share an id.
    if (!planned.floating().isEmpty()) {
      contents.put(PlanPaths.FLOATING, CanonicalJson.write(floating(planned.floating())));
    }

    Function<String, String> qualify = claims == null ? source::element : Function.identity();
    for (Map.Entry<String, List<PlanCell>> chunk : byChunk(cells).entrySet()) {
      JsonValue file =
          new JsonArray(chunk.getValue().stream().map(cell -> cell(qualify, cell)).toList());
      contents.put(chunk.getKey(), CanonicalJson.write(file));
    }

    var prints = new LinkedHashMap<String, JsonValue>();
    for (Map.Entry<String, byte[]> file : contents.entrySet()) {
      prints.put(file.getKey(), new JsonString(Fingerprint.of(file.getValue()).text()));
    }

    // The plan id names what the plan says and what it was compiled from, so `info` is left out.
    var identity = new LinkedHashMap<String, JsonValue>();
    source.identity(identity);
    boolean blocked = downgrades.blocking() || (claims != null && claims.blocked());
    identity.put("blocking", blocked ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    identity.put("dimension", new JsonString(site.dimension()));
    identity.put("elements", elements(source));
    identity.put("files", new JsonObject(prints));
    identity.put("model", new JsonString(source.model()));
    identity.put(
        "roles",
        roles(
            claims == null
                ? cells.stream()
                    .flatMap(cell -> cell.owned().stream())
                    .map(PlanCell.Owner::role)
                    .toList()
                : List.copyOf(claims.roles().values())));

    if (!data.isEmpty()) {
      identity.put(
          "data_files",
          new JsonArray(
              data.stream().<JsonValue>map(file -> new JsonString(file.path())).toList()));
    }

    if (claims != null) {
      identity.put("features", names(Function.identity(), claims.acting().features()));
      if (!claims.releases().isEmpty()) {
        identity.put("releases", names(qualify, claims.releases()));
      }
    } else if (!releases.names().isEmpty()) {
      identity.put("releases", names(qualify, releases.names()));
      identity.put("released_through", new JsonInteger(releases.through()));
    }

    planning.ruleMargin().ifPresent(margin -> identity.put("rule_margin", new JsonInteger(margin)));
    String planId = PlanReader.idOf(identity);

    var manifest = new LinkedHashMap<>(identity);
    var snapshot = new Fingerprint(source.snapshot());
    manifest.put("plan_id", new JsonString(planId));
    manifest.put(INFO, info(snapshot.text(), engineBuild));

    var files = new LinkedHashMap<String, byte[]>();
    files.put(MANIFEST, CanonicalJson.write(new JsonObject(manifest)));
    files.putAll(contents);

    return new Built(planId, files, downgrades.findings(), downgrades.downgraded(), snapshot);
  }

  /// Combine the ordinary placement's three disjoint sets in chunk order.
  private static List<PlanCell> ordinaryCells(CellPlanner.Planned planned) {
    var cells = new ArrayList<PlanCell>(planned.cells());
    cells.addAll(planned.confirms());
    cells.addAll(planned.conflicts());
    cells.sort(PlanCell.BOTTOM_UP);
    return cells;
  }

  /// The name of each element of the site, `cells` and extension elements alike, in code point
  /// order.
  private static JsonValue elements(Source source) {
    var names = new ArrayList<String>();
    for (Site.Element element : source.site().elements()) {
      names.add(source.element(element.name()));
    }

    for (Site.Extension extension : source.site().extensions()) {
      names.add(source.element(extension.name()));
    }

    names.sort(CodePointOrder.INSTANCE);
    return new JsonArray(names.stream().map(name -> (JsonValue) new JsonString(name)).toList());
  }

  /// The content of `floating.json`: each floating component as the positions of its cells.
  private static JsonValue floating(List<List<Position>> components) {
    var listed =
        components.stream()
            .<JsonValue>map(
                component -> new JsonArray(component.stream().map(PositionJson::write).toList()))
            .toList();
    return new JsonObject(Map.of(PlanPaths.FLOATING_ENTRIES, new JsonArray(listed)));
  }

  /// Each role a cell's owner names, with the spatial class and flags it declares.
  private static JsonValue roles(List<PlanCell.Role> declarations) {
    var roles = new LinkedHashMap<String, JsonValue>();
    for (var role : declarations) {
      var declared = new LinkedHashMap<String, JsonValue>();
      declared.put("class", new JsonString(role.spatialClass()));
      declared.put("scoped", role.scoped() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
      if (role.runningWater()) {
        declared.put("running_water", JsonBoolean.TRUE);
      }

      roles.put(role.name(), new JsonObject(declared));
    }

    return new JsonObject(roles);
  }

  private static JsonValue info(String snapshot, String engineBuild) {
    var engine = new JsonObject(Map.of("build", new JsonString(engineBuild)));
    return new JsonObject(Map.of("engine", engine, "snapshot", new JsonString(snapshot)));
  }

  /// The cells grouped by the cell file that holds them, in the order the files first appear. Each
  /// group is in the order of the cells, which is the order a cell file keeps.
  private static Map<String, List<PlanCell>> byChunk(List<PlanCell> cells) {
    var groups = new LinkedHashMap<String, List<PlanCell>>();
    for (PlanCell cell : cells) {
      long cx = Math.floorDiv(cell.at().x(), Coordinates.CHUNK_SIZE);
      long cz = Math.floorDiv(cell.at().z(), Coordinates.CHUNK_SIZE);

      groups
          .computeIfAbsent("cells/c." + cx + "." + cz + ".json", _ -> new ArrayList<>())
          .add(cell);
    }

    return groups;
  }

  /// `order.json`: the units [WriteOrder] gives, in its order.
  private static JsonValue order(List<List<WriteCell>> units) {
    var positions = new ArrayList<JsonValue>();
    for (List<WriteCell> unit : units) {
      positions.add(
          new JsonArray(unit.stream().map(cell -> PositionJson.write(cell.at())).toList()));
    }

    return new JsonObject(Map.of("units", new JsonArray(positions)));
  }

  /// A `write`, `clear`, `confirm` or `conflict` cell as the object a cell file holds.
  private static JsonValue cell(Function<String, String> qualify, PlanCell cell) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("at", PositionJson.write(cell.at()));

    switch (cell) {
      case WriteCell write -> {
        // Only a co-owned cell has `co_owners`, and air is never co-owned, so a clear cell has
        // none.
        if (!write.coOwners().isEmpty()) {
          members.put("co_owners", names(qualify, write.coOwners()));
        }

        members.put("from", Contents.write(write.from()));
        // A cell set to air is a clear cell, whose kind gives its planned content, so it has no
        // `to`.
        members.put("kind", new JsonString(write.clears() ? "clear" : "write"));
        // A written cell no element owns has a null owner.
        members.put(
            "owner", write.owner().map(owner -> owner(qualify, owner)).orElse(JsonNull.NULL));

        if (!write.clears()) {
          members.put("to", Contents.write(write.to()));
        }
      }
      // A confirm cell's `from` is already what the design sets, so it has no `to`.
      case ConfirmCell confirm -> {
        members.put("from", Contents.write(confirm.from()));
        members.put("kind", new JsonString("confirm"));
        members.put("owner", owner(qualify, confirm.owner()));
      }
      // A conflict writes nothing, so it has no `from`, `to` or `owner`, and names its contenders.
      case ConflictCell conflict -> {
        members.put("elements", names(qualify, conflict.elements()));
        members.put("kind", new JsonString("conflict"));
      }
    }

    return new JsonObject(members);
  }

  /// Preserve the order of already qualified names or qualify the compiler's local names.
  private static JsonValue names(Function<String, String> qualify, List<String> names) {
    return new JsonArray(
        names.stream().map(name -> (JsonValue) new JsonString(qualify.apply(name))).toList());
  }

  /// A cell's owner as the `Owner` object of a cell file.
  private static JsonValue owner(Function<String, String> qualify, PlanCell.Owner owner) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("element", new JsonString(qualify.apply(owner.element())));
    members.put("role", new JsonString(owner.role().name()));

    return new JsonObject(members);
  }
}
