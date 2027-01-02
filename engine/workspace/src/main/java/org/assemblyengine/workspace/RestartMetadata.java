package org.assemblyengine.workspace;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.solve.ValueCodec;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.ValueDeclarations;

/// The component declarations captured by a bound compile, without component code.
final class RestartMetadata {
  private static final Set<String> PRESENTATION_KEYS =
      Set.of(
          "label",
          "singular",
          "description",
          "unit",
          "default",
          "group",
          "minimum",
          "maximum",
          "choices",
          "socket",
          "coordinate",
          "inherits",
          "appliesWhen",
          "closedWhen",
          "footprint");

  private RestartMetadata() {}

  /// Writes the captured declarations and registry metadata.
  static JsonValue write(EditorResult.Metadata metadata) {
    var libraries = new LinkedHashMap<String, JsonValue>();
    metadata.libraries().forEach((path, uses) -> libraries.put(path, strings(uses)));
    var written = new LinkedHashMap<String, JsonValue>();
    written.put(
        "kinds", new JsonArray(metadata.kinds().stream().map(RestartMetadata::kind).toList()));
    written.put(
        "groups", new JsonArray(metadata.groups().stream().map(RestartMetadata::group).toList()));
    written.put("libraries", new JsonObject(libraries));
    written.put("blocks", strings(metadata.blockIds()));
    metadata.aspects().ifPresent(facts -> written.put("aspects", aspects(facts)));
    metadata
        .sockets()
        .openings()
        .ifPresent(facts ->
            written.put(
                "sockets", new JsonArray(facts.stream().map(RestartMetadata::socket).toList())));
    if (!metadata.kitNames().isEmpty()) {
      var names = new LinkedHashMap<String, JsonValue>();
      metadata.kitNames().forEach((scope, words) -> names.put(scope, strings(words)));
      written.put("kitNames", new JsonObject(names));
    }
    // A site that locks no library has no ids to keep.
    if (!metadata.libraryIds().isEmpty()) {
      var ids = new LinkedHashMap<String, JsonValue>();
      metadata.libraryIds().forEach((id, path) -> ids.put(id, new JsonString(path)));
      written.put("libraryIds", new JsonObject(ids));
    }
    return new JsonObject(written);
  }

  /// Preserve the opening even when it has no providers.
  private static JsonValue socket(SocketFacts socket) {
    var providers = new LinkedHashMap<String, JsonValue>();
    socket
        .providers()
        .forEach((word, provider) -> providers.put(word.text(), new JsonString(provider)));
    return new JsonObject(
        Map.of(
            "owner", new JsonString(socket.owner()),
            "name", new JsonString(socket.name().text()),
            "providers", new JsonObject(providers)));
  }

  /// Missing facts and a checked empty batch have different meanings.
  static SocketFacts.Batch readSockets(JsonObject metadata) {
    var section = metadata.members().get("sockets");
    if (section == null) return SocketFacts.Batch.UNAVAILABLE;
    var result = new ArrayList<SocketFacts>();
    var seen = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (var value : array(section)) {
      var socket = object(value);
      var owner = text(socket, "owner");
      var name = new Name(text(socket, "name"));
      if (!seen.add(owner + ":" + name.text())) throw refused();
      var providers = new LinkedHashMap<Name, String>();
      object(member(socket, "providers"))
          .members()
          .forEach((word, provider) -> providers.put(new Name(word), string(provider)));
      result.add(new SocketFacts(owner, name, providers));
    }
    return new SocketFacts.Batch(Optional.of(result));
  }

  /// A definition is present even when its list of claimants is empty.
  private static JsonObject aspects(EditorResult.Aspects facts) {
    var definitions = new LinkedHashMap<String, JsonValue>();
    facts
        .definitions()
        .forEach((id, claims) ->
            definitions.put(
                id,
                new JsonArray(
                    claims.stream()
                        .<JsonValue>map(claim ->
                            new JsonObject(
                                Map.of(
                                    "component", new JsonString(claim.component()),
                                    "kind", new JsonString(claim.kind()))))
                        .toList())));
    var requires = new LinkedHashMap<String, JsonValue>();
    facts.requires().forEach((id, direct) -> requires.put(id, strings(direct)));
    return new JsonObject(
        Map.of(
            "definitions", new JsonObject(definitions),
            "requires", new JsonObject(requires)));
  }

  /// Older checkpoints lack the entire section and cannot supply claims.
  static Optional<EditorResult.Aspects> readAspects(JsonObject metadata) {
    var section = metadata.members().get("aspects");
    if (section == null) return Optional.empty();
    var facts = object(section);
    var definitions = new LinkedHashMap<String, List<EditorResult.Claim>>();
    object(member(facts, "definitions"))
        .members()
        .forEach((id, claims) ->
            definitions.put(
                id,
                array(claims).stream()
                    .map(RestartMetadata::object)
                    .map(claim ->
                        new EditorResult.Claim(text(claim, "component"), text(claim, "kind")))
                    .toList()));
    var requires = new LinkedHashMap<String, List<String>>();
    object(member(facts, "requires"))
        .members()
        .forEach((id, direct) -> requires.put(id, texts(direct)));
    return Optional.of(new EditorResult.Aspects(definitions, requires));
  }

  /// Keeps member declarations in their declared order.
  private static JsonValue shape(
      Map<String, String> members,
      Set<String> optional,
      Map<String, List<String>> choices,
      Map<String, List<EditorResult.Field>> fields,
      Map<String, EditorResult.LocalNames> names,
      Map<String, EditorResult.NameRule> rules) {
    var result = new ArrayList<JsonValue>();
    members.forEach((name, type) -> {
      var member =
          new LinkedHashMap<String, JsonValue>(
              Map.of(
                  "name",
                  new JsonString(name),
                  "type",
                  new JsonString(type),
                  "optional",
                  optional.contains(name) ? JsonBoolean.TRUE : JsonBoolean.FALSE,
                  "choices",
                  strings(choices.getOrDefault(name, List.of())),
                  "fields",
                  new JsonArray(
                      fields.getOrDefault(name, List.of()).stream()
                          .map(RestartMetadata::field)
                          .toList())));
      Optional.ofNullable(names.get(name))
          .ifPresent(local -> member.put("names", localNames(local)));
      writeRule(member, rules.getOrDefault(name, EditorResult.NameRule.NONE));
      result.add(new JsonObject(member));
    });
    return new JsonArray(result);
  }

  /// A record field, whether a record may leave it out, and its declared choices or local names.
  private static JsonValue field(EditorResult.Field field) {
    var result =
        new LinkedHashMap<String, JsonValue>(
            Map.of(
                "name",
                new JsonString(field.name()),
                "type",
                new JsonString(field.type()),
                "optional",
                field.optional() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
                "choices",
                strings(field.choices())));
    field.names().ifPresent(local -> result.put("names", localNames(local)));
    field.socket().ifPresent(socket -> result.put("socket", socket.wire()));
    writeRule(result, field.rule());
    return new JsonObject(result);
  }

  /// Preserve the kind list or ordered aspect alternatives alongside the warning policy.
  private static void writeRule(Map<String, JsonValue> target, EditorResult.NameRule rule) {
    rule.kinds().ifPresent(kinds -> target.put("elementKinds", strings(kinds)));
    if (!rule.aspects().isEmpty()) {
      target.put(
          "requiredAspects",
          strings(rule.aspects().stream().map(EditorResult.Aspects::label).toList()));
    }
    if (rule.warn()) target.put("warnOnUnmatchedName", JsonBoolean.TRUE);
  }

  /// The scope and use of a name member.
  private static JsonValue localNames(EditorResult.LocalNames names) {
    return new JsonObject(
        Map.of("scope", new JsonString(names.scope()), "use", new JsonString(names.use().name())));
  }

  /// A kind and all of its captured metadata.
  private static JsonValue kind(EditorResult.Kind kind) {
    var features =
        kind.features().stream()
            .<JsonValue>map(feature ->
                new JsonObject(
                    Map.of(
                        "name",
                        new JsonString(feature.name()),
                        "type",
                        new JsonString(feature.type()))))
            .toList();
    var reads =
        kind.reads().stream()
            .<JsonValue>map(read ->
                new JsonObject(
                    Map.of(
                        "member",
                        new JsonString(read.member()),
                        "read",
                        new JsonString(read.read().name()),
                        "target",
                        new JsonString(read.target()))))
            .toList();
    var result =
        new LinkedHashMap<String, JsonValue>(
            Map.of(
                "component",
                new JsonString(kind.component()),
                "name",
                new JsonString(kind.name()),
                "shape",
                shape(
                    kind.members(),
                    kind.optional(),
                    kind.choices(),
                    kind.fields(),
                    kind.names(),
                    kind.rules()),
                "features",
                new JsonArray(features),
                "reads",
                new JsonArray(reads),
                "docs",
                kind.docs().<JsonValue>map(RestartMetadata::docs).orElse(JsonNull.NULL)));
    kind.solved()
        .ifPresent(solved ->
            result.put(
                "solved", strings(solved.stream().sorted(CodePointOrder.INSTANCE).toList())));
    if (!kind.peerAreas().isEmpty()) {
      var areas = new LinkedHashMap<String, JsonValue>();
      kind.peerAreas().forEach((name, fields) -> areas.put(name, strings(fields)));
      result.put("peerAreas", new JsonObject(areas));
    }
    kind.peerPlace().ifPresent(place -> result.put("peerPlace", peerPlace(kind, place)));
    if (!kind.values().equals(ValueDeclarations.none())) {
      result.put("values", ValueCodec.declarations(kind.values()));
    }
    kind.referencePlace()
        .ifPresent(place ->
            result.put(
                "referencePlace",
                new JsonArray(
                    List.of(
                        new JsonString(place.implementation()),
                        paths(place.inputs()),
                        strings(place.requires())))));
    if (!kind.kits().isEmpty()) {
      result.put("kits", strings(kind.kits().stream().sorted(CodePointOrder.INSTANCE).toList()));
    }
    if (!kind.nestedBlocks().isEmpty()) {
      result.put(
          "nestedBlocks",
          new JsonArray(kind.nestedBlocks().stream().map(RestartMetadata::nestedBlock).toList()));
    }
    if (!kind.presentation().equals(EditorResult.Presentation.EMPTY)) {
      result.put("presentation", presentation(kind.presentation()));
    }
    return new JsonObject(result);
  }

  /// A word and its parent fields belong to one kind. An older binding has no such words.
  private static JsonValue nestedBlock(NestedBlock word) {
    var parents = new LinkedHashMap<String, JsonValue>();
    word.parents()
        .forEach((parent, field) -> parents.put(parent.text(), new JsonString(field.text())));
    return new JsonArray(
        List.of(
            new JsonString(word.member().text()),
            new JsonString(word.word().text()),
            new JsonString(word.nameField().text()),
            word.root() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
            new JsonObject(parents)));
  }

  /// Keeps the registered role and type together. In particular an integer list can be a point or a
  /// distance, and each role uses it differently.
  private static JsonObject peerPlace(EditorResult.Kind kind, PeerPlace place) {
    return new JsonObject(
        Map.of(
            "geometry", roles(kind, place.geometry()),
            "reach",
                new JsonArray(
                    List.of(
                        new JsonInteger(place.horizontal()),
                        new JsonInteger(place.up()),
                        new JsonInteger(place.down()))),
            "distances", roles(kind, place.distances()),
            "omittedAsZero", strings(place.omittedAsZero().stream().map(Name::text).toList()),
            "coveredReferences", roles(kind, place.coveredReferences())));
  }

  /// Records the shape of each participating member in declaration order.
  private static JsonArray roles(EditorResult.Kind kind, List<Name> names) {
    return new JsonArray(
        names.stream()
            .<JsonValue>map(name ->
                new JsonArray(
                    List.of(
                        new JsonString(name.text()),
                        new JsonString(Objects.requireNonNull(kind.members().get(name.text()))))))
            .toList());
  }

  /// Keeps only captured display facts, independently of the binding shape.
  private static JsonObject presentation(EditorResult.Presentation presentation) {
    var members = new LinkedHashMap<String, JsonValue>();
    presentation
        .members()
        .forEach((name, member) -> {
          var fields = new LinkedHashMap<String, JsonValue>();
          fields.putAll(member.fields());
          members.put(
              name,
              new JsonObject(Map.of("facts", member.facts(), "fields", new JsonObject(fields))));
        });
    return new JsonObject(
        Map.of("members", new JsonObject(members), "groups", new JsonArray(presentation.groups())));
  }

  /// The component author's kind documentation.
  private static JsonValue docs(EditorResult.KindDocs docs) {
    var members = new LinkedHashMap<String, JsonValue>();
    docs.members().forEach((name, text) -> members.put(name, new JsonString(text)));
    return new JsonObject(
        Map.of(
            "summary",
            new JsonString(docs.summary()),
            "members",
            new JsonObject(members),
            "example",
            docs.example().<JsonValue>map(JsonString::new).orElse(JsonNull.NULL)));
  }

  /// A settings group and its declared shape.
  private static JsonValue group(EditorResult.Group group) {
    var result = new LinkedHashMap<String, JsonValue>();
    result.put("component", new JsonString(group.component()));
    result.put("name", new JsonString(group.name()));
    result.put(
        "shape",
        shape(
            group.members(),
            group.optional(),
            group.choices(),
            group.fields(),
            Map.of(),
            Map.of()));
    if (!group.presentation().equals(EditorResult.Presentation.EMPTY)) {
      result.put("presentation", presentation(group.presentation()));
    }
    return new JsonObject(result);
  }

  /// Preserve the order, target and omission rules of every branch.
  private static JsonArray paths(List<ReferencePlace.Path> paths) {
    return new JsonArray(
        paths.stream()
            .<JsonValue>map(path ->
                new JsonArray(
                    List.of(
                        new JsonString(path.name()),
                        new JsonString(path.type().name()),
                        path.target()
                            .<JsonValue>map(
                                target -> strings(List.of(target.component(), target.kind())))
                            .orElse(JsonNull.NULL),
                        paths(path.children()),
                        path.setting() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
                        path.omissionAllowed() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
                        path.emptyAllowed() ? JsonBoolean.TRUE : JsonBoolean.FALSE)))
            .toList());
  }

  private static JsonArray strings(List<String> values) {
    return new JsonArray(values.stream().<JsonValue>map(JsonString::new).toList());
  }

  /// Restores the captured declarations without loading an extension.
  static EditorResult.Metadata read(JsonValue value) {
    JsonObject metadata = object(value);
    var libraries = new LinkedHashMap<String, List<String>>();
    object(member(metadata, "libraries"))
        .members()
        .forEach((path, uses) -> libraries.put(path, texts(uses)));
    var libraryIds = new LinkedHashMap<String, String>();
    JsonValue ids = metadata.members().get("libraryIds");
    if (ids != null) {
      object(ids).members().forEach((id, path) -> libraryIds.put(id, string(path)));
    }
    try {
      var restored =
          new EditorResult.Metadata(
              array(member(metadata, "kinds")).stream().map(RestartMetadata::readKind).toList(),
              libraries,
              texts(member(metadata, "blocks")),
              array(member(metadata, "groups")).stream().map(RestartMetadata::readGroup).toList(),
              EditorResult.BlockStates.NONE,
              libraryIds,
              readAspects(metadata),
              readKitNames(metadata),
              readSockets(metadata));
      checkAspectRequirements(restored);
      return restored;
    } catch (IllegalArgumentException invalid) {
      throw refused();
    }
  }

  /// An old checkpoint may omit the whole section. A declared requirement cannot be answered from
  /// an incomplete registration, even when a known definition has no claimants.
  private static void checkAspectRequirements(EditorResult.Metadata restored) {
    var defined = restored.registeredAspects().definitions();
    for (var kind : restored.kinds()) {
      for (var rule : kind.rules().values()) checkAspects(rule, defined);
      for (var fields : kind.fields().values()) {
        for (var field : fields) checkAspects(field.rule(), defined);
      }
    }
  }

  /// A restored field can only require aspects present in the same capture.
  private static void checkAspects(
      EditorResult.NameRule rule, Map<String, List<EditorResult.Claim>> defined) {
    for (var id : rule.aspects()) {
      if (!defined.containsKey(EditorResult.Aspects.label(id))) throw refused();
    }
  }

  /// Only the names in the effective kits, for open fields after a restart.
  private static Map<String, List<String>> readKitNames(JsonObject metadata) {
    var names = new LinkedHashMap<String, List<String>>();
    var section = metadata.members().get("kitNames");
    if (section == null) return names;
    object(section)
        .members()
        .forEach((scope, value) -> {
          if (!Set.of("role", "brace", "section", "part").contains(scope)) throw refused();
          var words = texts(value);
          if (Set.copyOf(words).size() != words.size()) throw refused();
          words.forEach(Name::new);
          names.put(scope, words);
        });
    return names;
  }

  /// The ordered shape of a kind or group.
  private record Shape(
      Map<String, String> members,
      Set<String> optional,
      Map<String, List<String>> choices,
      Map<String, List<EditorResult.Field>> fields,
      Map<String, EditorResult.LocalNames> names,
      Map<String, EditorResult.NameRule> rules) {}

  /// The declaration types accepted in a captured shape.
  private enum MemberType {
    BOX,
    INTEGER,
    RESOURCE_ID,
    ELEMENT,
    DATA_FILE,
    SLOT,
    POSITIONS,
    CHOICE,
    RECORDS,
    NUMBER,
    ELEMENTS,
    INTEGERS,
    PROPERTIES,
    NAME
  }

  /// Rejects type names no captured declaration can have.
  private static MemberType memberType(String type) {
    try {
      return MemberType.valueOf(type);
    } catch (IllegalArgumentException exception) {
      throw refused();
    }
  }

  /// Reads the ordered members and their type information.
  private static Shape readShape(JsonValue value) {
    var members = new LinkedHashMap<String, String>();
    var optional = new LinkedHashSet<String>();
    var choices = new LinkedHashMap<String, List<String>>();
    var fields = new LinkedHashMap<String, List<EditorResult.Field>>();
    var names = new LinkedHashMap<String, EditorResult.LocalNames>();
    var rules = new LinkedHashMap<String, EditorResult.NameRule>();
    for (JsonValue entry : array(value)) {
      JsonObject item = object(entry);
      String name = text(item, "name");
      String type = text(item, "type");
      MemberType parsed = memberType(type);
      if (members.putIfAbsent(name, type) != null) throw refused();
      if (member(item, "optional") == JsonBoolean.TRUE) optional.add(name);
      else if (member(item, "optional") != JsonBoolean.FALSE) throw refused();
      List<String> words = texts(member(item, "choices"));
      List<EditorResult.Field> records =
          array(member(item, "fields")).stream().map(RestartMetadata::readField).toList();
      if (parsed == MemberType.CHOICE) choices.put(name, words);
      else if (!words.isEmpty()) throw refused();
      if (parsed == MemberType.RECORDS) fields.put(name, records);
      else if (!records.isEmpty()) throw refused();
      readNames(item, parsed).ifPresent(local -> names.put(name, local));
      var rule = readRule(item, parsed);
      if (!rule.equals(EditorResult.NameRule.NONE)) rules.put(name, rule);
    }
    return new Shape(members, optional, choices, fields, names, rules);
  }

  /// A saved lookup request must still match the field's type and use.
  private static EditorResult.NameRule readRule(JsonObject item, MemberType type) {
    var kinds = Optional.ofNullable(item.members().get("elementKinds")).map(RestartMetadata::texts);
    if (kinds.isPresent()) {
      if (type != MemberType.ELEMENT && type != MemberType.ELEMENTS) throw refused();
      var words = kinds.orElseThrow();
      if (Set.copyOf(words).size() != words.size()) throw refused();
      words.forEach(Name::new);
    }
    boolean warn = item.members().containsKey("warnOnUnmatchedName");
    if (warn
        && (item.members().get("warnOnUnmatchedName") != JsonBoolean.TRUE
            || readNames(item, type)
                .filter(local -> local.use() == EditorResult.NameUse.OPEN)
                .isEmpty())) throw refused();
    var required = item.members().get("requiredAspects");
    if (required == null) return new EditorResult.NameRule(kinds, warn);
    if (type != MemberType.ELEMENT && type != MemberType.ELEMENTS) throw refused();
    var ids = texts(required).stream().map(EditorResult.Aspects::id).toList();
    if (ids.isEmpty()) throw refused();
    return new EditorResult.NameRule(kinds, warn, ids);
  }

  /// Reads the local names of a member or a field, which exactly a `NAME` holds. A checkpoint
  /// written before the type existed has none.
  private static Optional<EditorResult.LocalNames> readNames(JsonObject item, MemberType type) {
    JsonValue value = item.members().get("names");
    if ((type == MemberType.NAME) != (value != null)) throw refused();
    if (value == null) return Optional.empty();

    JsonObject names = object(value);
    if (!names.members().keySet().equals(Set.of("scope", "use"))) throw refused();
    String use = text(names, "use");
    var parsed =
        Arrays.stream(EditorResult.NameUse.values())
            .filter(candidate -> candidate.name().equals(use))
            .findFirst()
            .orElseThrow(RestartMetadata::refused);
    return Optional.of(new EditorResult.LocalNames(text(names, "scope"), parsed));
  }

  /// Restores a record field with its permitted type, presence and choices.
  private static EditorResult.Field readField(JsonValue value) {
    JsonObject field = object(value);
    String type = text(field, "type");
    MemberType parsed = memberType(type);
    List<String> choices = texts(member(field, "choices"));
    if (parsed != MemberType.BOX
        && parsed != MemberType.INTEGER
        && parsed != MemberType.NUMBER
        && parsed != MemberType.RESOURCE_ID
        && parsed != MemberType.ELEMENT
        && parsed != MemberType.CHOICE
        && parsed != MemberType.NAME) throw refused();
    if (parsed != MemberType.CHOICE && !choices.isEmpty()) throw refused();
    JsonValue optional = member(field, "optional");
    if (optional != JsonBoolean.TRUE && optional != JsonBoolean.FALSE) throw refused();
    var names = readNames(field, parsed);
    var socket = SocketFacts.from(field);
    if (socket.isPresent()
        && (parsed != MemberType.CHOICE || !socket.orElseThrow().words().equals(choices))) {
      throw refused();
    }
    return new EditorResult.Field(
        text(field, "name"),
        type,
        optional == JsonBoolean.TRUE,
        choices,
        names,
        readRule(field, parsed),
        socket);
  }

  /// Reads all of a kind's metadata.
  private static EditorResult.Kind readKind(JsonValue value) {
    try {
      return decodeKind(value);
    } catch (IllegalArgumentException invalid) {
      throw refused();
    }
  }

  /// Restores all roles and asks the kind to check their compatibility with the shape.
  private static EditorResult.Kind decodeKind(JsonValue value) {
    JsonObject kind = object(value);
    Shape shape = readShape(member(kind, "shape"));
    var features =
        array(member(kind, "features")).stream()
            .map(item -> {
              JsonObject feature = object(item);
              return new EditorResult.Feature(text(feature, "name"), text(feature, "type"));
            })
            .toList();
    var reads =
        array(member(kind, "reads")).stream()
            .map(item -> {
              JsonObject read = object(item);
              return new EditorResult.KindRead(
                  text(read, "member"),
                  EditorResult.ReadKind.valueOf(text(read, "read")),
                  text(read, "target"));
            })
            .toList();
    JsonValue docs = member(kind, "docs");
    Optional<Set<String>> solved = Optional.empty();
    if (kind.members().containsKey("solved")) {
      List<String> names = texts(member(kind, "solved"));
      var ordered = new TreeSet<String>(CodePointOrder.INSTANCE);
      ordered.addAll(names);
      if (!names.equals(List.copyOf(ordered))
          || names.stream()
              .anyMatch(name ->
                  !"DATA_FILE".equals(shape.members().get(name))
                      || !shape.optional().contains(name))) throw refused();
      solved = Optional.of(ordered);
    }
    return new EditorResult.Kind(
        text(kind, "component"),
        text(kind, "name"),
        shape.members(),
        features,
        reads,
        docs instanceof JsonNull ? Optional.empty() : Optional.of(readDocs(docs)),
        shape.optional(),
        shape.choices(),
        shape.fields(),
        solved,
        readPeerAreas(kind, shape),
        readPresentation(kind, shape),
        shape.names(),
        readKits(kind, shape),
        readPeerPlace(kind, shape),
        Optional.ofNullable(kind.members().get("referencePlace"))
            .map(RestartMetadata::readReferencePlace),
        readNestedBlocks(kind, shape),
        shape.rules(),
        Optional.ofNullable(kind.members().get("values"))
            .map(ValueCodec::readDeclarations)
            .orElse(ValueDeclarations.none()));
  }

  /// A recovered spelling must still identify one records member of the captured kind.
  private static List<NestedBlock> readNestedBlocks(JsonObject kind, Shape shape) {
    if (!kind.members().containsKey("nestedBlocks")) return List.of();
    var words = new ArrayList<NestedBlock>();
    var seen = new LinkedHashSet<Name>();
    for (var item : array(member(kind, "nestedBlocks"))) {
      var row = array(item);
      if (row.size() != 5) throw refused();
      var member = new Name(string(row.getFirst()));
      var word = new Name(string(row.get(1)));
      var key = new Name(string(row.get(2)));
      var parents = new LinkedHashMap<Name, Name>();
      object(row.getLast())
          .members()
          .forEach((name, field) -> parents.put(new Name(name), new Name(string(field))));
      var fields = shape.fields().getOrDefault(member.text(), List.of());
      if (!seen.add(word)
          || fields.stream().noneMatch(field -> field.name().equals(key.text()))
          || parents.values().stream()
              .anyMatch(
                  name -> fields.stream().noneMatch(field -> field.name().equals(name.text()))))
        throw refused();
      words.add(
          new NestedBlock(
              new Name(text(kind, "name")), member, word, key, flag(row.get(3)), parents));
    }
    if (words.stream().anyMatch(word -> !seen.containsAll(word.parents().keySet())))
      throw refused();
    return List.copyOf(words);
  }

  /// Check the complete tree against the restored kinds and settings in Metadata.
  private static EditorResult.ReferenceDeclaration readReferencePlace(JsonValue value) {
    var row = array(value);
    if (row.size() != 3) throw refused();
    return new EditorResult.ReferenceDeclaration(
        string(row.getFirst()), readPaths(row.get(1)), texts(row.getLast()));
  }

  /// Each row has a target pair or null, followed by the children and three flags.
  private static List<ReferencePlace.Path> readPaths(JsonValue value) {
    var result = new ArrayList<ReferencePlace.Path>();
    for (var item : array(value)) {
      var row = array(item);
      if (row.size() != 7) throw refused();
      Optional<ReferencePlace.Target> target = Optional.empty();
      if (row.get(2) != JsonNull.NULL) {
        var pair = texts(row.get(2));
        if (pair.size() != 2) throw refused();
        target = Optional.of(new ReferencePlace.Target(pair.getFirst(), pair.getLast()));
      }
      result.add(
          new ReferencePlace.Path(
              string(row.getFirst()),
              Member.Type.valueOf(string(row.get(1))),
              target,
              readPaths(row.get(3)),
              flag(row.get(4)),
              flag(row.get(5)),
              flag(row.get(6))));
    }
    return List.copyOf(result);
  }

  private static boolean flag(JsonValue value) {
    if (value != JsonBoolean.FALSE && value != JsonBoolean.TRUE) throw refused();
    return value == JsonBoolean.TRUE;
  }

  /// Older bindings omit the declaration. A present declaration must agree with the kind's shape
  /// and pass the same role checks as a new registration.
  private static Optional<PeerPlace> readPeerPlace(JsonObject kind, Shape shape) {
    JsonValue value = kind.members().get("peerPlace");
    if (value == null) return Optional.empty();
    var place = object(value);
    if (!place
        .members()
        .keySet()
        .equals(Set.of("geometry", "reach", "distances", "omittedAsZero", "coveredReferences"))) {
      throw refused();
    }
    var reach = array(member(place, "reach"));
    if (reach.size() != 3) throw refused();
    return Optional.of(
        new PeerPlace(
            readRoles(place, "geometry", shape),
            distance(reach.get(0)),
            distance(reach.get(1)),
            distance(reach.get(2)),
            readRoles(place, "distances", shape),
            texts(member(place, "omittedAsZero")).stream().map(Name::new).toList(),
            readRoles(place, "coveredReferences", shape)));
  }

  /// A changed type can change the meaning of a stored bound even when the name still exists.
  private static List<Name> readRoles(JsonObject place, String role, Shape shape) {
    var names = new ArrayList<Name>();
    for (var row : array(member(place, role))) {
      var pair = array(row);
      if (pair.size() != 2) throw refused();
      String name = string(pair.getFirst());
      if (!string(pair.getLast()).equals(shape.members().get(name))) throw refused();
      names.add(new Name(name));
    }
    return names;
  }

  private static long distance(JsonValue value) {
    if (value instanceof JsonInteger(long blocks)) return blocks;
    throw refused();
  }

  /// Restores the members that name a kit, each a data file member, in code point order.
  private static Set<String> readKits(JsonObject kind, Shape shape) {
    JsonValue value = kind.members().get("kits");
    if (value == null) return Set.of();
    List<String> names = texts(value);
    var ordered = new TreeSet<String>(CodePointOrder.INSTANCE);
    ordered.addAll(names);
    if (!names.equals(List.copyOf(ordered))
        || names.stream().anyMatch(name -> !"DATA_FILE".equals(shape.members().get(name)))) {
      throw refused();
    }
    return ordered;
  }

  /// Restores plain display facts only for declarations captured with the binding.
  private static EditorResult.Presentation readPresentation(JsonObject kind, Shape shape) {
    JsonValue value = kind.members().get("presentation");
    if (value == null) return EditorResult.Presentation.EMPTY;

    JsonObject presentation = object(value);
    var members = new LinkedHashMap<String, EditorResult.MemberPresentation>();
    for (var entry : object(member(presentation, "members")).members().entrySet()) {
      members.put(entry.getKey(), readMemberPresentation(entry.getKey(), entry.getValue(), shape));
    }
    List<JsonValue> groups = readGroups(presentation);
    return new EditorResult.Presentation(members, groups);
  }

  /// Reads one member's facts and the facts of the record fields it declares.
  private static EditorResult.MemberPresentation readMemberPresentation(
      String name, JsonValue item, Shape shape) {
    if (!shape.members().containsKey(name)) throw refused();

    var fields = new LinkedHashMap<String, JsonObject>();
    var declared = shape.fields().getOrDefault(name, List.of());
    for (var field : object(member(object(item), "fields")).members().entrySet()) {
      if (declared.stream().noneMatch(candidate -> candidate.name().equals(field.getKey()))) {
        throw refused();
      }
      fields.put(field.getKey(), presentationFacts(field.getValue()));
    }
    return new EditorResult.MemberPresentation(
        presentationFacts(member(object(item), "facts")), fields);
  }

  /// Reads the display groups of the presentation, each with an id and a label.
  private static List<JsonValue> readGroups(JsonObject presentation) {
    List<JsonValue> groups = array(member(presentation, "groups"));
    for (JsonValue item : groups) {
      JsonObject group = object(item);
      if (!group.members().keySet().equals(Set.of("id", "label"))) throw refused();
      text(group, "id");
      text(group, "label");
    }
    return groups;
  }

  /// Rejects checkpoint data that could overwrite a declaration's non-presentation members.
  private static JsonObject presentationFacts(JsonValue value) {
    JsonObject facts = object(value);
    if (!PRESENTATION_KEYS.containsAll(facts.members().keySet())) throw refused();
    SocketFacts.from(facts);
    return facts;
  }

  /// Restores only peer-area roles on captured box members or box fields.
  private static Map<String, List<String>> readPeerAreas(JsonObject kind, Shape shape) {
    JsonValue value = kind.members().get("peerAreas");
    if (value == null) return Map.of();
    var roles = new LinkedHashMap<String, List<String>>();
    object(value)
        .members()
        .forEach((name, fields) -> {
          List<String> names = texts(fields);
          if (names.isEmpty()) {
            if (!"BOX".equals(shape.members().get(name))) throw refused();
          } else {
            var declared = shape.fields().getOrDefault(name, List.of());
            var unique = new LinkedHashSet<>(names);
            if (unique.size() != names.size()) throw refused();
            for (String field : names) {
              if (declared.stream()
                  .noneMatch(candidate ->
                      candidate.name().equals(field) && candidate.type().equals("BOX")))
                throw refused();
            }
          }
          roles.put(name, names);
        });
    return roles;
  }

  /// Reads a component author's kind documentation.
  private static EditorResult.KindDocs readDocs(JsonValue value) {
    JsonObject docs = object(value);
    var members = new LinkedHashMap<String, String>();
    object(member(docs, "members"))
        .members()
        .forEach((name, text) -> members.put(name, string(text)));
    JsonValue example = member(docs, "example");
    return new EditorResult.KindDocs(
        text(docs, "summary"),
        members,
        example instanceof JsonNull ? Optional.empty() : Optional.of(string(example)));
  }

  /// Reads one settings group and its shape.
  private static EditorResult.Group readGroup(JsonValue value) {
    JsonObject group = object(value);
    Shape shape = readShape(member(group, "shape"));
    // A group of settings holds no local name.
    if (!shape.names().isEmpty() || !shape.rules().isEmpty()) throw refused();
    return new EditorResult.Group(
        text(group, "component"),
        text(group, "name"),
        shape.members(),
        shape.optional(),
        shape.choices(),
        shape.fields(),
        readPresentation(group, shape));
  }

  private static JsonValue member(JsonObject object, String name) {
    JsonValue value = object.members().get(name);
    if (value == null) throw refused();
    return value;
  }

  private static JsonObject object(JsonValue value) {
    if (value instanceof JsonObject object) return object;
    throw refused();
  }

  private static List<JsonValue> array(JsonValue value) {
    if (value instanceof JsonArray array) return array.elements();
    throw refused();
  }

  private static List<String> texts(JsonValue value) {
    return array(value).stream().map(RestartMetadata::string).toList();
  }

  private static String text(JsonObject object, String name) {
    return string(member(object, name));
  }

  private static String string(JsonValue value) {
    if (value instanceof JsonString string) return string.value();
    throw refused();
  }

  private static IllegalStateException refused() {
    return new IllegalStateException("the seed the front handed over has invalid metadata");
  }
}
