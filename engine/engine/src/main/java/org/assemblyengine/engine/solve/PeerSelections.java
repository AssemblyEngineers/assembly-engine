package org.assemblyengine.engine.solve;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
import org.assemblyengine.engine.editor.EditorResult.Group;
import org.assemblyengine.engine.editor.EditorResult.Kind;
import org.assemblyengine.engine.editor.EditorResult.Setting;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.reference.BoundCalculations;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.engine.solve.PeerAreaIntersections.Query;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.ReferencePlace;
import org.jspecify.annotations.Nullable;

/// Nearby, membership and by-name questions share the ordinary peer scope. Only returned views
/// carry digests. A repeated question uses the first answer from the frozen binding.
public final class PeerSelections {
  private final SolvedBinding binding;
  private final String component;
  private final String target;
  private final Map<Near, List<Element>> nearby = new TreeMap<>();
  private final Set<Near> referenceQueries = new TreeSet<>();
  private final Set<PeerNeighborhoods.Key> referenceNeighborhoods = new TreeSet<>();
  private final Map<PeerEnds.Key, PeerEnds.Answer> ends = new TreeMap<>();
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
    return declaration(binding, owner, kind);
  }

  /// A name alone cannot identify a declaration across components.
  static Kind declaration(SolvedBinding binding, String owner, String kind) {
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

  /// Validate the member before admitting either the question or its parent into the evidence.
  PeerQueries.EndAnswer atEnds(String subject, String member, @Nullable PeerOrigin parent) {
    var element = subject(subject);
    var key = new PeerEnds.Key(subject, element.kind(), member);
    if (parent != null && !parent.kind().equals(key.kind())) {
      throw new IllegalArgumentException("wrong peer kind");
    }
    var answer = ends.computeIfAbsent(key, _ -> selectEnds(key, element));
    if (parent != null) answer.parents().add(parent);
    return new PeerQueries.EndAnswer(key.origin(), answer.peers());
  }

  /// Resolve the subject again on every binding, including the proposed design.
  private Element subject(String name) {
    return binding.elements().stream()
        .filter(e -> e.name().equals(name) && e.component().equals(component))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("missing peer " + name));
  }

  List<Element> endAnswer(PeerEnds.Key key) {
    return ends.computeIfAbsent(key, _ -> selectEnds(key, subject(key.subject()))).peers();
  }

  /// Count omissions and misses, excluding both endpoints of the authority chain.
  private PeerEnds.Answer selectEnds(PeerEnds.Key key, Element subject) {
    var kind = declaration(component, key.kind());
    if (!kind.name().equals(subject.kind())
        || !"POSITIONS".equals(kind.members().get(key.member()))) {
      throw new IllegalArgumentException("not a position list on " + subject.name());
    }
    var positions = PeerEnds.ends(subject, key.member());
    var candidates =
        PeerQueries.select(binding, component, key.kind(), target).stream()
            .filter(peer -> !peer.name().equals(key.subject()))
            .toList();
    comparisons += candidates.size();
    var peers =
        candidates.stream()
            .filter(
                peer -> PeerEnds.ends(peer, key.member()).stream().anyMatch(positions::contains))
            .toList();
    return new PeerEnds.Answer(peers);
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
    ends.values().forEach(answer -> answer.peers().forEach(peer -> result.add(peer.name())));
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
    if (!ends.isEmpty()) {
      fields.put(
          "peerEnds",
          PeerQueries.pair(
              component,
              new JsonArray(
                  ends.entrySet().stream()
                      .<JsonValue>map(
                          entry -> entry.getValue().encode(binding, component, entry.getKey()))
                      .toList())));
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

  /// Two members can hold the same saved questions. A different target changes exclusions.
  private record Questions(String target, Map<String, JsonValue> fields) {}

  private static final ScopedValue<Map<Questions, Answer>> REVIEW = ScopedValue.newInstance();
  private static final int REVIEW_LIMIT = 1024;

  /// Each validated set of questions keeps at most one answer during a guarded review.
  public static <T, X extends Throwable> T sharingReplay(ScopedValue.CallableOp<T, X> operation)
      throws X {
    return ScopedValue.where(REVIEW, new LinkedHashMap<Questions, Answer>()).call(operation);
  }

  /// Include even excluded elements, since a changed reference can move a peer into reach.
  /// Locations in the source, solved states and data file members cannot affect a selection.
  private record Subject(
      String name, String component, String kind, Map<String, JsonValue> values) {
    /// Preserve omissions and written values, including references and the members they lead to.
    private static Subject of(SolvedBinding binding, Element element) {
      var declaration =
          binding.metadata().kinds().stream()
              .filter(
                  k -> k.component().equals(element.component()) && k.name().equals(element.kind()))
              .findFirst();
      var values = new LinkedHashMap<String, JsonValue>();
      element
          .members()
          .forEach((name, member) -> {
            if (declaration.isEmpty()
                || !"DATA_FILE".equals(declaration.orElseThrow().members().get(name))) {
              values.put(name, member.value());
            }
          });
      return new Subject(element.name(), element.component(), element.kind(), values);
    }
  }

  /// The whole projection that can influence a query, including registered geometry and settings.
  private record Design(
      List<String> uses,
      List<Kind> kinds,
      List<Group> groups,
      List<Setting> settings,
      Map<String, List<String>> requires,
      Map<ReferencePlace.Target, BoundCalculations.Registration> calculations,
      List<Subject> elements) {
    /// Compare actual declarations and values, leaving callbacks out of the key.
    private static Design of(
        SolvedBinding binding,
        Map<ReferencePlace.Target, BoundCalculations.Registration> calculations) {
      return new Design(
          binding.uses(),
          binding.metadata().kinds(),
          binding.metadata().groups(),
          binding.settings(),
          binding.requires(),
          calculations,
          binding.elements().stream().map(element -> Subject.of(binding, element)).toList());
    }
  }

  /// Only returned views carried digests. Recheck those even when the projected design agrees.
  private record Answer(Design design, Map<String, String> digests, Replay result) {
    private boolean agrees(SolvedBinding binding, Design next) {
      return design.equals(next)
          && digests.entrySet().stream()
              .allMatch(entry -> entry.getValue().equals(digest(binding, entry.getKey())));
    }

    private static String digest(SolvedBinding binding, String name) {
      return HexFormat.of().formatHex(binding.ownDigests().apply(name));
    }
  }

  /// Validated questions and their exact answers, with the names that supplied views.
  public static final class Saved {
    private final String component;
    private final Map<String, JsonValue> fields;
    private final List<Near> near;
    private final Map<PeerNeighborhoods.Key, List<String>> neighborhoods;
    private final Map<PeerEnds.Key, PeerEnds.Row> ends;
    private final List<PeerOrigin> graph;
    private final List<String> membership;
    private final List<Lookup> lookups;
    private final Set<String> views;

    /// The ordinary list can also supply the first view for a neighborhood.
    private Saved(
        String component,
        Map<String, JsonValue> fields,
        Set<String> roots,
        PeerOrigin.Parents ordinary,
        @Nullable String proposed) {
      this.component = component;
      this.fields = Map.copyOf(fields);
      var names = new TreeSet<String>(CodePointOrder.INSTANCE);
      near = readNear(rows("peersNear"), names);
      membership = readNames(rows("peerNames"));
      lookups = readLookups(rows("peerByName"), names);
      names.addAll(roots);
      neighborhoods = PeerNeighborhoods.read(rows("peerNeighborhoods"));
      ends = PeerEnds.read(rows("peerEnds"), component, proposed);
      graph = follow(names, ordinary);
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
      ends = parents.ends;
      graph = parents.graph;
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
          neighborhoods.keySet().stream()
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

    /// A neighborhood needs a reachable view of its subject. An end question needs the exact
    /// supplying query. Validate every edge, then walk from the roots once, including revisits.
    private List<PeerOrigin> follow(Set<String> names, PeerOrigin.Parents ordinary) {
      var pending = new ArrayDeque<PeerOrigin>();
      var byName = new LinkedHashMap<String, List<PeerOrigin>>();
      var byOrigin = new LinkedHashMap<PeerOrigin, List<PeerOrigin>>();
      for (var key : neighborhoods.keySet()) {
        var origin = new PeerOrigin("peerNeighborhoods", key.kind(), new JsonString(key.subject()));
        byName.computeIfAbsent(key.subject(), _ -> new ArrayList<>()).add(origin);
      }
      for (var row : ends.values()) {
        var child = row.key().origin();
        if (row.parents().isEmpty()) pending.add(child);
        for (var parent : row.parents()) {
          var subject = row.key().subject();
          if (!ordinary.supplied(component, parent, subject)
              && !supplied(component, parent, subject)) {
            throw SolveInputs.invalid();
          }
          if (parent.query().equals("peerEnds") || parent.query().equals("peerNeighborhoods")) {
            byOrigin.computeIfAbsent(parent, _ -> new ArrayList<>()).add(child);
          } else {
            pending.add(child);
          }
        }
      }
      names.forEach(name -> pending.addAll(byName.getOrDefault(name, List.of())));
      var visited = new java.util.LinkedHashSet<PeerOrigin>();
      while (!pending.isEmpty()) {
        var query = pending.removeFirst();
        if (!visited.add(query)) continue;
        pending.addAll(byOrigin.getOrDefault(query, List.of()));
        for (var name : returned(query)) {
          if (names.add(name)) pending.addAll(byName.getOrDefault(name, List.of()));
        }
      }
      if (visited.size() != neighborhoods.size() + ends.size()) throw SolveInputs.invalid();
      return List.copyOf(visited);
    }

    /// Only a validated question can supply names for subsequent queries.
    private List<String> returned(PeerOrigin query) {
      if (query.query().equals("peerEnds")) {
        var key = PeerEnds.Key.from(query.kind(), query.argument());
        return Objects.requireNonNull(ends.get(key)).peers().stream()
            .map(PeerQueries.Peer::name)
            .toList();
      }
      return Objects.requireNonNull(
          neighborhoods.get(
              new PeerNeighborhoods.Key(LinkDeclaration.word(query.argument()), query.kind())));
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
      if (origin.query().equals("peerEnds")) {
        var row = ends.get(PeerEnds.Key.from(origin.kind(), origin.argument()));
        return row != null && row.peers().stream().anyMatch(peer -> peer.name().equals(name));
      }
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
              || neighborhoods.keySet().stream().anyMatch(q -> q.kind().equals(kind))
              || ends.keySet().stream().anyMatch(q -> q.kind().equals(kind))
              || lookups.stream().anyMatch(q -> q.kind().equals(kind)));
    }

    /// Repeat every distinct question on the current design, including previously excluded peers.
    public Replay replay(SolvedBinding binding, String target) {
      if (!binding.uses().contains(component)) return new Replay(false, 0);
      if (!REVIEW.isBound()) return repeat(binding, target, null);
      var registrations = BoundCalculations.registrations(binding.calculations());
      if (registrations.isEmpty()) return repeat(binding, target, null);
      var answers = REVIEW.get();
      var previous = answers.get(new Questions(target, fields));
      if (previous == null && answers.size() == REVIEW_LIMIT) return repeat(binding, target, null);
      var design = Design.of(binding, registrations.orElseThrow());
      if (previous != null && previous.agrees(binding, design)) return previous.result();
      return repeat(binding, target, design);
    }

    /// Rebuild the answers and their parent graph on a new binding.
    private Replay repeat(SolvedBinding binding, String target, @Nullable Design design) {
      var current = new PeerSelections(binding, component, target);
      boolean answered = answer(near, q -> current.near(q.kind(), q.boxes()));
      answered &= answer(membership, current::names);
      answered &= answer(lookups, q -> current.lookup(q.kind(), q.name()));
      answered &= answer(graph, q -> replayQuestion(current, q));
      var result =
          new Replay(answered && fields.equals(current.observations()), current.comparisons());
      if (design != null && result.matches()) {
        var digests = new LinkedHashMap<String, String>();
        for (var name : current.viewNames()) digests.put(name, Answer.digest(binding, name));
        REVIEW.get().put(new Questions(target, fields), new Answer(design, digests, result));
      }
      return result;
    }

    /// Rebuild the saved query in the current binding. The full comparison includes every parent
    /// answer, even when the child still has the same peers.
    private void replayQuestion(PeerSelections current, PeerOrigin query) {
      if (query.query().equals("peerNeighborhoods")) {
        current.around(LinkDeclaration.word(query.argument()), query.kind());
        return;
      }
      var key = PeerEnds.Key.from(query.kind(), query.argument());
      var row = Objects.requireNonNull(ends.get(key));
      if (row.parents().isEmpty() != key.subject().equals(current.target)) {
        throw new IllegalArgumentException("changed end subject");
      }
      current.endAnswer(key);
      Objects.requireNonNull(current.ends.get(key)).parents().addAll(row.parents());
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
    return read(fields, ordinary, roots, (solver, origin, name) -> false, null);
  }

  /// Ordinary peers can supply exact origins as well as neighborhood roots.
  public static Saved read(Map<String, JsonValue> fields, PeerQueries.Saved ordinary) {
    return read(fields, ordinary.component(), ordinary.names(), ordinary::supplied, null);
  }

  static Saved proposed(Map<String, JsonValue> fields, String solver, String target) {
    return read(fields, solver, Set.of(target), (owner, origin, name) -> false, target);
  }

  /// All fields belong to one solver, even if there were no matches.
  private static Saved read(
      Map<String, JsonValue> fields,
      String ordinary,
      Set<String> roots,
      PeerOrigin.Parents parents,
      @Nullable String proposed) {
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
    return new Saved(component, fields, roots, parents, proposed);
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
