package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.ProtectionsRead;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.editor.EditorResult.Value;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.solve.CurrentInputs;
import org.assemblyengine.engine.solve.InheritanceObservations;
import org.assemblyengine.engine.solve.SavedChoice;
import org.jspecify.annotations.Nullable;

/// The settings and site constraints that a solve is allowed to depend on.
public final class SolvedContext {
  private static final Comparator<EditorResult.Group> GROUP_ORDER =
      Comparator.comparing(EditorResult.Group::component, CodePointOrder.INSTANCE)
          .thenComparing(EditorResult.Group::name, CodePointOrder.INSTANCE);

  private SolvedContext() {}

  /// Encodes the effective settings and constraints for one solved member, as a solve records them
  /// when it asked for the protections and observed nothing else.
  public static byte[] of(SolvedBinding binding, String element, String member) {
    return of(binding, element, member, new JsonObject(Map.of()), ProtectionsRead.ASKED);
  }

  /// Adds the input observations, preserving evidence of an empty set of fallback lookups. The
  /// protections are such an input: a solve that never asked for them records none, so that a
  /// protection added later cannot make it stale.
  public static byte[] of(
      SolvedBinding binding,
      String element,
      String member,
      JsonObject observed,
      ProtectionsRead protectionsRead) {
    return of(binding, element, member, observed, protectionsRead, Set.of());
  }

  /// Peer views can supply inherited values but do not expand the groups of the base context.
  public static byte[] of(
      SolvedBinding binding,
      String element,
      String member,
      JsonObject observed,
      ProtectionsRead protectionsRead,
      Set<String> peerViews) {
    var scope = scope(binding, element);
    var base = object(binding, ownComponents(scope), member);
    var fields = new LinkedHashMap<>(base.members());
    if (protectionsRead == ProtectionsRead.ASKED) {
      fields.put("protections", protections(binding.constraints().against(element)));
    }
    fields.putAll(observed.members());
    CurrentInputs.answers(binding, element).ifPresent(value -> fields.put("currentInputs", value));
    if (observed.members().get("settingDefaults") instanceof JsonArray(var rows)
        && rows.isEmpty()
        && !SolvedData.hasSettingDefaultCandidates(base)) {
      fields.remove("settingDefaults");
    }
    if (!fields.containsKey("inheritance")
        && InheritanceObservations.eligible(
            binding.metadata(), withPeers(binding, scope, peerViews))) {
      fields.put("inheritance", new JsonArray(List.of()));
    }
    return CanonicalJson.write(new JsonObject(fields));
  }

  /// Compares the retained constraints and replays only the captured observations.
  public static boolean matches(
      SolvedBinding binding, String element, String member, SolvedData.Envelope stored) {
    // The comparison count belongs to the replay even when another input is already stale.
    boolean peersMatch = stored.peersMatch(binding, element);
    if (!stored.worldMatches()) return false;
    boolean inputsMatch;
    try {
      inputsMatch = CurrentInputs.answers(binding, element).equals(stored.currentInputs());
    } catch (IllegalArgumentException unresolved) {
      // A lost declaration or a name that no longer resolves makes the previous answer stale.
      inputsMatch = false;
    }
    if (!inputsMatch) return false;
    var scope = scope(binding, element);
    var read = withPeers(binding, scope, stored.peerViewNames());
    var target = scope.getFirst();
    return constraintsMatch(binding, element, member, stored, scope)
        && stored.kitReferencesMatch(kindOf(binding, target.component(), target.kind()), target)
        && stored.inheritanceMatches(binding, read)
        && stored.memberDefaultsMatch(binding.metadata(), read)
        && stored.settingDefaultsMatch(binding.metadata(), ownComponents(read))
        && stored.areas().map(areas -> areas.matches(binding, element)).orElse(true)
        && stored.areaIntersectionsMatch(binding, element)
        && stored.buildersMatch(binding, element)
        && stored.namedByMatches(binding, element)
        && peersMatch
        && stored.linksMatch(binding, element);
  }

  /// A context without protection rows is from a solve that never asked for them.
  private static boolean constraintsMatch(
      SolvedBinding binding,
      String element,
      String member,
      SolvedData.Envelope stored,
      List<Element> scope) {
    var current = new LinkedHashMap<>(object(binding, ownComponents(scope), member).members());
    if (stored.constraints().members().containsKey("protections")) {
      current.put("protections", protections(binding.constraints().against(element)));
    }
    if (stored.constraints().members().containsKey("protectionsForNewElement")) {
      current.put(
          "protectionsForNewElement", protections(binding.constraints().protectionsByName()));
    }
    return stored.constraints().equals(new JsonObject(current));
  }

  /// The scope and the recorded peers, since a default read on a peer is replayed like one read on
  /// the target. The constraints keep to the scope, which alone decides their groups.
  private static List<Element> withPeers(
      SolvedBinding binding, List<Element> scope, Set<String> peers) {
    if (peers.isEmpty()) return scope;
    var read = new ArrayList<>(scope);
    binding.elements().stream()
        .filter(element -> peers.contains(element.name()))
        .forEach(read::add);
    return read;
  }

  /// Constructs the constraints shared by all context shapes. The protections are not among them,
  /// since a context holds them only for a solve that asked.
  private static JsonObject object(SolvedBinding binding, Set<String> own, String member) {
    var constraints = binding.constraints();
    var groups = groups(binding, own);
    return new JsonObject(
        Map.of(
            "bounds",
            box(constraints.bounds()),
            "groups",
            groups,
            "member",
            new JsonString(member)));
  }

  /// Resolves a kind by both names, since components can declare the same local kind name.
  static EditorResult.Kind kindOf(SolvedBinding binding, String component, String kind) {
    return binding.metadata().kinds().stream()
        .filter(k -> k.component().equals(component) && k.name().equals(kind))
        .findFirst()
        .orElseThrow();
  }

  private static Set<String> ownComponents(List<Element> scope) {
    var own = new LinkedHashSet<String>();
    scope.forEach(element -> own.add(element.component()));
    return own;
  }

  /// Only the target and its bound direct references contribute to the solve's binding scope.
  private static List<Element> scope(SolvedBinding binding, String element) {
    var elements = binding.elements();
    var target = elements.stream().filter(e -> e.name().equals(element)).findFirst().orElseThrow();
    var kind = kindOf(binding, target.component(), target.kind());
    var scope = new ArrayList<Element>();
    scope.add(target);
    for (var member : kind.members().entrySet()) {
      if (!member.getValue().equals("ELEMENT") && !member.getValue().equals("ELEMENTS")) continue;
      var value = kind.named(target, member.getKey());
      if (value.isEmpty()) continue;
      List<JsonValue> names =
          value.orElseThrow() instanceof JsonArray array
              ? array.elements()
              : List.of(value.orElseThrow());
      for (JsonValue named : names) {
        String name = ((JsonString) named).value();
        elements.stream().filter(e -> e.name().equals(name)).findFirst().ifPresent(scope::add);
      }
    }
    return scope;
  }

  /// Resolves each group name independently before putting its declarations in wire order.
  private static JsonArray groups(SolvedBinding binding, Set<String> ownComponents) {
    var byName = new TreeMap<String, List<EditorResult.Group>>(CodePointOrder.INSTANCE);
    binding
        .metadata()
        .groups()
        .forEach(group -> byName.computeIfAbsent(group.name(), _ -> new ArrayList<>()).add(group));
    return new JsonArray(
        byName.values().stream()
            .flatMap(groups -> selectGroups(groups, binding.uses(), ownComponents).stream())
            .sorted(Comparator.comparing(SelectedGroup::group, GROUP_ORDER))
            .<JsonValue>map(group -> group.encode(binding.settings()))
            .toList());
  }

  /// Retains a representative declaration for unused names. Own groups also matter even when their
  /// settings cannot be read through the site's uses.
  private static List<SelectedGroup> selectGroups(
      List<EditorResult.Group> groups, List<String> uses, Set<String> ownComponents) {
    groups.sort(GROUP_ORDER);
    var used = groups.stream().filter(group -> uses.contains(group.component())).toList();
    var chosen = new LinkedHashSet<>(used.isEmpty() ? List.of(groups.getFirst()) : used);
    groups.stream().filter(group -> ownComponents.contains(group.component())).forEach(chosen::add);

    Access usedAccess = used.size() > 1 ? Access.AMBIGUOUS : Access.ACCESSIBLE;
    return chosen.stream()
        .map(group ->
            new SelectedGroup(group, uses.contains(group.component()) ? usedAccess : Access.UNUSED))
        .toList();
  }

  /// The site's uses determine whether a declared group can supply settings.
  private enum Access {
    UNUSED,
    AMBIGUOUS,
    ACCESSIBLE
  }

  /// A declaration and the access that binding gives its settings block.
  private record SelectedGroup(EditorResult.Group group, Access access) {
    /// Member rows are sorted by name while choices and record fields keep declaration order.
    private JsonArray encode(List<EditorResult.Setting> settings) {
      var values =
          settings.stream()
              .filter(s -> s.group().equals(group.name()))
              .findFirst()
              .map(EditorResult.Setting::members)
              .orElse(Map.of());
      var members = new TreeMap<String, String>(CodePointOrder.INSTANCE);
      members.putAll(group.members());
      var declarations = new ArrayList<JsonValue>();
      members.forEach((name, type) -> declarations.add(declaration(name, type, values.get(name))));
      return new JsonArray(
          List.of(
              new JsonString(group.component()),
              new JsonString(group.name()),
              access == Access.UNUSED ? JsonBoolean.FALSE : JsonBoolean.TRUE,
              new JsonArray(declarations)));
    }

    /// The schema is part of the context even when the setting cannot supply a value.
    private JsonArray declaration(String name, String type, @Nullable Value value) {
      var choices = group.choices().getOrDefault(name, List.of());
      var socket = SocketFacts.from(group.presentation().member(name).facts());
      var fields = group.fields().getOrDefault(name, List.of());
      return new JsonArray(
          List.of(
              new JsonString(name),
              new JsonString(type),
              new JsonString(group.optional().contains(name) ? "OPTIONAL" : "REQUIRED"),
              schema(choices, socket),
              fields(fields),
              setting(type, choices, socket, fields, value)));
    }

    /// An ambiguous declaration has no usable value even when a block names that member.
    private JsonArray setting(
        String type, List<String> choices, java.util.Optional<SocketFacts> socket,
        List<EditorResult.Field> fields, @Nullable Value value) {
      if (access == Access.AMBIGUOUS) {
        return new JsonArray(List.of(new JsonString("ambiguous")));
      }
      if (access == Access.ACCESSIBLE && value != null) {
        return new JsonArray(
            List.of(new JsonString("present"), typed(type, choices, socket, fields, value.value())));
      }
      return new JsonArray(List.of(new JsonString("absent")));
    }
  }

  /// Protection names are part of the context, so equal boxes under different names differ.
  public static JsonArray protections(Map<String, EditorResult.Box> ordered) {
    var boxes = new ArrayList<JsonValue>();
    ordered.forEach(
        (name, box) -> boxes.add(new JsonArray(List.of(new JsonString(name), box(box)))));
    return new JsonArray(boxes);
  }

  /// Writes fields in declaration order.
  private static JsonArray fields(List<EditorResult.Field> fields) {
    return new JsonArray(
        fields.stream()
            .<JsonValue>map(field ->
                new JsonArray(
                    List.of(
                        new JsonString(field.name()),
                        new JsonString(field.type()),
                        new JsonString("REQUIRED"),
                        schema(field.choices(), field.socket()),
                        new JsonArray(List.of()))))
            .toList());
  }

  private static JsonValue schema(List<String> words, java.util.Optional<SocketFacts> socket) {
    return socket.<JsonValue>map(SavedChoice::identity)
        .orElseGet(() -> new JsonArray(words.stream().<JsonValue>map(JsonString::new).toList()));
  }

  /// Writes the two corners in axis order.
  private static JsonArray box(EditorResult.Box box) {
    return new JsonArray(
        List.of(
            position(box.minX(), box.minY(), box.minZ()),
            position(box.maxX(), box.maxY(), box.maxZ())));
  }

  private static JsonArray position(long x, long y, long z) {
    return new JsonArray(List.of(new JsonInteger(x), new JsonInteger(y), new JsonInteger(z)));
  }

  /// Converts a captured setting to the value a lowerer reads.
  private static JsonValue typed(
      String type, List<String> choices, java.util.Optional<SocketFacts> socket,
      List<EditorResult.Field> fields, JsonValue value) {
    return switch (type) {
      case "INTEGER", "RESOURCE_ID", "POSITIONS", "INTEGERS" -> value;
      case "CHOICE" -> socket.isPresent() ? value : new JsonInteger(choices.indexOf(((JsonString) value).value()));
      case "NUMBER" -> {
        var reduced = Numbers.reduced(((JsonString) value).value()).orElseThrow();
        yield new JsonArray(
            List.of(
                new JsonInteger(reduced.numerator().longValueExact()),
                new JsonInteger(reduced.denominator().longValueExact())));
      }
      case "BOX" -> {
        var box = ((JsonObject) value).members();
        yield new JsonArray(List.of(box.get("min"), box.get("max")));
      }
      case "RECORDS" -> {
        var records = new ArrayList<JsonValue>();
        for (var record : ((JsonArray) value).elements()) {
          var values = ((JsonObject) record).members();
          records.add(
              new JsonArray(
                  fields.stream()
                      .<JsonValue>map(field ->
                          typed(
                              field.type(),
                              field.choices(),
                              field.socket(),
                              List.of(),
                              Objects.requireNonNull(values.get(field.name()))))
                      .toList()));
        }
        yield new JsonArray(records);
      }
      default -> throw new IllegalArgumentException("unsupported setting type " + type);
    };
  }
}
