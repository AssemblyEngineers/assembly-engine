package org.assemblyengine.workspace;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.RowSource;
import org.assemblyengine.engine.core.ScalarText;
import org.assemblyengine.engine.core.SourceChain;
import org.assemblyengine.engine.core.SourceRange;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;

/// The retained checkpoint value shared by compile processes and the front.
public final class CheckpointCodec {
  private static final JsonInteger FORMAT = new JsonInteger(1);

  private CheckpointCodec() {}

  /// An individual checkpoint value cannot be represented as a Base64 string.
  public static final class ResourceFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /// Records an output that exceeds the indexed representation.
    public ResourceFailure() {
      super("checkpoint Base64 output exceeds the indexed representation");
    }
  }

  /// Checks the padded output length without allocating its bytes.
  static int checkedBase64Length(int length) {
    long encoded = ((long) length + 2) / 3 * 4;
    if (encoded > Integer.MAX_VALUE) {
      throw new ResourceFailure();
    }
    return (int) encoded;
  }

  private static String encode(byte[] bytes) {
    checkedBase64Length(bytes.length);
    return Base64.getEncoder().encodeToString(bytes);
  }

  /// Old captures cannot distinguish a shared value token from its callers.
  public static boolean supported(JsonValue value) {
    return value instanceof JsonObject snapshot && FORMAT.equals(snapshot.members().get("format"));
  }

  /// Reads the registered aspect facts without decoding the retained elements and archive bytes.
  public static Optional<EditorResult.Aspects> aspects(JsonObject snapshot) {
    if (!supported(snapshot)) return Optional.empty();
    if (snapshot.members().get("metadata") instanceof JsonObject metadata) {
      return RestartMetadata.readAspects(metadata);
    }
    return Optional.empty();
  }

  /// Reads the checked openings without decoding the retained archives.
  public static SocketFacts.Batch sockets(JsonObject snapshot) {
    if (!supported(snapshot)) return SocketFacts.Batch.UNAVAILABLE;
    if (snapshot.members().get("metadata") instanceof JsonObject metadata) {
      return RestartMetadata.readSockets(metadata);
    }
    return SocketFacts.Batch.UNAVAILABLE;
  }

  /// A bound snapshot: its identity, versions, sources, and each element with its runs. An
  /// element's cells are left out, since once the runs are taken from them nothing reads them, and
  /// the runs hold the same cells in far fewer entries. The sources are base64, so their bytes come
  /// back exactly.
  public static JsonObject write(BoundSnapshot snapshot) {
    var versions = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    snapshot.versions().forEach((path, version) -> versions.put(path, new JsonInteger(version)));
    var sources = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    snapshot
        .sources()
        .forEach((path, source) -> sources.put(path, new JsonString(encode(source.bytes()))));
    List<JsonValue> elements = snapshot.elements().stream().map(CheckpointCodec::entry).toList();
    var result =
        new LinkedHashMap<String, JsonValue>(
            Map.of(
                "compile",
                    snapshot.compile().<JsonValue>map(JsonInteger::new).orElse(JsonNull.NULL),
                "elements", new JsonArray(elements),
                "format", FORMAT,
                "id", new JsonString(snapshot.id()),
                "inputs",
                    snapshot
                        .inputs()
                        .<JsonValue>map(inputs ->
                            new JsonArray(inputs.stream().map(CheckpointCodec::input).toList()))
                        .orElse(JsonNull.NULL),
                "metadata",
                    snapshot
                        .metadata()
                        .<JsonValue>map(RestartMetadata::write)
                        .orElse(JsonNull.NULL),
                "settings",
                    new JsonArray(
                        snapshot.settings().stream().map(CheckpointCodec::setting).toList()),
                "sources", new JsonObject(sources),
                "versions", new JsonObject(versions)));
    switch (snapshot.availability()) {
      case BoundSnapshot.Unknown _ -> {}
      case BoundSnapshot.Unlowered _ ->
          result.put("design", new JsonObject(Map.of("tag", new JsonString("unlowered"))));
      case BoundSnapshot.Ready ready ->
          result.put(
              "design",
              new JsonObject(
                  Map.of(
                      "tag", new JsonString("ready"),
                      "recipe",
                          new JsonString(encode(Engine.encodeDesignRecipe(ready.recipe()))))));
    }
    snapshot.registeredLoad().ifPresent(load -> result.put("registeredLoad", registeredLoad(load)));
    snapshot.authoring().ifPresent(capture -> result.put("authoring", authoring(capture)));
    snapshot.blocking().ifPresent(found -> result.put("blocking", blocking(found)));
    return new JsonObject(result);
  }

  /// What the compile found. A finding's cells are left out, since nothing that reads a finding of
  /// a checkpoint shows them, and they can outnumber the rest of the finding.
  private static JsonValue blocking(EditorResult.Blocking blocking) {
    return new JsonObject(
        Map.of(
            "lowered",
            blocking.lowered() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
            "findings",
            new JsonArray(blocking.findings().stream().map(CheckpointCodec::finding).toList())));
  }

  /// A finding's parts, from which its message and standing follow.
  private static JsonValue finding(Finding finding) {
    var members = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    members.put("code", new JsonString(finding.code().name()));
    members.put("cause", new JsonString(finding.cause().name()));
    if (!finding.marks().isEmpty()) {
      members.put(
          "marks", new JsonArray(finding.marks().stream().map(CheckpointCodec::origin).toList()));
    }
    switch (finding.place()) {
      case Place.None _ -> {}
      case Place.WholeFile file -> members.put("path", scalarString(file.path()));
      case Place.Position at -> {
        members.put("path", scalarString(at.path()));
        members.put("line", new JsonInteger(at.line()));
        members.put("column", new JsonInteger(at.column()));
      }
    }
    switch (finding) {
      case Finding.Plain plain -> {
        members.put("expectation", scalarString(plain.expectation()));
        if (!plain.advice().isEmpty()) members.put("advice", scalarString(plain.advice()));
      }
      case Finding.Named named -> {
        members.put("name", scalarString(named.name()));
        members.put("reason", scalarString(named.reason()));
        members.put("propagation", new JsonString(named.propagation().name()));
      }
    }
    return new JsonObject(members);
  }

  /// A text of a finding as a JSON string can hold it. A component's texts are replaced where the
  /// Engine takes them over, and a checkpoint cannot afford to stop on one that is not.
  private static JsonString scalarString(String text) {
    return new JsonString(ScalarText.replaced(text));
  }

  /// The files and digests held for authoring calls.
  private static JsonValue authoring(EditorResult.AuthoringCapture capture) {
    var paths = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    capture
        .files()
        .forEach((name, members) -> {
          var values = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
          members.forEach((member, path) -> values.put(member, new JsonString(path)));
          paths.put(name, new JsonObject(values));
        });
    var result =
        new LinkedHashMap<String, JsonValue>(
            Map.of(
                "data",
                sources(capture.data()),
                "files",
                new JsonObject(paths),
                "own",
                sources(capture.own()),
                "named",
                sources(capture.named())));
    capture
        .constraints()
        .ifPresent(constraints -> {
          var protections = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
          constraints.protections().forEach((name, value) -> protections.put(name, box(value)));
          var held =
              new LinkedHashMap<String, JsonValue>(
                  Map.of(
                      "bounds",
                      box(constraints.bounds()),
                      "protections",
                      new JsonObject(protections)));
          constraints.world().ifPresent(world -> held.put("world", world(world)));
          constraints.registry().ifPresent(registry -> held.put("registry", registry(registry)));
          if (!constraints.allows().isEmpty()) held.put("allows", allows(constraints.allows()));
          result.put("constraints", new JsonObject(held));
        });
    return new JsonObject(result);
  }

  /// Writes the names each protection allows in code point order, so that equal bindings have equal
  /// bytes.
  private static JsonValue allows(Map<String, Set<String>> allows) {
    var written = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    allows.forEach((protection, elements) -> {
      var names = new TreeSet<String>(CodePointOrder.INSTANCE);
      names.addAll(elements);
      written.put(
          protection, new JsonArray(names.stream().<JsonValue>map(JsonString::new).toList()));
    });

    return new JsonObject(written);
  }

  /// Writes the explicit selected or absent registry.
  private static JsonValue registry(EditorResult.RegistrySelection registry) {
    return switch (registry) {
      case EditorResult.RegistrySelection.Absent _ ->
          new JsonObject(Map.of("tag", new JsonString("absent")));
      case EditorResult.RegistrySelection.Selected selected ->
          new JsonObject(
              Map.of(
                  "tag", new JsonString("selected"),
                  "path", new JsonString(selected.path()),
                  "bytes", new JsonString(encode(selected.bytes().bytes()))));
    };
  }

  /// Writes the explicit selected or absent snapshot.
  private static JsonValue world(EditorResult.WorldSelection world) {
    return switch (world) {
      case EditorResult.WorldSelection.Absent _ ->
          new JsonObject(Map.of("tag", new JsonString("absent")));
      case EditorResult.WorldSelection.Selected selected ->
          new JsonObject(
              Map.of(
                  "tag",
                  new JsonString("selected"),
                  "path",
                  new JsonString(selected.path()),
                  "files",
                  sources(selected.files())));
    };
  }

  private static JsonObject sources(Map<String, EditorResult.Source> sources) {
    var values = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    sources.forEach((name, source) -> values.put(name, new JsonString(encode(source.bytes()))));
    return new JsonObject(values);
  }

  /// The registered lock and the uses resolved by the same binding.
  private static JsonValue registeredLoad(EditorResult.RegisteredLoad load) {
    var result =
        new LinkedHashMap<String, JsonValue>(
            Map.of(
                "lock",
                load.lockBytes()
                    .<JsonValue>map(bytes -> new JsonString(encode(bytes)))
                    .orElse(JsonNull.NULL),
                "uses",
                new JsonArray(load.uses().stream().<JsonValue>map(JsonString::new).toList())));
    load.jars().ifPresent(jars -> result.put("jars", sources(jars)));
    load.libraries().ifPresent(libraries -> result.put("libraries", libraries(libraries)));
    return new JsonObject(result);
  }

  /// Encodes each checked library's manifest and descriptor.
  private static JsonObject libraries(Map<String, EditorResult.LibraryCapture> libraries) {
    var result = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    libraries.forEach((path, capture) -> {
      var manifest = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
      capture.manifest().forEach((name, digest) -> manifest.put(name, new JsonString(digest)));
      result.put(
          path,
          new JsonObject(
              Map.of(
                  "manifest",
                  new JsonObject(manifest),
                  "descriptor",
                  new JsonString(encode(capture.descriptor().bytes())))));
    });
    return new JsonObject(result);
  }

  /// An input's kind, path and captured digest or absence.
  private static JsonValue input(EditorResult.Input input) {
    return new JsonObject(
        Map.of(
            "kind",
            new JsonString(input.kind()),
            "path",
            new JsonString(input.path()),
            "digest",
            input.digest().<JsonValue>map(JsonString::new).orElse(JsonNull.NULL)));
  }

  /// An element of a snapshot: its names and places, its box, and its runs or null when it was not
  /// lowered.
  private static JsonValue entry(BoundSnapshot.Entry entry) {
    EditorResult.Element element = entry.element();
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("name", new JsonString(element.name()));
    members.put("kind", new JsonString(element.kind()));
    members.put("component", new JsonString(element.component()));
    members.put("start", position(element.start()));
    members.put("end", position(element.end()));
    members.put("nameStart", position(element.nameStart()));
    members.put("nameEnd", position(element.nameEnd()));
    members.put("members", values(element.members()));
    element.origin().ifPresent(origin -> members.put("origin", chain(origin)));
    if (!element.solved().isEmpty()) {
      var solved = new LinkedHashMap<String, JsonValue>();
      element.solved().forEach((name, state) -> solved.put(name, new JsonString(state.name())));
      members.put("solved", new JsonObject(solved));
    }
    members.put("box", element.box().<JsonValue>map(CheckpointCodec::box).orElse(JsonNull.NULL));
    members.put(
        "runs",
        entry
            .runs()
            .<JsonValue>map(runs -> new JsonArray(runs.stream().map(CheckpointCodec::run).toList()))
            .orElse(JsonNull.NULL));
    return new JsonObject(members);
  }

  /// The values explicitly held by a block.
  private static JsonObject values(Map<String, EditorResult.Value> values) {
    var result = new LinkedHashMap<String, JsonValue>();
    values.forEach((name, value) -> {
      var item =
          new LinkedHashMap<String, JsonValue>(
              Map.of(
                  "value",
                  value.value(),
                  "start",
                  position(value.start()),
                  "end",
                  position(value.end())));
      if (!value.rowSources().isEmpty()) {
        item.put(
            "rows", new JsonArray(value.rowSources().stream().map(CheckpointCodec::row).toList()));
      }
      if (!value.origins().isEmpty()) {
        var paths = new LinkedHashMap<String, JsonValue>();
        value.origins().forEach((path, origin) -> paths.put(path, chain(origin)));
        item.put("origins", new JsonObject(paths));
      }
      result.put(name, new JsonObject(item));
    });
    return new JsonObject(result);
  }

  /// Keep the token separate from the ordered sites that brought it to this instance.
  private static JsonValue chain(SourceChain source) {
    return new JsonObject(
        Map.of(
            "token",
            range(source.token()),
            "origins",
            new JsonArray(source.origins().stream().map(CheckpointCodec::origin).toList())));
  }

  private static JsonValue origin(Origin origin) {
    return new JsonObject(
        Map.of("label", new JsonString(origin.label()), "range", range(origin.range())));
  }

  private static JsonValue range(SourceRange range) {
    return new JsonObject(Map.of("start", position(range.start()), "end", position(range.end())));
  }

  /// Keep the positions alongside the accepted value, outside its solver representation.
  private static JsonValue row(RowSource source) {
    var fields = new LinkedHashMap<String, JsonValue>();
    source.fields().forEach((name, at) -> fields.put(name, position(at)));
    return new JsonArray(
        List.of(position(source.block()), position(source.end()), new JsonObject(fields)));
  }

  /// A bound settings block and its values.
  private static JsonValue setting(EditorResult.Setting setting) {
    return new JsonObject(
        Map.of(
            "group",
            new JsonString(setting.group()),
            "component",
            new JsonString(setting.component()),
            "start",
            position(setting.start()),
            "end",
            position(setting.end()),
            "members",
            values(setting.members())));
  }

  /// A place in a file: its path, line and column.
  private static JsonValue position(Place.Position position) {
    return new JsonObject(
        Map.of(
            "column", new JsonInteger(position.column()),
            "line", new JsonInteger(position.line()),
            "path", new JsonString(position.path())));
  }

  /// An element's box, by its least and greatest cell on each axis.
  private static JsonValue box(EditorResult.Box box) {
    return new JsonObject(
        Map.of(
            "maxX", new JsonInteger(box.maxX()),
            "maxY", new JsonInteger(box.maxY()),
            "maxZ", new JsonInteger(box.maxZ()),
            "minX", new JsonInteger(box.minX()),
            "minY", new JsonInteger(box.minY()),
            "minZ", new JsonInteger(box.minZ())));
  }

  /// A run of cells: where it starts, its length, its action and its block or null.
  private static JsonValue run(CellRuns.Run run) {
    var members = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    members.put("block", run.block().<JsonValue>map(JsonString::new).orElse(JsonNull.NULL));
    members.put("length", new JsonInteger(run.length()));
    members.put("role", new JsonString(run.role().name().toLowerCase(Locale.ROOT)));
    members.put("x", new JsonInteger(run.x()));
    members.put("y", new JsonInteger(run.y()));
    members.put("z", new JsonInteger(run.z()));
    // Written only when a later element takes the run, so checkpoints of other designs keep their
    // bytes.
    run.takenBy().ifPresent(by -> members.put("takenBy", new JsonString(by)));
    return new JsonObject(members);
  }

  // Reading what the front hands back.

  /// Restores a bound checkpoint without demanding its retained design.
  public static BoundSnapshot read(JsonValue value) {
    if (!supported(value)) throw new IllegalArgumentException("unsupported checkpoint format");
    JsonObject snapshot = object(value);
    var versions = new LinkedHashMap<String, Integer>();
    object(member(snapshot, "versions"))
        .members()
        .forEach((path, version) -> versions.put(path, number(version)));
    var sources = new LinkedHashMap<String, EditorResult.Source>();
    object(member(snapshot, "sources"))
        .members()
        .forEach((path, source) ->
            sources.put(path, new EditorResult.Source(Base64.getDecoder().decode(string(source)))));
    var elements = new ArrayList<BoundSnapshot.Entry>();
    for (JsonValue entry : array(snapshot, "elements")) {
      elements.add(readEntry(object(entry)));
    }
    JsonValue compile = snapshot.members().getOrDefault("compile", JsonNull.NULL);
    var metadata =
        Optional.ofNullable(snapshot.members().get("metadata"))
            .filter(entry -> !(entry instanceof JsonNull))
            .map(RestartMetadata::read);
    validateSolved(elements, metadata.map(EditorResult.Metadata::kinds).orElse(List.of()));
    JsonValue settings = snapshot.members().getOrDefault("settings", new JsonArray(List.of()));
    JsonValue inputs = snapshot.members().getOrDefault("inputs", JsonNull.NULL);
    JsonValue registeredLoad = snapshot.members().get("registeredLoad");
    JsonValue authoring = snapshot.members().get("authoring");
    JsonValue blocking = snapshot.members().get("blocking");
    return new BoundSnapshot(
        text(snapshot, "id"),
        versions,
        sources,
        elements,
        compile instanceof JsonNull ? Optional.empty() : Optional.of(number(compile)),
        metadata,
        elements(settings).stream().map(CheckpointCodec::readSetting).toList(),
        inputs instanceof JsonNull
            ? Optional.empty()
            : Optional.of(elements(inputs).stream().map(CheckpointCodec::readInput).toList()),
        readAvailability(snapshot),
        registeredLoad == null ? Optional.empty() : Optional.of(readRegisteredLoad(registeredLoad)),
        authoring == null ? Optional.empty() : Optional.of(readAuthoring(authoring)),
        blocking == null ? Optional.empty() : Optional.of(readBlocking(blocking)));
  }

  /// Restores what the compile found.
  private static EditorResult.Blocking readBlocking(JsonValue value) {
    JsonObject blocking = object(value);
    return new EditorResult.Blocking(
        flag(blocking, "lowered"),
        array(blocking, "findings").stream().map(held -> readFinding(object(held))).toList());
  }

  /// A finding [#finding] wrote, without cells.
  private static Finding readFinding(JsonObject finding) {
    Code code = Code.valueOf(text(finding, "code"));
    Cause cause = Cause.valueOf(text(finding, "cause"));
    Place place = readPlace(finding);
    var marks =
        finding.members().containsKey("marks")
            ? array(finding, "marks").stream().map(CheckpointCodec::readOrigin).toList()
            : List.<Origin>of();
    if (!finding.members().containsKey("name")) {
      String advice = finding.members().containsKey("advice") ? text(finding, "advice") : "";
      return new Finding.Plain(code, cause, place, text(finding, "expectation"), "", marks, advice);
    }
    return new Finding.Named(
        code,
        cause,
        place,
        text(finding, "name"),
        FindingCells.NONE,
        text(finding, "reason"),
        Finding.Propagation.valueOf(text(finding, "propagation")),
        "",
        marks);
  }

  /// Nowhere, a whole file, or a line and column in one.
  private static Place readPlace(JsonObject finding) {
    if (!finding.members().containsKey("path")) return Place.NONE;
    if (!finding.members().containsKey("line")) return new Place.WholeFile(text(finding, "path"));
    return readPosition(finding);
  }

  /// Missing facts may belong to an older checkpoint, but a supplied fact needs a declaration.
  private static void validateSolved(
      List<BoundSnapshot.Entry> elements, List<EditorResult.Kind> kinds) {
    var declarations = new LinkedHashMap<String, Map<String, java.util.Set<String>>>();
    for (var kind : kinds) {
      var component =
          declarations.computeIfAbsent(kind.component(), ignored -> new LinkedHashMap<>());
      if (component.putIfAbsent(kind.name(), kind.solved().orElseGet(java.util.Set::of)) != null) {
        throw new IllegalArgumentException("duplicate kind declaration in checkpoint");
      }
    }
    for (var entry : elements) {
      var element = entry.element();
      if (!element.solved().isEmpty()
          && !declarations
              .getOrDefault(element.component(), Map.of())
              .getOrDefault(element.kind(), java.util.Set.of())
              .containsAll(element.solved().keySet())) {
        throw new IllegalArgumentException("undeclared solved member in checkpoint");
      }
    }
  }

  /// Restores the captured authoring inputs.
  private static EditorResult.AuthoringCapture readAuthoring(JsonValue value) {
    JsonObject capture = object(value);
    if (capture.members().size() != (capture.members().containsKey("constraints") ? 5 : 4))
      throw new IllegalArgumentException("invalid authoring capture");
    var paths = new TreeMap<String, Map<String, String>>(CodePointOrder.INSTANCE);
    object(member(capture, "files"))
        .members()
        .forEach((name, value1) -> {
          var members = new TreeMap<String, String>(CodePointOrder.INSTANCE);
          object(value1).members().forEach((member, path) -> members.put(member, string(path)));
          paths.put(name, members);
        });
    return new EditorResult.AuthoringCapture(
        readSources(member(capture, "data")),
        paths,
        readSources(member(capture, "own")),
        readSources(member(capture, "named")),
        Optional.ofNullable(capture.members().get("constraints"))
            .map(CheckpointCodec::readConstraints));
  }

  /// Restores the site's captured bounds, named protection boxes and allowed names. A checkpoint
  /// without allowed names is of a site whose protections let nothing through.
  private static EditorResult.SiteConstraints readConstraints(JsonValue value) {
    JsonObject constraints = object(value);
    int size =
        2
            + (constraints.members().containsKey("world") ? 1 : 0)
            + (constraints.members().containsKey("registry") ? 1 : 0)
            + (constraints.members().containsKey("allows") ? 1 : 0);
    if (constraints.members().size() != size)
      throw new IllegalArgumentException("invalid assembly constraints");
    EditorResult.Box bounds = constraintBox(member(constraints, "bounds"));
    var protections = new TreeMap<String, EditorResult.Box>(CodePointOrder.INSTANCE);
    object(member(constraints, "protections"))
        .members()
        .forEach((name, box) -> {
          if (!name.matches("[a-z][a-z0-9_]*"))
            throw new IllegalArgumentException("invalid protection name");
          protections.put(name, constraintBox(box));
        });
    return new EditorResult.SiteConstraints(
        bounds,
        protections,
        Optional.ofNullable(constraints.members().get("world")).map(CheckpointCodec::readWorld),
        Optional.ofNullable(constraints.members().get("registry"))
            .map(CheckpointCodec::readRegistry),
        Optional.ofNullable(constraints.members().get("allows"))
            .map(allows -> readAllows(allows, protections.keySet()))
            .orElse(Map.of()));
  }

  /// Restores the allowed names, each set of which must belong to one of the protections.
  private static Map<String, Set<String>> readAllows(JsonValue value, Set<String> protections) {
    var allows = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    object(value)
        .members()
        .forEach((protection, names) -> {
          var elements = new TreeSet<String>(CodePointOrder.INSTANCE);
          for (JsonValue name : elements(names)) elements.add(string(name));
          if (!protections.contains(protection) || elements.isEmpty())
            throw new IllegalArgumentException("invalid allowed names");
          allows.put(protection, elements);
        });

    return allows;
  }

  /// Restores the explicit selected or absent registry.
  private static EditorResult.RegistrySelection readRegistry(JsonValue value) {
    JsonObject registry = object(value);
    return switch (text(registry, "tag")) {
      case "absent" -> {
        if (registry.members().size() != 1)
          throw new IllegalArgumentException("invalid registry capture");
        yield new EditorResult.RegistrySelection.Absent();
      }
      case "selected" -> {
        if (registry.members().size() != 3)
          throw new IllegalArgumentException("invalid registry capture");
        yield new EditorResult.RegistrySelection.Selected(
            text(registry, "path"),
            new EditorResult.Source(Base64.getDecoder().decode(text(registry, "bytes"))));
      }
      default -> throw new IllegalArgumentException("invalid registry capture");
    };
  }

  /// Restores the explicit selected or absent snapshot.
  private static EditorResult.WorldSelection readWorld(JsonValue value) {
    JsonObject world = object(value);
    return switch (text(world, "tag")) {
      case "absent" -> {
        if (world.members().size() != 1)
          throw new IllegalArgumentException("invalid world capture");
        yield new EditorResult.WorldSelection.Absent();
      }
      case "selected" -> {
        if (world.members().size() != 3)
          throw new IllegalArgumentException("invalid world capture");
        yield new EditorResult.WorldSelection.Selected(
            text(world, "path"), readSources(member(world, "files")));
      }
      default -> throw new IllegalArgumentException("invalid world capture");
    };
  }

  /// Refuses an inverted or malformed site constraint box.
  private static EditorResult.Box constraintBox(JsonValue value) {
    if (object(value).members().size() != 6)
      throw new IllegalArgumentException("invalid constraint box");
    EditorResult.Box box = readBox(value);
    if (box.minX() > box.maxX() || box.minY() > box.maxY() || box.minZ() > box.maxZ())
      throw new IllegalArgumentException("invalid constraint box");
    return box;
  }

  /// Restores byte values by their names.
  private static Map<String, EditorResult.Source> readSources(JsonValue value) {
    var result = new TreeMap<String, EditorResult.Source>(CodePointOrder.INSTANCE);
    object(value)
        .members()
        .forEach((name, source) ->
            result.put(name, new EditorResult.Source(Base64.getDecoder().decode(string(source)))));
    return result;
  }

  /// Restores a registered load and checks its component identities and uses.
  private static EditorResult.RegisteredLoad readRegisteredLoad(JsonValue value) {
    JsonObject load = object(value);
    int expected =
        2
            + (load.members().containsKey("jars") ? 1 : 0)
            + (load.members().containsKey("libraries") ? 1 : 0);
    if (load.members().size() != expected)
      throw new IllegalArgumentException("invalid registered load");
    JsonValue lockValue = member(load, "lock");
    Optional<byte[]> lock =
        lockValue instanceof JsonNull
            ? Optional.empty()
            : Optional.of(Base64.getDecoder().decode(string(lockValue)));
    Map<String, String> fingerprints = lock.map(Engine::capturedComponents).orElse(Map.of());
    List<String> uses =
        elements(member(load, "uses")).stream().map(CheckpointCodec::string).toList();
    return new EditorResult.RegisteredLoad(
        fingerprints,
        uses,
        lock,
        Optional.ofNullable(load.members().get("jars")).map(CheckpointCodec::readSources),
        Optional.ofNullable(load.members().get("libraries")).map(CheckpointCodec::readLibraries));
  }

  /// Restores the checked library manifests and descriptor bytes.
  private static Map<String, EditorResult.LibraryCapture> readLibraries(JsonValue value) {
    var libraries = new TreeMap<String, EditorResult.LibraryCapture>(CodePointOrder.INSTANCE);
    object(value)
        .members()
        .forEach((path, held) -> {
          var library = object(held);
          if (library.members().size() != 2)
            throw new IllegalArgumentException("invalid library capture");
          var manifest = new TreeMap<String, String>(CodePointOrder.INSTANCE);
          object(member(library, "manifest"))
              .members()
              .forEach((name, digest) -> manifest.put(name, string(digest)));
          libraries.put(
              path,
              new EditorResult.LibraryCapture(
                  manifest,
                  new EditorResult.Source(
                      Base64.getDecoder().decode(text(library, "descriptor")))));
        });
    return libraries;
  }

  /// Reads retained availability without demanding its design.
  private static BoundSnapshot.Availability readAvailability(JsonObject snapshot) {
    JsonValue value = snapshot.members().get("design");
    if (value == null) {
      return new BoundSnapshot.Unknown();
    }
    try {
      JsonObject design = object(value);
      var tag =
          switch (text(design, "tag")) {
            case "unlowered" -> AvailabilityTag.UNLOWERED;
            case "ready" -> AvailabilityTag.READY;
            default -> throw new IllegalArgumentException("invalid design availability");
          };
      return switch (tag) {
        case UNLOWERED -> {
          if (design.members().size() != 1) {
            throw new IllegalArgumentException("invalid unlowered availability");
          }
          yield new BoundSnapshot.Unlowered();
        }
        case READY -> {
          if (design.members().size() != 2) {
            throw new IllegalArgumentException("invalid ready availability");
          }
          yield new BoundSnapshot.Ready(
              Engine.decodeDesignRecipe(Base64.getDecoder().decode(text(design, "recipe"))));
        }
      };
    } catch (EngineFault fault) {
      throw fault;
    } catch (IllegalArgumentException | IllegalStateException failure) {
      throw new EngineFault("recipe-codec", "invalid design availability", failure);
    }
  }

  /// The explicit availability states a new seed can carry.
  private enum AvailabilityTag {
    UNLOWERED,
    READY
  }

  /// An input [#input] wrote.
  private static EditorResult.Input readInput(JsonValue value) {
    JsonObject input = object(value);
    return new EditorResult.Input(
        text(input, "kind"),
        text(input, "path"),
        nullable(input, "digest").map(CheckpointCodec::string));
  }

  /// An element [#entry] wrote, with no cells, since the runs hold them.
  private static BoundSnapshot.Entry readEntry(JsonObject entry) {
    var solved = new LinkedHashMap<String, EditorResult.SolveState>();
    if (entry.members().containsKey("solved")) {
      object(member(entry, "solved"))
          .members()
          .forEach(
              (name, state) -> solved.put(name, EditorResult.SolveState.valueOf(string(state))));
    }

    var element =
        new EditorResult.Element(
            text(entry, "name"),
            text(entry, "kind"),
            text(entry, "component"),
            readPosition(member(entry, "start")),
            readPosition(member(entry, "end")),
            readPosition(member(entry, "nameStart")),
            readPosition(member(entry, "nameEnd")),
            nullable(entry, "box").map(CheckpointCodec::readBox),
            Optional.empty(),
            readValues(entry.members().getOrDefault("members", new JsonObject(Map.of()))),
            solved,
            Optional.ofNullable(entry.members().get("origin")).map(CheckpointCodec::readChain));
    Optional<List<CellRuns.Run>> runs =
        nullable(entry, "runs")
            .map(value -> elements(value).stream().map(run -> readRun(object(run))).toList());
    return new BoundSnapshot.Entry(element, runs);
  }

  /// The values [#values] wrote.
  private static Map<String, EditorResult.Value> readValues(JsonValue value) {
    var result = new LinkedHashMap<String, EditorResult.Value>();
    object(value)
        .members()
        .forEach((name, held) -> {
          JsonObject item = object(held);
          result.put(
              name,
              new EditorResult.Value(
                  member(item, "value"),
                  readPosition(member(item, "start")),
                  readPosition(member(item, "end")),
                  readRows(item),
                  readPaths(item)));
        });
    return Map.copyOf(result);
  }

  /// A member without expanded values has no relative source paths.
  private static Map<String, SourceChain> readPaths(JsonObject item) {
    if (!item.members().containsKey("origins")) return Map.of();
    var paths = new LinkedHashMap<String, SourceChain>();
    object(member(item, "origins"))
        .members()
        .forEach((path, value) -> paths.put(path, readChain(value)));
    return paths;
  }

  /// Restore the original token separately from its ordered list of origins.
  private static SourceChain readChain(JsonValue value) {
    var chain = object(value);
    return new SourceChain(
        readRange(member(chain, "token")),
        array(chain, "origins").stream().map(CheckpointCodec::readOrigin).toList());
  }

  private static Origin readOrigin(JsonValue value) {
    var origin = object(value);
    return new Origin(text(origin, "label"), readRange(member(origin, "range")));
  }

  private static SourceRange readRange(JsonValue value) {
    var range = object(value);
    return new SourceRange(
        readPosition(member(range, "start")), readPosition(member(range, "end")));
  }

  /// A present list must match the value's row order.
  private static List<RowSource> readRows(JsonObject item) {
    if (!item.members().containsKey("rows")) return List.of();
    var rows = elements(member(item, "rows"));
    if (rows.size() != elements(member(item, "value")).size()) {
      throw new IllegalArgumentException("row sources do not match the records");
    }
    var result = new ArrayList<RowSource>();
    for (var row : rows) {
      var parts = elements(row);
      if (parts.size() != 3) throw new IllegalArgumentException("invalid row source");
      var fields = new LinkedHashMap<String, Place.Position>();
      object(parts.getLast()).members().forEach((name, at) -> fields.put(name, readPosition(at)));
      result.add(new RowSource(readPosition(parts.getFirst()), readPosition(parts.get(1)), fields));
    }
    return List.copyOf(result);
  }

  /// The settings block [#setting] wrote.
  private static EditorResult.Setting readSetting(JsonValue value) {
    JsonObject setting = object(value);
    return new EditorResult.Setting(
        text(setting, "group"),
        text(setting, "component"),
        readPosition(member(setting, "start")),
        readPosition(member(setting, "end")),
        readValues(member(setting, "members")));
  }

  /// A place [#position] wrote.
  private static Place.Position readPosition(JsonValue value) {
    JsonObject position = object(value);
    return new Place.Position(
        text(position, "path"), integer(position, "line"), integer(position, "column"));
  }

  /// A box [#box] wrote.
  private static EditorResult.Box readBox(JsonValue value) {
    JsonObject box = object(value);
    return new EditorResult.Box(
        whole(box, "minX"),
        whole(box, "minY"),
        whole(box, "minZ"),
        whole(box, "maxX"),
        whole(box, "maxY"),
        whole(box, "maxZ"));
  }

  /// A run [#run] wrote.
  private static CellRuns.Run readRun(JsonObject run) {
    return new CellRuns.Run(
        whole(run, "x"),
        whole(run, "y"),
        whole(run, "z"),
        whole(run, "length"),
        EditorResult.Role.valueOf(text(run, "role").toUpperCase(Locale.ROOT)),
        nullable(run, "block").map(CheckpointCodec::string),
        Optional.ofNullable(run.members().get("takenBy")).map(CheckpointCodec::string));
  }

  /// A member the seed must have.
  private static JsonValue member(JsonObject object, String name) {
    JsonValue value = object.members().get(name);
    if (value == null) {
      throw refused("has no `" + name + "`");
    }
    return value;
  }

  private static Optional<JsonValue> nullable(JsonObject object, String name) {
    JsonValue value = member(object, name);
    return value instanceof JsonNull ? Optional.empty() : Optional.of(value);
  }

  /// A value that must be an object.
  private static JsonObject object(JsonValue value) {
    if (value instanceof JsonObject object) {
      return object;
    }
    throw refused("holds something other than an object where one belongs");
  }

  private static List<JsonValue> array(JsonObject object, String name) {
    return elements(member(object, name));
  }

  /// A value that must be an array.
  private static List<JsonValue> elements(JsonValue value) {
    if (value instanceof JsonArray array) {
      return array.elements();
    }
    throw refused("holds something other than an array where one belongs");
  }

  private static String text(JsonObject object, String name) {
    return string(member(object, name));
  }

  /// A value that must be a string.
  private static String string(JsonValue value) {
    if (value instanceof JsonString(String text)) {
      return text;
    }
    throw refused("holds something other than a string where one belongs");
  }

  private static int integer(JsonObject object, String name) {
    return number(member(object, name));
  }

  /// A value that must be an integer an `int` holds.
  private static int number(JsonValue value) {
    if (value instanceof JsonInteger(long number)
        && number >= Integer.MIN_VALUE
        && number <= Integer.MAX_VALUE) {
      return (int) number;
    }
    throw refused("holds something other than a 32-bit integer where one belongs");
  }

  /// A member that must be a boolean.
  private static boolean flag(JsonObject object, String name) {
    if (member(object, name) instanceof JsonBoolean held) {
      return held == JsonBoolean.TRUE;
    }
    throw refused("holds something other than a boolean at `" + name + "`");
  }

  /// A member that must be an integer.
  private static long whole(JsonObject object, String name) {
    if (member(object, name) instanceof JsonInteger(long number)) {
      return number;
    }
    throw refused("holds something other than an integer at `" + name + "`");
  }

  // The front hands back only what a compile process reported, so a seed it cannot read is a
  // fault of the front, not of the client.
  private static IllegalStateException refused(String what) {
    return new IllegalStateException("the seed the front handed over " + what);
  }
}
