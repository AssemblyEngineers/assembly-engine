package org.assemblyengine.engine.solve;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// The ordered answer and its compact observation. A failure discards all partial results.
public record WholeOwnership(Saved saved, List<Position> positions) {
  public static final String KEY = "wholeOwnership";

  /// Keep the result independent of the store's working buffers.
  public WholeOwnership {
    positions = List.copyOf(positions);
  }

  /// Why a complete answer cannot be established.
  public enum Reason {
    NO_SNAPSHOT,
    STORE,
    OUTSIDE_CAPTURE,
    EVIDENCE
  }

  /// The two exclusive shapes of the observation.
  public sealed interface Saved permits Complete, Unavailable {
    /// The snapshot selection matters even when the editor has no ownership store.
    default boolean matchesDimension(CapturedWorld world) {
      var dimension =
          switch (this) {
            case Complete complete -> Optional.of(complete.dimension());
            case Unavailable unavailable -> unavailable.dimension();
          };
      return dimension.equals(world.snapshotDimension());
    }

    /// Encode the observation for both the solved context and the guarded review.
    JsonObject json();
  }

  /// The receipt boundary distinguishes a subsequent apply from an earlier write.
  public record Complete(
      String target, String dimension, int count, Fingerprint digest, long through)
      implements Saved {
    @Override
    public JsonObject json() {
      return new JsonObject(
          Map.of(
              "target", new JsonString(target),
              "dimension", new JsonString(dimension),
              "count", new JsonInteger(count),
              "digest", new JsonString(digest.text()),
              "through", new JsonInteger(through)));
    }

    /// A later receipt alone does not change the answer.
    public boolean sameAnswer(Complete other) {
      return target.equals(other.target)
          && dimension.equals(other.dimension)
          && count == other.count
          && digest.equals(other.digest);
    }
  }

  /// A failure of the store as a whole, or the first affected candidate.
  public record Unavailable(
      String target, Optional<String> dimension, Reason reason, Optional<Position> cell)
      implements Saved {
    @Override
    public JsonObject json() {
      return new JsonObject(
          Map.of(
              "target",
              new JsonString(target),
              "dimension",
              dimension.<JsonValue>map(JsonString::new).orElse(JsonNull.NULL),
              "reason",
              new JsonString(reason.name()),
              "cell",
              cell.map(PositionJson::write).orElse(JsonNull.NULL)));
    }
  }

  /// Without a capture even the dimension of the question is unknown.
  public static WholeOwnership withoutSnapshot(String target) {
    return new WholeOwnership(
        new Unavailable(target, Optional.empty(), Reason.NO_SNAPSHOT, Optional.empty()), List.of());
  }

  /// Validate both the shape and the scope before a saved observation enters replay.
  public static Saved read(JsonValue value) {
    var fields = ((JsonObject) value).members();
    String target = ((JsonString) Objects.requireNonNull(fields.get("target"))).value();
    int dot = target.indexOf('.');
    if (dot < 0) new Name(target);
    else ElementScope.of(target.substring(0, dot)).requireFull(target);
    var raw = Objects.requireNonNull(fields.get("dimension"));
    String dimension = raw == JsonNull.NULL ? "" : ((JsonString) raw).value();
    if (raw != JsonNull.NULL && !ResourceLocation.isValid(dimension)) throw SolveInputs.invalid();
    if (fields.keySet().equals(Set.of("target", "dimension", "count", "digest", "through"))) {
      return complete(target, dimension, fields);
    }
    if (!fields.keySet().equals(Set.of("target", "dimension", "reason", "cell")))
      throw SolveInputs.invalid();
    var reason =
        Reason.valueOf(((JsonString) Objects.requireNonNull(fields.get("reason"))).value());
    var at = Objects.requireNonNull(fields.get("cell"));
    boolean needsCell = reason == Reason.OUTSIDE_CAPTURE || reason == Reason.EVIDENCE;
    if (needsCell != (at != JsonNull.NULL) || (reason == Reason.NO_SNAPSHOT) != dimension.isEmpty())
      throw SolveInputs.invalid();
    return new Unavailable(
        target,
        dimension.isEmpty() ? Optional.empty() : Optional.of(dimension),
        reason,
        needsCell ? Optional.of(BuilderQueries.position(at)) : Optional.empty());
  }

  /// Reject inconsistent counts, digests and receipt boundaries.
  private static Complete complete(String target, String dimension, Map<String, JsonValue> fields) {
    int count =
        Math.toIntExact(((JsonInteger) Objects.requireNonNull(fields.get("count"))).value());
    long through = ((JsonInteger) Objects.requireNonNull(fields.get("through"))).value();
    var digest =
        new Fingerprint(((JsonString) Objects.requireNonNull(fields.get("digest"))).value());
    if (count < 0
        || through < 0
        || dimension.isEmpty()
        || (count == 0 && !digest.equals(Fingerprint.of(new JsonArray(List.of()))))
        || (count > 0 && through == 0)) throw SolveInputs.invalid();
    return new Complete(target, dimension, count, digest, through);
  }

  /// Hash the canonical array one row at a time, retaining just the last state encoding.
  public static final class Digest {
    private final MessageDigest hash;
    private CapturedWorld.@Nullable State previous;
    private byte[] state = new byte[0];
    private int count;

    /// Open the canonical array.
    public Digest() {
      try {
        hash = MessageDigest.getInstance("SHA-256");
      } catch (NoSuchAlgorithmException missing) {
        throw new IllegalStateException("every Java platform provides SHA-256", missing);
      }
      hash.update((byte) '[');
    }

    /// Add one position and its exact observed state in answer order.
    public void add(Position at, CapturedWorld.State found) {
      if (count++ > 0) hash.update((byte) ',');
      if (!found.equals(previous)) {
        previous = found;
        state = CanonicalJson.write(SolveInputs.state(found));
      }
      hash.update((byte) '[');
      hash.update(CanonicalJson.write(PositionJson.write(at)));
      hash.update((byte) ',');
      hash.update(state);
      hash.update((byte) ']');
    }

    /// Close the array and record its size and fingerprint.
    public Complete finish(String target, String dimension, long through) {
      hash.update((byte) ']');
      return new Complete(
          target,
          dimension,
          count,
          new Fingerprint("sha256:" + HexFormat.of().formatHex(hash.digest())),
          through);
    }
  }
}
