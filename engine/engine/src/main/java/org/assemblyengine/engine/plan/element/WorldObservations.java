package org.assemblyengine.engine.plan.element;

import static org.assemblyengine.engine.plan.element.SolvedData.invalid;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.SolveInputs.Query;
import org.assemblyengine.engine.solve.SolveInputs.Read;
import org.assemblyengine.sync.protocol.Content.Plain;
import org.jspecify.annotations.Nullable;

/// Checks world observations in wire order without retaining a tree of the recorded rows.
final class WorldObservations {
  private static final int MAX_BIOME_ID_LENGTH = 256;
  private static final Pattern BIOME_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

  /// Whether any recorded projection differed from the selected snapshot.
  enum Comparison {
    MATCH,
    STALE
  }

  private final CanonicalStream input;
  private final @Nullable CapturedWorld world;
  private @Nullable Plain lastState;
  private @Nullable String lastBiome;
  private boolean matches = true;

  WorldObservations(CanonicalStream input, @Nullable CapturedWorld world) {
    this.input = input;
    this.world = world;
  }

  /// Consumes the whole array even after a mismatch: a malformed later row makes the file invalid.
  Comparison read(Token firstRow) throws NotCanonical {
    Query previous = null;
    boolean previousUnknown = false;
    for (Token row = firstRow; row != Token.END_ARRAY; row = input.next()) {
      if (row != Token.START_ARRAY) throw invalid();
      Query query = query();
      if (previous != null && previous.compareTo(query) >= 0) throw invalid();
      Token token = input.next();
      boolean unknown = token == Token.NULL;
      if (previous != null
          && previous.read() == Read.ENTITY
          && query.read() == Read.STATE
          && samePosition(previous, query)
          && previousUnknown != unknown) throw invalid();

      switch (query.read()) {
        case BIOME -> biome(query, token);
        case ENTITY -> entity(query, token);
        case STATE -> state(query, token);
      }
      require(Token.END_ARRAY);
      previous = query;
      previousUnknown = unknown;
    }
    return matches ? Comparison.MATCH : Comparison.STALE;
  }

  /// Decodes the key without boxing its coordinates or building a JSON position.
  private Query query() throws NotCanonical {
    require(Token.STRING);
    Read read =
        switch (input.string()) {
          case "biome" -> Read.BIOME;
          case "entity" -> Read.ENTITY;
          case "state" -> Read.STATE;
          default -> throw invalid();
        };

    require(Token.START_ARRAY);
    var query = new Query(axis(), axis(), axis(), read);
    require(Token.END_ARRAY);
    return query;
  }

  private static boolean samePosition(Query left, Query right) {
    return left.x() == right.x() && left.y() == right.y() && left.z() == right.z();
  }

  /// Refuses coordinates outside the signed range of the solver's world reads.
  private int axis() throws NotCanonical {
    require(Token.INTEGER);
    long value = input.integer();
    if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) throw invalid();
    return (int) value;
  }

  /// Checks the biome id even after a stale row. Neighboring cells often share a biome.
  private void biome(Query query, Token token) throws NotCanonical {
    if (token != Token.STRING && token != Token.NULL) throw invalid();
    String expected = token == Token.NULL ? null : input.string();
    if (expected != null && !expected.equals(lastBiome)) {
      if (expected.length() > MAX_BIOME_ID_LENGTH || !BIOME_ID.matcher(expected).matches())
        throw invalid();
      lastBiome = expected;
    }
    CapturedWorld snapshot = world;
    if (snapshot != null && matches) {
      matches =
          Objects.equals(expected, snapshot.biome(query.x(), query.y(), query.z()).orElse(null));
    }
  }

  /// Compares entity presence without reading a block or its payload.
  private void entity(Query query, Token token) {
    if (token != Token.TRUE && token != Token.FALSE && token != Token.NULL) throw invalid();
    CapturedWorld snapshot = world;
    if (snapshot == null || !matches) return;

    var current = snapshot.entity(query.x(), query.y(), query.z());
    matches =
        current.isEmpty()
            ? token == Token.NULL
            : token == (current.orElseThrow() ? Token.TRUE : Token.FALSE);
  }

  /// Compares knownness, block and exact properties without a JSON copy of either state.
  private void state(Query query, Token token) throws NotCanonical {
    if (token != Token.START_ARRAY && token != Token.NULL) throw invalid();
    Plain expected = token == Token.NULL ? null : readState();
    CapturedWorld snapshot = world;
    if (snapshot == null || !matches) return;

    var current = snapshot.state(query.x(), query.y(), query.z());
    if (current.isEmpty() || expected == null) {
      matches = current.isEmpty() && expected == null;
      return;
    }
    var actual = current.orElseThrow();
    matches =
        actual.block().equals(expected.block())
            && actual.properties().equals(expected.properties());
  }

  /// Reuses the checked protocol value for neighboring cells with the same stored state.
  private Plain readState() throws NotCanonical {
    require(Token.STRING);
    String block = input.string();
    require(Token.START_OBJECT);
    Token first = input.next();
    Map<String, String> properties = first == Token.END_OBJECT ? Map.of() : properties(first);
    require(Token.END_ARRAY);

    var cached = lastState;
    if (cached != null && cached.block().equals(block) && cached.properties().equals(properties))
      return cached;
    try {
      var state = new Plain(block, properties);
      lastState = state;
      return state;
    } catch (IllegalArgumentException malformed) {
      throw new SolvedData.InvalidContext(malformed);
    }
  }

  /// Collects the exact string properties of this state; the canonical reader checks key order.
  private Map<String, String> properties(Token first) throws NotCanonical {
    var values = new LinkedHashMap<String, String>();
    for (Token token = first; token != Token.END_OBJECT; token = input.next()) {
      if (token != Token.KEY) throw invalid();
      String key = input.string();
      require(Token.STRING);
      values.put(key, input.string());
    }
    return values;
  }

  private void require(Token expected) throws NotCanonical {
    if (input.next() != expected) throw invalid();
  }
}
