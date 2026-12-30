package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// Effective kit references and file digests for the surfaces a solver asked for.
public final class SurfaceReads {
  /// Starts with no surface requests.
  public SurfaceReads() {}

  /// One kit member of the target or a directly named element.
  public record Read(String element, String member, String reference, Fingerprint digest) {}

  private final Map<String, Read> reads = new TreeMap<>(CodePointOrder.INSTANCE);

  /// A pair of language names has a unique spelling because neither can contain a dot.
  private static String key(String element, String member) {
    return element + "." + member;
  }

  /// The same captured member can supply many surfaces during a solve.
  public synchronized void record(String element, String member, String reference, byte[] bytes) {
    reads.computeIfAbsent(
        key(element, member), _ -> new Read(element, member, reference, Fingerprint.of(bytes)));
  }

  /// An unanswered surface question contributes no field to the solved context.
  public synchronized Optional<JsonArray> observation() {
    if (reads.isEmpty()) return Optional.empty();
    var rows = new ArrayList<JsonValue>();
    for (Read read : reads.values()) {
      rows.add(
          new JsonArray(
              List.of(
                  new JsonString(read.element()),
                  new JsonString(read.member()),
                  new JsonString(read.reference()),
                  new JsonString(read.digest().text()))));
    }
    return Optional.of(new JsonArray(rows));
  }

  /// A saved field is a nonempty sequence of distinct, ordered element and member pairs.
  public static List<Read> read(CanonicalStream input, Predicate<String> validReference)
      throws NotCanonical {
    SolveInputs.require(input, CanonicalStream.Token.START_ARRAY);
    var saved = new ArrayList<Read>();
    String previous = "";
    for (var row : LinkDeclaration.array(input.value())) {
      var fields = LinkDeclaration.exact(row, 4);
      String element = LinkDeclaration.word(fields.get(0));
      String member = LinkDeclaration.word(fields.get(1));
      String reference = LinkDeclaration.text(fields.get(2));
      String current = key(element, member);
      if (CodePointOrder.INSTANCE.compare(previous, current) >= 0
          || !validReference.test(reference)) {
        throw SolveInputs.invalid();
      }
      var digest =
          Fingerprint.parse(LinkDeclaration.text(fields.get(3))).orElseThrow(SolveInputs::invalid);
      saved.add(new Read(element, member, reference, digest));
      previous = current;
    }
    if (saved.isEmpty()) throw SolveInputs.invalid();
    return List.copyOf(saved);
  }
}
