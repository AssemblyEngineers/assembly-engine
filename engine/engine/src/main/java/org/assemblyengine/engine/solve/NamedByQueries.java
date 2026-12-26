package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.jspecify.annotations.Nullable;

/// The members a solve asked the namers of its target through, with the names each gave, as a saved
/// solve depends on them.
///
/// One instance serves one solve, and is not safe for use from several threads.
public final class NamedByQueries {
  private final EditorResult.SolvedBinding binding;
  private final String target;
  private final SortedMap<String, List<String>> asked = new TreeMap<>(CodePointOrder.INSTANCE);

  /// Starts the queries of one solve of the target.
  public NamedByQueries(EditorResult.SolvedBinding binding, String target) {
    this.binding = binding;
    this.target = target;
  }

  /// The names of the elements but the target that name it in a member of the name, in code point
  /// order, which the solve depends on from then on.
  public List<String> ask(String member) {
    return asked.computeIfAbsent(member, asking -> select(binding, asking, target));
  }

  /// Every member asked about with its names, or empty when the solve asked about none.
  public Optional<JsonArray> observation() {
    if (asked.isEmpty()) return Optional.empty();
    var members = new ArrayList<JsonValue>(asked.size());
    for (var entry : asked.entrySet()) {
      var names = entry.getValue().stream().<JsonValue>map(JsonString::new).toList();
      members.add(PeerQueries.pair(entry.getKey(), new JsonArray(names)));
    }
    return Optional.of(new JsonArray(members));
  }

  /// Reads a recorded query after the caller has consumed the observation's opening array.
  public static Saved read(CanonicalStream input) throws NotCanonical {
    var members = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
    String previous = "";
    for (Token row = input.next(); row != Token.END_ARRAY; row = input.next()) {
      if (row != Token.START_ARRAY) throw SolveInputs.invalid();
      var entry = PeerQueries.items(input.value());
      String member = PeerQueries.after(previous, entry.getFirst());
      members.put(member, names((JsonArray) entry.getLast()));
      previous = member;
    }
    if (members.isEmpty()) throw SolveInputs.invalid();
    return new Saved(members);
  }

  /// The recorded names of one member, each once and in code point order.
  private static List<String> names(JsonArray recorded) {
    var names = new ArrayList<String>();
    String previous = "";
    for (JsonValue value : recorded.elements()) {
      previous = PeerQueries.after(previous, value);
      names.add(previous);
    }
    return List.copyOf(names);
  }

  /// The extension elements but the target that name it in the member, those of a library among
  /// them.
  private static List<String> select(
      EditorResult.SolvedBinding binding, String member, String target) {
    var namers = namers(binding.metadata(), member);
    return binding.elements().stream()
        .filter(element ->
            !element.component().equals("kernel")
                && !element.name().equals(target)
                && names(namers.get(KindName.of(element)), element, member, target))
        .map(EditorResult.Element::name)
        .sorted(CodePointOrder.INSTANCE)
        .toList();
  }

  /// The kinds whose member of the name names elements itself, found once for all the elements. A
  /// member of records and a word are of other types, whatever they hold.
  private static Map<KindName, EditorResult.Kind> namers(
      EditorResult.Metadata metadata, String member) {
    var namers = new LinkedHashMap<KindName, EditorResult.Kind>();
    for (var kind : metadata.kinds()) {
      if (namesElements(kind.members().get(member))) {
        namers.put(new KindName(kind.component(), kind.name()), kind);
      }
    }
    return namers;
  }

  /// Whether the member of an element of such a kind names the target, as written or by default.
  private static boolean names(
      EditorResult.@Nullable Kind kind,
      EditorResult.Element element,
      String member,
      String target) {
    return kind != null
        && kind.named(element, member).filter(named -> holds(named, target)).isPresent();
  }

  /// Whether a member of the type names elements, one or a list of them. A kind that declares no
  /// such member has no type for it.
  private static boolean namesElements(@Nullable String type) {
    return "ELEMENT".equals(type) || "ELEMENTS".equals(type);
  }

  private static boolean holds(JsonValue named, String target) {
    var name = new JsonString(target);
    return named instanceof JsonArray array ? array.elements().contains(name) : named.equals(name);
  }

  /// A kind as two components that give it one name keep apart.
  private record KindName(String component, String name) {
    static KindName of(EditorResult.Element element) {
      return new KindName(element.component(), element.kind());
    }
  }

  /// What a saved solve was told of the elements that name its target.
  ///
  /// @param members the names given for each member asked about, by member
  public record Saved(SortedMap<String, List<String>> members) {
    /// Copies the members.
    public Saved {
      members = Collections.unmodifiableSortedMap(new TreeMap<>(members));
    }

    /// Whether each member is named by the same elements now.
    public boolean matches(EditorResult.SolvedBinding binding, String target) {
      return members.entrySet().stream()
          .allMatch(asked -> select(binding, asked.getKey(), target).equals(asked.getValue()));
    }
  }
}
