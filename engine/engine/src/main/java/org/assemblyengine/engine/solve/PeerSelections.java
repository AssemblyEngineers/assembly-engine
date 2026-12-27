package org.assemblyengine.engine.solve;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.Kind;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.engine.solve.PeerAreaIntersections.Query;
import org.assemblyengine.extension.api.Name;

/// Nearby, membership and by-name questions share the ordinary peer scope. Only returned views
/// carry digests. A repeated question uses the first answer from the frozen binding.
public final class PeerSelections {
  private final SolvedBinding binding;
  private final String component;
  private final String target;
  private final Map<Near, List<Element>> nearby = new TreeMap<>();
  private final Set<Near> referenceQueries = new TreeSet<>();
  private final Set<PeerNeighborhoods.Key> referenceNeighborhoods = new TreeSet<>();
  private final Map<PeerNeighborhoods.Key, PeerNeighborhoods.Answer> neighborhoods =
      new TreeMap<>();
  private final Map<String, List<String>> membership = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<Lookup, List<Element>> lookups = new TreeMap<>();
  private long comparisons;

  PeerSelections(SolvedBinding binding, String component, String target) {
    this.binding = binding;
    this.component = component;
    this.target = target;
  }

  /// Raw boxes distinguish questions even when the expanded places coincide.
  private record Near(String kind, Query boxes) implements Comparable<Near> {
    @Override
    public int compareTo(Near other) {
      int order = CodePointOrder.INSTANCE.compare(kind, other.kind);
      return order != 0 ? order : boxes.compareTo(other.boxes);
    }
  }

  /// The name is independent of the target's place and may be absent from the site.
  private record Lookup(String kind, String name) implements Comparable<Lookup> {
    @Override
    public int compareTo(Lookup other) {
      int order = CodePointOrder.INSTANCE.compare(kind, other.kind);
      return order != 0 ? order : CodePointOrder.INSTANCE.compare(name, other.name);
    }
  }

  long comparisons() {
    return comparisons;
  }

  /// Resolve the candidate kind in the solver's component, even when the target is foreign.
  private Kind declaration(String owner, String kind) {
    return binding.metadata().kinds().stream()
        .filter(k -> k.component().equals(owner) && k.name().equals(kind))
        .findFirst()
        .orElseThrow(
            () -> new IllegalArgumentException(owner + " registers no element kind " + kind));
  }

  private List<Element> candidates(String kind, String subject) {
    var peers = PeerQueries.select(binding, component, kind, subject);
    comparisons += peers.size();
    return peers;
  }

  List<Element> near(String kind, Query boxes) {
    return nearby.computeIfAbsent(new Near(kind, boxes), this::select);
  }

  /// Apply the subject's reach to the raw question and each candidate's reach to its full place.
  private List<Element> select(Near near) {
    var kind = declaration(component, near.kind());
    var all = candidates(near.kind(), target);
    var subject = binding.elements().stream().filter(e -> e.name().equals(target)).findFirst();
    if (subject.isEmpty()) return all;
    var element = subject.orElseThrow();
    var own = declaration(element.component(), element.kind());
    if (computed(own, kind, all)) referenceQueries.add(near);
    var question = PeerPlaces.place(binding, own, element).query(near.boxes().subjects());
    return matching(kind, all, question);
  }

  /// Resolve the subject by name in this binding, so a replay cannot reuse its old boxes.
  List<Element> around(String subject, String kind) {
    return neighborhoods
        .computeIfAbsent(new PeerNeighborhoods.Key(subject, kind), this::around)
        .peers();
  }

  /// Use the current subject's full place and let an unknown place include every candidate.
  private PeerNeighborhoods.Answer around(PeerNeighborhoods.Key key) {
    var kind = declaration(component, key.kind());
    var subject =
        binding.elements().stream()
            .filter(e ->
                e.name().equals(key.subject())
                    && (e.name().equals(target) || e.component().equals(component)))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("missing peer " + key.subject()));
    var own = declaration(subject.component(), subject.kind());
    var place = PeerPlaces.place(binding, own, subject);
    var all = candidates(key.kind(), key.subject());
    if (computed(own, kind, all)) referenceNeighborhoods.add(key);
    if (place.raw().isEmpty()) return new PeerNeighborhoods.Answer(JsonNull.NULL, all);
    var boxes = new Query(place.raw().orElseThrow());
    return new PeerNeighborhoods.Answer(
        boxes.encodedSubjects(), matching(kind, all, place.neighborhood()));
  }

  /// Participation depends on the declarations and eligible candidates, even when the place is
  /// unknown or the answer is empty.
  private static boolean computed(Kind subject, Kind kind, List<Element> candidates) {
    return subject.referencePlace().isPresent()
        || (kind.referencePlace().isPresent() && !candidates.isEmpty());
  }

  private List<Element> matching(Kind kind, List<Element> all, PeerPlaces.Query question) {
    return all.stream()
        .filter(peer -> question.meets(PeerPlaces.place(binding, kind, peer)))
        .toList();
  }

  /// The ordered membership answer never reads own digests.
  List<String> names(String kind) {
    return membership.computeIfAbsent(
        kind,
        key -> {
          declaration(component, key);
          return candidates(key, target).stream().map(Element::name).toList();
        });
  }

  /// One lookup counts once, including a miss. It never asks for the other peers' digests.
  Optional<Element> lookup(String kind, String name) {
    return lookups
        .computeIfAbsent(
            new Lookup(kind, name),
            key -> {
              declaration(component, key.kind());
              comparisons++;
              return binding.elements().stream()
                  .filter(e ->
                      e.component().equals(component)
                          && e.kind().equals(key.kind())
                          && e.name().equals(key.name())
                          && !e.name().equals(target))
                  .limit(1)
                  .toList();
            })
        .stream()
        .findFirst();
  }

  /// Only actual views can supply observed member defaults or inherited values.
  Set<String> viewNames() {
    var result = new TreeSet<String>(CodePointOrder.INSTANCE);
    nearby.values().forEach(peers -> peers.forEach(peer -> result.add(peer.name())));
    lookups.values().forEach(peer -> peer.forEach(e -> result.add(e.name())));
    neighborhoods
        .values()
        .forEach(answer -> answer.peers().forEach(peer -> result.add(peer.name())));
    return result;
  }

  /// Omits each unused field, preserving even an empty answer to an actual question.
  Map<String, JsonValue> observations() {
    var fields = new LinkedHashMap<String, JsonValue>();
    if (!referenceQueries.isEmpty() || !referenceNeighborhoods.isEmpty()) {
      fields.put("referencePlaces", referencePlaces());
    }
    if (!nearby.isEmpty()) {
      fields.put(
          "peersNear",
          PeerQueries.pair(
              component,
              new JsonArray(
                  nearby.entrySet().stream()
                      .<JsonValue>map(entry ->
                          new JsonArray(
                              List.of(
                                  new JsonString(entry.getKey().kind()),
                                  entry.getKey().boxes().encodedSubjects(),
                                  PeerQueries.encodePeers(
                                      PeerQueries.recorded(binding, entry.getValue())))))
                      .toList())));
    }
    if (!neighborhoods.isEmpty()) {
      fields.put(
          "peerNeighborhoods",
          PeerQueries.pair(
              component,
              new JsonArray(
                  neighborhoods.entrySet().stream()
                      .<JsonValue>map(entry -> entry.getValue().encode(binding, entry.getKey()))
                      .toList())));
    }
    if (!membership.isEmpty()) {
      fields.put(
          "peerNames",
          PeerQueries.pair(
              component,
              new JsonArray(
                  membership.entrySet().stream()
                      .<JsonValue>map(entry ->
                          PeerQueries.pair(
                              entry.getKey(), SolveInputs.encodeKinds(entry.getValue())))
                      .toList())));
    }
    if (!lookups.isEmpty()) {
      fields.put(
          "peerByName",
          PeerQueries.pair(
              component,
              new JsonArray(
                  lookups.entrySet().stream()
                      .<JsonValue>map(entry ->
                          new JsonArray(
                              List.of(
                                  new JsonString(entry.getKey().kind()),
                                  new JsonString(entry.getKey().name()),
                                  entry.getValue().stream()
                                      .findFirst()
                                      .<JsonValue>map(peer ->
                                          new JsonString(
                                              PeerQueries.recorded(binding, List.of(peer))
                                                  .getFirst()
                                                  .digest()))
                                      .orElse(JsonNull.NULL))))
                      .toList())));
    }
    return Map.copyOf(fields);
  }

  /// Only the parent keys need marking. Their answers retain the ordinary wire format.
  private JsonArray referencePlaces() {
    return new JsonArray(
        List.of(
            new JsonInteger(1),
            new JsonArray(
                referenceQueries.stream()
                    .<JsonValue>map(q -> PeerQueries.pair(q.kind(), q.boxes().encodedSubjects()))
                    .toList()),
            new JsonArray(
                referenceNeighborhoods.stream()
                    .<JsonValue>map(q -> PeerQueries.pair(q.subject(), new JsonString(q.kind())))
                    .toList())));
  }

  /// The verdict and count for one replay. Counts never enter the solved file.
  public record Replay(boolean matches, long comparisons) {}

  /// Validated questions and their exact answers, with the names that supplied views.
  public static final class Saved {
    private final String component;
    private final Map<String, JsonValue> fields;
    private final List<Near> near;
    private final List<PeerNeighborhoods.Key> neighborhoods;
    private final List<String> membership;
    private final List<Lookup> lookups;
    private final Set<String> views;

    /// The ordinary list can also supply the first view for a neighborhood.
    private Saved(String component, Map<String, JsonValue> fields, Set<String> ordinary) {
      this.component = component;
      this.fields = Map.copyOf(fields);
      var names = new TreeSet<String>(CodePointOrder.INSTANCE);
      near = readNear(rows("peersNear"), names);
      membership = readNames(rows("peerNames"));
      lookups = readLookups(rows("peerByName"), names);
      names.addAll(ordinary);
      neighborhoods = PeerNeighborhoods.read(rows("peerNeighborhoods"), names);
      views = Collections.unmodifiableSet(names);
      if (fields.containsKey("referencePlaces")) validatePlaces(fields.get("referencePlaces"));
    }

    /// The outer marker follows protections. Attach it to an already validated parent graph.
    public Saved withReferencePlaces(JsonValue marker) {
      validatePlaces(marker);
      var marked = new LinkedHashMap<>(fields);
      marked.put("referencePlaces", marker);
      return new Saved(this, marked);
    }

    /// The marker changes no view or question authority.
    private Saved(Saved parents, Map<String, JsonValue> marked) {
      component = parents.component;
      fields = Map.copyOf(marked);
      near = parents.near;
      neighborhoods = parents.neighborhoods;
      membership = parents.membership;
      lookups = parents.lookups;
      views = parents.views;
    }

    /// Each marker list must be a nonrepeating subsequence of its own canonical parents.
    private void validatePlaces(JsonValue marker) {
      var items = triple(marker);
      if (!new JsonInteger(1).equals(items.getFirst())) throw SolveInputs.invalid();
      var direct = ((JsonArray) items.get(1)).elements();
      var around = ((JsonArray) items.getLast()).elements();
      if (direct.isEmpty() && around.isEmpty()) throw SolveInputs.invalid();
      subset(
          direct,
          near.stream()
              .<JsonValue>map(q -> PeerQueries.pair(q.kind(), q.boxes().encodedSubjects()))
              .toList());
      subset(
          around,
          neighborhoods.stream()
              .<JsonValue>map(q -> PeerQueries.pair(q.subject(), new JsonString(q.kind())))
              .toList());
    }

    /// Consume each parent once and reject any unmatched marker.
    private static void subset(List<JsonValue> marked, List<JsonValue> parents) {
      int next = 0;
      for (var parent : parents) {
        if (next < marked.size() && parent.equals(marked.get(next))) next++;
      }
      if (next != marked.size()) throw SolveInputs.invalid();
    }

    /// Each field has its own nonempty sequence and the same solver component.
    private List<JsonValue> rows(String key) {
      if (!fields.containsKey(key)) return List.of();
      var pair = PeerQueries.items(fields.get(key));
      var items = ((JsonArray) pair.getLast()).elements();
      if (items.isEmpty() || !component.equals(((JsonString) pair.getFirst()).value())) {
        throw SolveInputs.invalid();
      }
      return items;
    }

    /// Even an empty answer identifies the solver's component.
    public String component() {
      return component;
    }

    /// Returns the actual views, excluding membership answers and misses.
    public Set<String> viewNames() {
      return views;
    }

    /// Check the specific answer, including the raw boxes or the neighborhood's subject.
    public boolean supplied(String solver, PeerOrigin origin, String name) {
      if (!component.equals(solver) || origin.query().equals("peers")) return false;
      for (var row : rows(origin.query())) {
        var items = ((JsonArray) row).elements();
        boolean neighborhood = origin.query().equals("peerNeighborhoods");
        if (!word(items.get(neighborhood ? 1 : 0)).equals(origin.kind())
            || !items.get(neighborhood ? 0 : 1).equals(origin.argument())) continue;
        if (origin.query().equals("peerByName")) {
          return word(origin.argument()).equals(name) && items.getLast() != JsonNull.NULL;
        }
        return PeerQueries.peers((JsonArray) items.getLast()).stream()
            .anyMatch(peer -> peer.name().equals(name));
      }
      return false;
    }

    /// Tests the proposal restriction even for an empty answer or a distant new peer.
    public boolean asked(String owner, String kind) {
      return component.equals(owner)
          && (membership.contains(kind)
              || near.stream().anyMatch(q -> q.kind().equals(kind))
              || neighborhoods.stream().anyMatch(q -> q.kind().equals(kind))
              || lookups.stream().anyMatch(q -> q.kind().equals(kind)));
    }

    /// Repeat every distinct question on the current design, including previously excluded peers.
    public Replay replay(SolvedBinding binding, String target) {
      if (!binding.uses().contains(component)) return new Replay(false, 0);
      var current = new PeerSelections(binding, component, target);
      boolean answered = answer(near, q -> current.near(q.kind(), q.boxes()));
      answered &= answer(membership, current::names);
      answered &= answer(lookups, q -> current.lookup(q.kind(), q.name()));
      answered &= answer(neighborhoods, q -> current.around(q.subject(), q.kind()));
      return new Replay(answered && fields.equals(current.observations()), current.comparisons());
    }

    /// A vanished kind or subject leaves that row absent, which makes the replay stale. It must not
    /// prevent the other questions from being counted.
    private static <T> boolean answer(List<T> questions, Consumer<T> query) {
      boolean answered = true;
      for (var question : questions) {
        try {
          query.accept(question);
        } catch (IllegalArgumentException missing) {
          answered = false;
        }
      }
      return answered;
    }
  }

  /// Reads the optional selection fields with the ordinary component and view names, if any.
  public static Saved read(Map<String, JsonValue> fields, String ordinary, Set<String> roots) {
    var parent =
        fields.entrySet().stream()
            .filter(entry -> !entry.getKey().equals("referencePlaces"))
            .findFirst()
            .orElseThrow(SolveInputs::invalid);
    var pair = PeerQueries.items(parent.getValue());
    String component = ((JsonString) pair.getFirst()).value();
    if (!Forms.COMPONENT_ID.matcher(component).matches()
        || (!ordinary.isEmpty() && !ordinary.equals(component))) {
      throw SolveInputs.invalid();
    }
    return new Saved(component, fields, roots);
  }

  /// Reject out-of-order questions, duplicate boxes and malformed peer rows.
  private static List<Near> readNear(List<JsonValue> rows, Set<String> views) {
    var result = new java.util.ArrayList<Near>();
    for (var row : rows) {
      var items = triple(row);
      var next =
          new Near(
              word(items.getFirst()), PeerAreaIntersections.canonical((JsonArray) items.get(1)));
      if (!result.isEmpty() && result.getLast().compareTo(next) >= 0) throw SolveInputs.invalid();
      result.add(next);
      PeerQueries.peers((JsonArray) items.getLast()).forEach(peer -> views.add(peer.name()));
    }
    return List.copyOf(result);
  }

  /// Membership rows name only the peers, without digests.
  private static List<String> readNames(List<JsonValue> rows) {
    var result = new java.util.ArrayList<String>();
    for (var row : rows) {
      var pair = PeerQueries.items(row);
      result.add(PeerQueries.after(result.isEmpty() ? "" : result.getLast(), pair.getFirst()));
      String previous = "";
      for (var value : ((JsonArray) pair.getLast()).elements()) {
        previous = PeerQueries.after(previous, value);
      }
    }
    return List.copyOf(result);
  }

  /// A missing lookup has a null digest. A hit uses the same digest checks as an ordinary peer.
  private static List<Lookup> readLookups(List<JsonValue> rows, Set<String> views) {
    var result = new java.util.ArrayList<Lookup>();
    for (var row : rows) {
      var items = triple(row);
      var next = new Lookup(word(items.getFirst()), word(items.get(1)));
      if (!result.isEmpty() && result.getLast().compareTo(next) >= 0) throw SolveInputs.invalid();
      result.add(next);
      if (items.getLast() != JsonNull.NULL) {
        PeerQueries.peers(new JsonArray(List.of(PeerQueries.pair(next.name(), items.getLast()))));
        views.add(next.name());
      }
    }
    return List.copyOf(result);
  }

  private static String word(JsonValue value) {
    return new Name(((JsonString) value).value()).text();
  }

  private static List<JsonValue> triple(JsonValue row) {
    var items = ((JsonArray) row).elements();
    if (items.size() != 3) throw SolveInputs.invalid();
    return items;
  }
}
