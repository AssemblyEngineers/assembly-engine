package org.assemblyengine.cli;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.assemblyengine.authoring.api.Problem.ValueMode;
import org.assemblyengine.authoring.api.Problem.ValueSource;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.ValueAnswer;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.solve.PeerAreaIntersections;
import org.assemblyengine.engine.solve.PublishedValue;
import org.assemblyengine.engine.solve.ValueEvidence;
import org.assemblyengine.engine.solve.ValueQueries;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.ValueKey;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.serve.ToolBinding;
import org.jspecify.annotations.Nullable;

/// One attempt's authority, mandatory outputs and sticky refusal. A callback cannot clear a wait.
final class WorkerValues {
  private final EditorResult.Kind kind;
  private final EditorResult.Element target;
  private final ToolBinding capture;
  private final String solver;
  private final @Nullable ValueQueries queries;
  private final Map<ValueKey, PublishedValue> outputs = new LinkedHashMap<>();
  private @Nullable String refusal;
  private final Map<String, List<JsonValue>> waits = new LinkedHashMap<>();
  private final List<String> reasons = new ArrayList<>();

  /// Bind to the same captured files and currentness facts as the rest of the problem.
  WorkerValues(
      ToolBinding capture,
      EditorResult.Kind kind,
      EditorResult.Element target,
      EditorResult.SolvedBinding binding,
      String solver,
      @Nullable WorldLayout layout) {
    this.kind = kind;
    this.target = target;
    this.capture = capture;
    this.solver = solver;
    queries =
        layout != null && layout.features().contains(WorldFormat.PUBLISHED_VALUES)
            ? new ValueQueries(
                binding, layout.scope(), WorkerBinding.local(target.name()), solver, this::current)
            : null;
    if (queries == null && !kind.values().equals(ValueDeclarations.none())) throw refuseFeature();
  }

  /// The committed or staged slot must be current in the captured compile.
  private Optional<ValueEvidence> current(String name, String member) {
    String full = WorkerBinding.qualified(target.name(), name);
    var element =
        capture.facts().elements().stream()
            .filter(e -> e.name().equals(full))
            .findFirst()
            .orElseThrow();
    if (element.solved().get(member) != EditorResult.SolveState.CURRENT) return Optional.empty();
    var authoring = capture.facts().authoring().orElseThrow();
    var files = Objects.requireNonNull(authoring.files().get(full));
    String path = Objects.requireNonNull(files.get(member));
    var bytes = Objects.requireNonNull(authoring.data().get(path)).bytes();
    var record =
        Engine.solvedValues(bytes)
            .orElseThrow(
                () -> new IllegalArgumentException(full + " has invalid published value evidence"));
    if (!record.element().equals(full) || !record.member().equals(member)) {
      throw new IllegalArgumentException(full + " has a different solved binding");
    }
    return Optional.of(record);
  }

  /// The object identity, never the supplied name, grants permission.
  private record Handle(Name name, WorkerValues owner, ValueQueries.Source source)
      implements ValueSource {}

  private ValueSource handle(ValueQueries.Source source) {
    return new Handle(new Name(source.name()), this, source);
  }

  /// Resolve a direct reference in the captured member.
  ValueSource reference(Name member, int index) {
    return checked(() -> handle(reader().reference(member, index)));
  }

  /// Reuse the peer membership rule without exposing a view.
  List<ValueSource> members(Name peerKind) {
    return checked(() -> reader().members(peerKind).stream().map(this::handle).toList());
  }

  /// Keep the unexpanded boxes in the selection evidence.
  List<ValueSource> near(Name peerKind, List<Box> boxes) {
    return checked(() -> {
      var query =
          new PeerAreaIntersections.Query(
              List.copyOf(boxes).stream().map(WorkerProblem::boundBox).toList());
      return reader().near(peerKind, query).stream().map(this::handle).toList();
    });
  }

  /// A stale answer is visible to the solver but never permits an accepted solution.
  ValueAnswer value(ValueSource source, ValueKey key, ValueMode mode) {
    try {
      return checked(() -> {
        if (!(source instanceof Handle selected) || selected.owner() != this) {
          throw new IllegalArgumentException("Foreign published value source");
        }
        var result = enabled().ask(selected.source(), key, ValueQueries.Mode.valueOf(mode.name()));
        return result.map(WorkerValues::answer).orElseGet(ValueAnswer.Absent::new);
      });
    } catch (ValueQueries.Wait stale) {
      waits.computeIfAbsent(stale.producer(), _ -> new ArrayList<>()).add(stale.evidence());
      reasons.add(Objects.toString(stale.getMessage(), "Stale producer"));
      return new ValueAnswer.Stale();
    }
  }

  /// The API sees typed data alone, with no access to the producer's private bytes.
  private static ValueAnswer answer(PublishedValue value) {
    if (value.unavailable())
      return new ValueAnswer.Unavailable(value.size(), value.declaration().limit());
    if (value.value() instanceof JsonInteger number)
      return new ValueAnswer.IntegerValue(number.value());
    return new ValueAnswer.Positions(
        ((JsonArray) value.value()).elements().stream().map(PublishedValue::position).toList());
  }

  /// Reject output for an undeclared member or a second publication even if the solver catches it.
  void publish(Name member, ValueKey key, ValueAnswer value) {
    checked(() -> {
      if (!enabled().canUse(key))
        throw new IllegalArgumentException("Undeclared component " + key.component());
      var declaration =
          kind.values().publications().stream()
              .filter(p -> p.member().equals(member) && p.key().equals(key))
              .findFirst()
              .orElseThrow(() -> new IllegalArgumentException("Undeclared publication " + key));
      var projection =
          switch (value) {
            case ValueAnswer.IntegerValue number ->
                PublishedValue.integer(declaration, number.value());
            case ValueAnswer.Positions positions ->
                PublishedValue.positions(declaration, positions.positions());
            case ValueAnswer.Absent _, ValueAnswer.Unavailable _, ValueAnswer.Stale _ ->
                throw new IllegalArgumentException("Expected a typed publication " + key);
          };
      if (outputs.putIfAbsent(key, projection) != null) {
        throw new IllegalArgumentException("Duplicate publication " + key);
      }
      return projection;
    });
  }

  /// All outputs and observations are fixed before staging the first file.
  void check(Solution solution) {
    if (refusal != null) throw new IllegalArgumentException(refusal);
    if (!waits.isEmpty()) throw new IllegalArgumentException(String.join(", ", reasons));
    var members = new LinkedHashSet<Name>();
    members.add(solution.member());
    solution.others().forEach(other -> members.add(other.member()));
    for (var output : outputs.values()) {
      if (!members.contains(output.declaration().member())) {
        throw new IllegalArgumentException("Publication for an omitted solved member");
      }
    }
  }

  /// Preserve version 1 for unrelated solvers, including those in an opted-in world.
  byte[] envelope(Name member, byte[] context, byte[] payload) {
    if (kind.values().equals(ValueDeclarations.none()))
      return Engine.solvedEnvelope(context, payload);
    var publications =
        outputs.values().stream()
            .filter(value -> value.declaration().member().equals(member))
            .toList();
    var record =
        new ValueEvidence(
            target.name(),
            member.text(),
            target.component(),
            kind.name(),
            solver,
            kind.values(),
            publications,
            enabled().observations());
    return Engine.solvedEnvelope(context, payload, record);
  }

  /// A blocked attempt reports its producer without staging any outputs.
  Map<String, String> waitingFor() {
    if (refusal != null) return Map.of();
    var result = new LinkedHashMap<String, String>();
    waits.forEach((source, rows) ->
        result.put(
            source, new String(CanonicalJson.write(new JsonArray(rows)), StandardCharsets.UTF_8)));
    return result;
  }

  /// Validate even when the callback ignores a refused read.
  private <T> T checked(Supplier<T> action) {
    try {
      return action.get();
    } catch (IllegalArgumentException | NullPointerException refused) {
      refusal = Objects.toString(refused.getMessage(), "Invalid published value question");
      throw refused;
    }
  }

  /// A selector also records evidence, even when it returns no names.
  private ValueQueries reader() {
    if (kind.values().reads().isEmpty())
      throw new IllegalArgumentException("Undeclared published value read");
    return enabled();
  }

  /// Only the world's explicit declaration permits these operations.
  private ValueQueries enabled() {
    if (queries == null) throw refuseFeature();
    return queries;
  }

  private IllegalArgumentException refuseFeature() {
    refusal = "This world requires the published_values feature for this solver";
    return new IllegalArgumentException(refusal);
  }

  /// A values-only member may reveal design data, but cannot supply file contents.
  void refuseFile(String name) {
    refusal = target.name() + " cannot read the file of " + name + " through a values-only member";
    throw new IllegalArgumentException(refusal);
  }
}
