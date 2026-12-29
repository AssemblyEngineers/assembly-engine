package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.extension.api.Name;
import org.jspecify.annotations.Nullable;

/// The kinds a solve asked the peers of, with the name and own digest of each peer, as a saved
/// solve depends on them. The kinds are those of the component of the solver, which need not be the
/// one of the target, and two components can register a kind of one name, so the record holds which
/// component asked.
///
/// One instance serves one solve, and is not safe for use from several threads.
public final class PeerQueries {
  private static final int ENTRY = 2;
  private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

  private final EditorResult.SolvedBinding binding;
  private final String component;
  private final String target;
  private final SortedMap<String, List<Peer>> asked = new TreeMap<>(CodePointOrder.INSTANCE);
  private final PeerSelections selections;

  /// A peer as a saved solve holds it.
  ///
  /// @param name the element's name
  /// @param digest the digest of its own members as lowercase hexadecimal digits
  public record Peer(String name, String digest) {}

  /// Starts the queries of one solve of the target by a solver of the component.
  public PeerQueries(EditorResult.SolvedBinding binding, String component, String target) {
    this.binding = binding;
    this.component = component;
    this.target = target;
    this.selections = new PeerSelections(binding, component, target);
  }

  /// Filters the solver's peers by the target's query boxes and both declared reaches.
  public List<EditorResult.Element> near(String kind, PeerAreaIntersections.Query boxes) {
    return selections.near(kind, boxes);
  }

  /// The full declared place of the target is the root of a proposed view.
  public List<EditorResult.Element> nearTarget(String kind) {
    return neighborhood(target, kind);
  }

  /// Queries the full place of a returned peer. Only the subject is excluded from the answer.
  public List<EditorResult.Element> around(String subject, String kind) {
    if (!viewNames().contains(subject)) throw new IllegalArgumentException("not a returned peer");
    return neighborhood(subject, kind);
  }

  /// Replay of a recorded origin already has its subject's authority from the saved query graph.
  List<EditorResult.Element> neighborhood(String subject, String kind) {
    return selections.around(subject, kind);
  }

  /// One question supplies a single origin for all of its restricted views.
  public record EndAnswer(PeerOrigin origin, List<EditorResult.Element> peers) {
    /// Freeze the returned views for this question.
    public EndAnswer {
      peers = List.copyOf(peers);
    }
  }

  /// Ask from the actual target of this binding.
  public EndAnswer atEnds(String member) {
    return selections.atEnds(target, member, null);
  }

  /// The worker has verified the identity of the view and its supplying query.
  public EndAnswer atEnds(String subject, String member, PeerOrigin parent) {
    if (subject.equals(target) || !viewNames().contains(subject)) {
      throw new IllegalArgumentException("not a returned peer");
    }
    return selections.atEnds(subject, member, java.util.Objects.requireNonNull(parent));
  }

  /// Recheck the exact parent of a projected design question.
  List<EditorResult.Element> endAnswer(PeerEnds.Key key) {
    return selections.endAnswer(key);
  }

  /// Records membership without reading any peer digest.
  public List<String> names(String kind) {
    return selections.names(kind);
  }

  /// Records the requested peer's own digest or the absence of a match.
  public Optional<EditorResult.Element> lookup(String kind, String name) {
    return selections.lookup(kind, name);
  }

  /// The optional fields of the direct queries, independent of the ordinary peer list.
  public java.util.Map<String, JsonValue> selections() {
    return selections.observations();
  }

  /// The scope of member observations includes only peers returned as views.
  public Set<String> viewNames() {
    var views = new TreeSet<String>(CodePointOrder.INSTANCE);
    views.addAll(names(asked));
    views.addAll(selections.viewNames());
    return Collections.unmodifiableSet(views);
  }

  /// Counts distinct nearby, membership and by-name comparisons in this solve.
  public long comparisons() {
    return selections.comparisons();
  }

  /// The elements of a kind of the component but the target, in code point order of name, which the
  /// solve depends on from then on.
  ///
  /// @throws IllegalArgumentException when the component registers no element kind of the name
  public List<EditorResult.Element> ask(String kind) {
    if (!registers(binding.metadata(), component, kind)) {
      throw new IllegalArgumentException(component + " registers no element kind " + kind);
    }
    var peers = select(binding, component, kind, target);
    asked.computeIfAbsent(kind, _ -> recorded(binding, peers));
    return peers;
  }

  /// The component and every kind asked about with its peers, or empty when the solve asked about
  /// none.
  public Optional<JsonArray> observation() {
    if (asked.isEmpty()) return Optional.empty();
    var kinds = new ArrayList<JsonValue>(asked.size());
    for (var entry : asked.entrySet()) {
      kinds.add(pair(entry.getKey(), encodePeers(entry.getValue())));
    }
    return Optional.of(pair(component, new JsonArray(kinds)));
  }

  private static Set<String> names(SortedMap<String, List<Peer>> kinds) {
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    kinds.values().forEach(peers -> peers.forEach(peer -> names.add(peer.name())));
    return Collections.unmodifiableSet(names);
  }

  static JsonArray pair(String name, JsonValue value) {
    return new JsonArray(List.of(new JsonString(name), value));
  }

  /// Reads a recorded query after the caller has consumed the observation's opening array.
  public static Saved read(CanonicalStream input) throws NotCanonical {
    SolveInputs.require(input, Token.STRING);
    String component = input.string();
    if (!Forms.COMPONENT_ID.matcher(component).matches()) throw SolveInputs.invalid();
    SolveInputs.require(input, Token.START_ARRAY);
    var kinds = new TreeMap<String, List<Peer>>(CodePointOrder.INSTANCE);
    String previous = "";
    for (Token row = input.next(); row != Token.END_ARRAY; row = input.next()) {
      if (row != Token.START_ARRAY) throw SolveInputs.invalid();
      var entry = items(input.value());
      String kind = after(previous, entry.getFirst());
      kinds.put(kind, peers((JsonArray) entry.getLast()));
      previous = kind;
    }
    if (kinds.isEmpty()) throw SolveInputs.invalid();
    SolveInputs.require(input, Token.END_ARRAY);
    return new Saved(component, kinds);
  }

  /// The recorded peers of one kind, each once and in code point order of name.
  static JsonArray encodePeers(List<Peer> peers) {
    return new JsonArray(
        peers.stream()
            .<JsonValue>map(peer -> pair(peer.name(), new JsonString(peer.digest())))
            .toList());
  }

  /// Each returned peer has exactly one name and a lowercase digest, in name order.
  static List<Peer> peers(JsonArray rows) {
    var peers = new ArrayList<Peer>();
    String previous = "";
    for (JsonValue row : rows.elements()) {
      var fields = items(row);
      String name = after(previous, fields.getFirst());
      String digest = ((JsonString) fields.getLast()).value();
      if (!DIGEST.matcher(digest).matches()) throw SolveInputs.invalid();
      peers.add(new Peer(name, digest));
      previous = name;
    }
    return List.copyOf(peers);
  }

  /// A recorded name, which has to sort after the one before it.
  static String after(String previous, JsonValue value) {
    String name = new Name(((JsonString) value).value()).text();
    if (CodePointOrder.INSTANCE.compare(previous, name) >= 0) throw SolveInputs.invalid();
    return name;
  }

  /// The two items of a recorded row.
  static List<JsonValue> items(JsonValue value) {
    var items = ((JsonArray) value).elements();
    if (items.size() != ENTRY) throw SolveInputs.invalid();
    return items;
  }

  static boolean registers(EditorResult.Metadata metadata, String component, String kind) {
    return metadata.kinds().stream()
        .anyMatch(
            declared -> declared.component().equals(component) && declared.name().equals(kind));
  }

  /// The peers of a kind of a component for the target. A library's elements are among them, as the
  /// design has them.
  static List<EditorResult.Element> select(
      EditorResult.SolvedBinding binding, String component, String kind, @Nullable String target) {
    return binding.elements().stream()
        .filter(element ->
            element.component().equals(component)
                && element.kind().equals(kind)
                && !element.name().equals(target))
        .sorted(Comparator.comparing(EditorResult.Element::name, CodePointOrder.INSTANCE))
        .toList();
  }

  /// The peers as a saved solve holds them.
  static List<Peer> recorded(EditorResult.SolvedBinding binding, List<EditorResult.Element> peers) {
    return peers.stream()
        .map(element -> {
          byte[] digest = binding.ownDigests().apply(element.name());
          return new Peer(element.name(), HexFormat.of().formatHex(digest));
        })
        .toList();
  }

  /// What a saved solve was told of the peers it asked about.
  ///
  /// @param component the component of the solver
  /// @param kinds the peers of each kind asked about, by kind
  public record Saved(String component, SortedMap<String, List<Peer>> kinds) {
    /// Copies the kinds.
    public Saved {
      kinds = Collections.unmodifiableSortedMap(new TreeMap<>(kinds));
    }

    /// Whether the site still uses the component, the component still registers each kind, and each
    /// kind has the same peers with the same own digests.
    public boolean matches(EditorResult.SolvedBinding binding, String target) {
      return binding.uses().contains(component)
          && kinds.entrySet().stream()
              .allMatch(kind ->
                  registers(binding.metadata(), component, kind.getKey())
                      && recorded(binding, select(binding, component, kind.getKey(), target))
                          .equals(kind.getValue()));
    }

    /// The names of the peers of every kind.
    public Set<String> names() {
      return PeerQueries.names(kinds);
    }

    /// Ordinary peers are identified by the solver's component and the requested kind.
    public boolean supplied(String solver, PeerOrigin origin, String name) {
      return origin.query().equals("peers")
          && component.equals(solver)
          && kinds.getOrDefault(origin.kind(), List.of()).stream()
              .anyMatch(peer -> peer.name().equals(name));
    }
  }
}
