package org.assemblyengine.engine.plan.element;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.LibraryPath;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.engine.solve.SavedChoice;
import org.assemblyengine.engine.solve.BlockDefaultObservations;
import org.assemblyengine.engine.solve.BuilderQueries;
import org.assemblyengine.engine.solve.CapturedSolverInputs.PhysicalCheck;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.CurrentInputs;
import org.assemblyengine.engine.solve.DesignLinks;
import org.assemblyengine.engine.solve.FirstBlockQueries;
import org.assemblyengine.engine.solve.InheritanceObservations;
import org.assemblyengine.engine.solve.KitReferences;
import org.assemblyengine.engine.solve.LoweredBlockObservations;
import org.assemblyengine.engine.solve.MemberDefaultObservations;
import org.assemblyengine.engine.solve.NamedByQueries;
import org.assemblyengine.engine.solve.OriginalBlocks;
import org.assemblyengine.engine.solve.PeerAreaIntersections;
import org.assemblyengine.engine.solve.PeerOrigin;
import org.assemblyengine.engine.solve.PeerQueries;
import org.assemblyengine.engine.solve.PeerSelections;
import org.assemblyengine.engine.solve.ProposedAnswers;
import org.assemblyengine.engine.solve.SolveInputs;
import org.assemblyengine.engine.solve.SolveInputs.AreaObservation;
import org.assemblyengine.engine.solve.StrandedQueries;
import org.assemblyengine.engine.solve.SurfaceReads;
import org.assemblyengine.engine.solve.ValueEvidence;
import org.assemblyengine.engine.solve.ValueQueries;
import org.assemblyengine.engine.solve.WholeOwnership;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.jspecify.annotations.Nullable;

/// Framing and structural checks for a solved-data file.
public final class SolvedData {
  private static final int HEADER_SIZE = 13;
  private static final int MAGIC_SIZE = 8;
  private static final int VERSION_OFFSET = 8;
  private static final int FORMAT_VERSION = 1;
  private static final int VALUES_VERSION = 2;
  private static final int CONTEXT_LENGTH_OFFSET = 9;
  private static final int CONTEXT_LENGTH_SIZE = 4;
  private static final int PAIR_SIZE = 2;
  private static final int GROUP_SIZE = 4;
  private static final int DECLARATION_SIZE = 6;
  private static final int FIELD_SIZE = 5;
  private static final int POSITION_SIZE = 3;
  private static final int FIRST_INDEX = 0;
  private static final int SECOND_INDEX = 1;
  private static final int THIRD_INDEX = 2;
  private static final int FOURTH_INDEX = 3;
  private static final int FIFTH_INDEX = 4;
  private static final int SIXTH_INDEX = 5;
  private static final Set<String> DEFAULT_TYPES = Set.of("INTEGER", "NUMBER", "CHOICE");

  private static final byte[] MAGIC = "AEJOBDAT".getBytes(StandardCharsets.US_ASCII);

  private static final ScopedValue<Review> REVIEW = ScopedValue.newInstance();

  /// A review sees the same saved file in many staged compiles. Retain only checked contexts, with
  /// exact bytes as keys, and bound the amount of input kept by a large review.
  public static <T, X extends Throwable> T sharingReplay(ScopedValue.CallableOp<T, X> operation)
      throws X {
    return new Review()
        .during(() -> PeerSelections.sharingReplay(() -> ValueQueries.sharingReplay(operation)));
  }

  /// The review owns the byte keys, so a later read cannot change what a key means.
  public static final class Review {
    private static final int BYTE_LIMIT = 64 * 1024 * 1024;
    private final Map<byte[], Checked> files = new TreeMap<>(Arrays::compareUnsigned);
    private int remaining = BYTE_LIMIT;

    /// A proposal compile runs on its own thread. Bind the same review for each call and serialize
    /// access to the retained snapshot comparisons.
    public synchronized <T, X extends Throwable> T during(ScopedValue.CallableOp<T, X> operation)
        throws X {
      return ScopedValue.where(REVIEW, this).call(operation);
    }

    /// A file outside the remaining budget follows the ordinary uncached path.
    private void retain(byte[] bytes, Checked checked) {
      if (bytes.length > remaining) return;
      var copy = bytes.clone();
      files.put(copy, checked.onCopy(copy));
      remaining -= bytes.length;
    }
  }

  /// Only cell and biome answers depend solely on a snapshot. Recheck registry and physical
  /// observations and the member's binding in each compile.
  private static final class Checked {
    private final Header header;
    private final int end;
    private final @Nullable WorldRuns runs;
    private final @Nullable ValueEvidence values;
    private @Nullable SnapshotTiles snapshot;
    private WorldObservations.Comparison cells;

    /// Retain only the cell verdict from the first read, before checking the other inputs.
    private Checked(
        Header header,
        int end,
        @Nullable WorldRuns runs,
        @Nullable ValueEvidence values,
        @Nullable SnapshotTiles snapshot,
        WorldObservations.Comparison cells) {
      this.header = header;
      this.end = end;
      this.runs = runs;
      this.values = values;
      this.snapshot = snapshot;
      this.cells = cells;
    }

    /// Version 2 runs already refer to a private copy of the nested context.
    private Checked onCopy(byte[] copy) {
      var retained = runs;
      if (retained == null || values != null) return this;
      return new Checked(header, end, retained.onCopy(copy), null, snapshot, cells);
    }

    /// Each envelope still exposes the current bytes, even when an earlier read checked the header.
    private Envelope replay(
        byte[] bytes, @Nullable CapturedWorld world, @Nullable SnapshotTiles next)
        throws NotCanonical {
      var retained = runs;
      if (world != null && retained != null && (next == null || !next.equals(snapshot))) {
        cells = retained.compare(world);
        snapshot = next;
      }
      return envelope(bytes, world);
    }

    /// Even when the cells agree, the registry or physical rules can still have changed.
    private Envelope envelope(byte[] bytes, @Nullable CapturedWorld world) {
      var comparison = world == null ? WorldObservations.Comparison.MATCH : cells;
      if (world != null
          && comparison == WorldObservations.Comparison.MATCH
          && !matchesCapturedInputs(header, world)) {
        comparison = WorldObservations.Comparison.STALE;
      }
      return new Envelope(header.context(), comparison, bytes, end, values);
    }
  }

  private SolvedData() {}

  /// A view over captured file bytes: validation reads only the context, never copies the payload.
  public static final class Envelope {
    private final Context context;
    private final WorldObservations.Comparison comparison;
    private final byte[] file;
    private final int payloadStart;
    private final @Nullable ValueEvidence values;

    /// Holds the checked header and a slice of the compile-owned file until a lowerer needs its
    /// payload.
    private Envelope(
        Context context,
        WorldObservations.Comparison comparison,
        byte[] file,
        int payloadStart,
        @Nullable ValueEvidence values) {
      this.context = context;
      this.comparison = comparison;
      this.file = file;
      this.payloadStart = payloadStart;
      this.values = values;
    }

    /// The feature record is mandatory in version 2.
    public Optional<ValueEvidence> values() {
      return Optional.ofNullable(values);
    }

    /// Returns the validated base context fields.
    public JsonObject constraints() {
      return context.bound().constraints();
    }

    /// The marked reads saved together with this member, including an absent optional reference.
    public Optional<JsonArray> currentInputs() {
      return context.bound().currentInputs();
    }

    /// Checks only the kit references this solver requested.
    public boolean kitReferencesMatch(EditorResult.Kind kind, EditorResult.Element target) {
      return context.bound().kitReferences().map(saved -> saved.matches(kind, target)).orElse(true);
    }

    /// The kit members whose surfaces were read, empty for a solve that made no such request.
    public List<SurfaceReads.Read> surfaceReads() {
      return context.surfaceReads();
    }

    /// Returns the observed area scope and projection, including an observed empty projection.
    public Optional<AreaObservation> areas() {
      return context.areas();
    }

    /// Replays each captured intersection query against the current peer declarations and boxes.
    public boolean areaIntersectionsMatch(EditorResult.SolvedBinding binding, String target) {
      return context.intersections().map(queries -> queries.matches(binding, target)).orElse(true);
    }

    /// Compares each element the solve was told built a cell with the current design.
    public boolean buildersMatch(EditorResult.SolvedBinding binding, String target) {
      return builders().map(saved -> saved.designMatches(binding, target)).orElse(true);
    }

    /// What the solve was told of who wrote the cells it asked about, if it asked.
    public Optional<BuilderQueries.Saved> builders() {
      return context.bound().builders();
    }

    /// What the solve was told the cells it asked about held before the design built there, if it
    /// asked.
    public Optional<FirstBlockQueries.Saved> firstBlocks() {
      return context.bound().firstBlocks();
    }

    /// The original states, including unknown cells, to replay against the site's history.
    public Optional<OriginalBlocks.Saved> originalBlocks() {
      return context.bound().originalBlocks();
    }

    /// Empty only for a solve that never asked the whole-element question.
    public Optional<WholeOwnership.Saved> wholeOwnership() {
      return context.wholeOwnership();
    }

    /// Compares who names the target in each member the solve asked about with the current design.
    public boolean namedByMatches(EditorResult.SolvedBinding binding, String target) {
      return context.bound().namedBy().map(saved -> saved.matches(binding, target)).orElse(true);
    }

    /// Guarded acceptance checks original reads on the staged input before the job's own edits.
    public PeerSelections.Replay originalPeers(EditorResult.SolvedBinding binding, String target) {
      var replay =
          selections()
              .map(saved -> saved.replay(binding, target))
              .orElseGet(() -> new PeerSelections.Replay(true, 0));
      boolean matches =
          replay.matches() && peers().map(saved -> saved.matches(binding, target)).orElse(true);
      return new PeerSelections.Replay(matches, replay.comparisons());
    }

    /// Replay each selection once even if an ordinary peer answer has already changed.
    public PeerSelections.Replay replayPeers(EditorResult.SolvedBinding binding, String target) {
      var replay = originalPeers(binding, target);
      var edited =
          proposed()
              .map(saved -> saved.replay(binding, target))
              .orElseGet(() -> new PeerSelections.Replay(true, 0));
      boolean matches = replay.matches() && edited.matches();
      return new PeerSelections.Replay(matches, replay.comparisons() + edited.comparisons());
    }

    /// Compares the peers of each kind the solve asked about with the current design.
    public boolean peersMatch(EditorResult.SolvedBinding binding, String target) {
      return replayPeers(binding, target).matches();
    }

    /// The recorded nearby, membership and lookup questions, if any.
    public Optional<PeerSelections.Saved> selections() {
      return context.bound().selections();
    }

    /// Questions on the edited design have their own roots and answers.
    public Optional<ProposedAnswers> proposed() {
      return context.bound().proposed();
    }

    /// Names of actual returned views. Membership and a failed lookup grant no view.
    public Set<String> peerViewNames() {
      var names = new LinkedHashSet<String>();
      selections().ifPresent(saved -> names.addAll(saved.viewNames()));
      proposed().ifPresent(saved -> names.addAll(saved.viewNames()));
      peers().ifPresent(saved -> names.addAll(saved.names()));
      return java.util.Collections.unmodifiableSet(names);
    }

    /// What the solve was told of the peers it asked about, if it asked.
    public Optional<PeerQueries.Saved> peers() {
      return context.bound().peers();
    }

    /// The subject of each peer question has already been checked through its parent.
    public boolean linksMatch(EditorResult.SolvedBinding binding, String target) {
      return context.bound().links().map(saved -> saved.matches(binding, target)).orElse(true);
    }

    /// Compares fallback evidence after the base context has matched.
    public boolean settingDefaultsMatch(EditorResult.Metadata metadata, Set<String> ownComponents) {
      return context.settingDefaults().matches(metadata, ownComponents);
    }

    /// Replays scalar fallback reads against the current declarations in the solve's scope.
    public boolean memberDefaultsMatch(
        EditorResult.Metadata metadata, List<EditorResult.Element> scope) {
      return context
          .bound()
          .memberDefaults()
          .map(replay -> replay.matches(metadata, scope))
          .orElse(true);
    }

    /// A legacy file lacks even evidence of an empty set of lookups. Require a fresh answer once
    /// where the scope exposes an omission that can inherit a setting.
    public boolean inheritanceMatches(
        EditorResult.SolvedBinding binding, List<EditorResult.Element> scope) {
      return context
          .bound()
          .inheritance()
          .map(replay -> replay.matches(binding, scope))
          .orElseGet(() -> !InheritanceObservations.eligible(binding.metadata(), scope));
    }

    /// Whether the replayed snapshot and registry values match the planning selection.
    public boolean worldMatches() {
      return comparison == WorldObservations.Comparison.MATCH;
    }

    /// Returns an independent copy of the payload.
    public byte[] payload() {
      return Arrays.copyOfRange(file, payloadStart, file.length);
    }
  }

  /// Binding observations remain available after the snapshot observations have been compared.
  private record Context(
      BoundConstraints bound,
      List<SurfaceReads.Read> surfaceReads,
      Optional<AreaObservation> areas,
      Optional<PeerAreaIntersections> intersections,
      Optional<WholeOwnership.Saved> wholeOwnership,
      SettingDefaults settingDefaults) {}

  /// The binding constraints share wire order with the optional builder, first block, inheritance,
  /// lowering, member lookup, namer and peer evidence.
  ///
  /// @param tail the token after the last of them, since the last can be left out
  private record BoundConstraints(
      JsonObject constraints,
      Optional<BuilderQueries.Saved> builders,
      Optional<JsonArray> currentInputs,
      Optional<FirstBlockQueries.Saved> firstBlocks,
      Optional<InheritanceObservations.Replay> inheritance,
      Optional<KitReferences> kitReferences,
      Optional<DesignLinks.Saved> links,
      Optional<Predicate<CapturedWorld>> loweredBlocks,
      Optional<MemberDefaultObservations.Replay> memberDefaults,
      Optional<NamedByQueries.Saved> namedBy,
      Optional<OriginalBlocks.Saved> originalBlocks,
      Optional<PeerQueries.Saved> peers,
      Optional<PeerSelections.Saved> selections,
      Optional<ProposedAnswers> proposed,
      Token tail) {}

  /// Releases decoded registry and physical observations after replay, keeping only their verdict.
  private record Header(
      Context context,
      Optional<Predicate<CapturedWorld>> blockDefaults,
      Optional<Predicate<CapturedWorld>> loweredBlocks,
      Optional<Predicate<PhysicalCheck>> strandedQueries,
      boolean hasWorld,
      Token tail) {}

  /// Writes the framing around a kernel-produced context and the solver's payload.
  public static byte[] write(byte[] context, byte[] payload) {
    return write(FORMAT_VERSION, context, payload);
  }

  /// Version 2 keeps the old context intact inside its authenticated record.
  public static byte[] write(byte[] context, byte[] payload, ValueEvidence evidence) {
    var parsed = CanonicalJson.read(context);
    if (!(parsed instanceof ReadResult.Accepted accepted)) {
      throw invalid();
    }
    var combined = new JsonObject(Map.of("context", accepted.value(), "values", evidence.encode()));
    return write(VALUES_VERSION, CanonicalJson.write(combined), payload);
  }

  /// The context length bounds both formats and leaves the payload opaque.
  private static byte[] write(int version, byte[] context, byte[] payload) {
    return ByteBuffer.allocate(
            Math.addExact(HEADER_SIZE, Math.addExact(context.length, payload.length)))
        .put(MAGIC)
        .put((byte) version)
        .putInt(context.length)
        .put(context)
        .put(payload)
        .array();
  }

  /// Reads a structurally valid envelope, without comparing it to a current binding.
  public static Optional<Envelope> read(byte[] bytes) {
    return readOriginal(bytes);
  }

  /// Validates and compares the observed world reads against one captured planning snapshot.
  public static Optional<Envelope> read(byte[] bytes, CapturedWorld world) {
    return checked(bytes, world, null, null);
  }

  /// The original peer check precedes staging and has no world to compare.
  public static Optional<Envelope> readOriginal(byte[] bytes) {
    return checked(bytes, null, null, REVIEW.isBound() ? REVIEW.get() : null);
  }

  /// A planning world supplies its immutable snapshot only when built from one.
  public static Optional<Envelope> readPlanning(
      byte[] bytes, CapturedWorld world, @Nullable SnapshotTiles snapshot) {
    return checked(bytes, world, snapshot, REVIEW.isBound() ? REVIEW.get() : null);
  }

  /// Confines the canonical reader to the declared context, leaving the payload uninterpreted.
  private static Optional<Envelope> checked(
      byte[] bytes,
      @Nullable CapturedWorld world,
      @Nullable SnapshotTiles snapshot,
      @Nullable Review review) {
    if (bytes.length < HEADER_SIZE
        || !Arrays.equals(MAGIC, 0, MAGIC_SIZE, bytes, 0, MAGIC_SIZE)
        || (bytes[VERSION_OFFSET] != FORMAT_VERSION && bytes[VERSION_OFFSET] != VALUES_VERSION)) {
      return Optional.empty();
    }
    long length =
        Integer.toUnsignedLong(
            ByteBuffer.wrap(bytes, CONTEXT_LENGTH_OFFSET, CONTEXT_LENGTH_SIZE).getInt());
    if (length > Integer.MAX_VALUE || length > bytes.length - (long) HEADER_SIZE)
      return Optional.empty();
    int end = HEADER_SIZE + (int) length;
    try {
      if (review != null) {
        var saved = review.files.get(bytes);
        if (saved != null) return Optional.of(saved.replay(bytes, world, snapshot));
      }
      var input = CanonicalJson.stream(bytes, HEADER_SIZE, (int) length);
      var saved =
          bytes[VERSION_OFFSET] == VALUES_VERSION
              ? checkedValues(world, snapshot, end, input)
              : decode(bytes, input, end, world, snapshot, null);
      if (review != null && (saved.runs != null || !saved.header.hasWorld())) {
        review.retain(bytes, saved);
      }
      return Optional.of(saved.envelope(bytes, world));
    } catch (NotCanonical | InvalidContext invalid) {
      return Optional.empty();
    }
  }

  /// Require both fields, in canonical order, before exposing the opaque payload.
  private static Checked checkedValues(
      @Nullable CapturedWorld world,
      @Nullable SnapshotTiles snapshot,
      int end,
      CanonicalStream input)
      throws NotCanonical {
    require(input, Token.START_OBJECT);
    require(input, Token.KEY);
    field(input, "context", Token.START_OBJECT);
    var context = CanonicalJson.write(input.value());
    require(input, Token.KEY);
    field(input, "values", Token.START_OBJECT);
    ValueEvidence evidence;
    try {
      evidence = ValueEvidence.read(input);
    } catch (IllegalArgumentException | ArithmeticException | ClassCastException malformed) {
      throw new InvalidContext(malformed);
    }
    require(input, Token.END_OBJECT);
    require(input, Token.END);
    return decode(context, CanonicalJson.stream(context), end, world, snapshot, evidence);
  }

  /// Only a fully validated record can serve the next staged compile. The original row format
  /// streams every question, including those after a mismatch, and retains no record.
  private static Checked decode(
      byte[] bytes,
      CanonicalStream input,
      int end,
      @Nullable CapturedWorld world,
      @Nullable SnapshotTiles snapshot,
      @Nullable ValueEvidence values)
      throws NotCanonical {
    Header header = header(input);
    var comparison = WorldObservations.Comparison.MATCH;
    WorldRuns runs = null;
    Token tail = header.tail();
    if (header.hasWorld()) {
      if (tail != Token.KEY || !input.string().equals("world")) throw invalid();
      Token form = input.next();
      if (form == Token.START_OBJECT) {
        runs = WorldRuns.read(bytes, input);
        if (header.context().areas().isEmpty() && runs.isEmpty()) throw invalid();
        comparison = runs.compare(world);
      } else {
        comparison = compareWorld(input, header.context(), world, form);
      }
      tail = input.next();
    }
    if (tail != Token.END_OBJECT) throw invalid();
    require(input, Token.END);
    return new Checked(header, end, runs, values, snapshot, comparison);
  }

  /// The original row format streams each question, including the rows after a mismatch.
  private static WorldObservations.Comparison compareWorld(
      CanonicalStream input, Context context, @Nullable CapturedWorld world, Token form)
      throws NotCanonical {
    if (form != Token.START_ARRAY) throw invalid();
    Token first = input.next();
    if (context.areas().isEmpty() && first == Token.END_ARRAY) throw invalid();
    return new WorldObservations(input, world).read(first);
  }

  /// Contexts can use either input independently, including explicit unavailability.
  private static boolean matchesCapturedInputs(Header header, CapturedWorld world) {
    return header.blockDefaults().map(replay -> replay.test(world)).orElse(true)
        && header.loweredBlocks().map(replay -> replay.test(world)).orElse(true)
        && header
            .strandedQueries()
            .map(replay -> world.physicalCheck().filter(replay).isPresent())
            .orElse(true);
  }

  /// Checks the header before snapshot access so a snapshot fault is never classified as bad data.
  private static Header header(CanonicalStream input) throws NotCanonical {
    try {
      require(input, Token.START_OBJECT);
      require(input, Token.KEY);
      Optional<PeerAreaIntersections> intersections = Optional.empty();
      if (input.string().equals("areaIntersections")) {
        require(input, Token.START_ARRAY);
        intersections = Optional.of(PeerAreaIntersections.read(input));
        require(input, Token.KEY);
      }
      boolean hasWorld = input.string().equals("areas");
      Optional<AreaObservation> areas = Optional.empty();
      if (hasWorld) {
        Token type = input.next();
        if (type == Token.START_ARRAY) areas = Optional.of(SolveInputs.readAreas(input));
        else if (type != Token.NULL) throw invalid();
        require(input, Token.KEY);
      }
      Optional<Predicate<CapturedWorld>> blockDefaults = Optional.empty();
      if (input.string().equals("blockDefaults")) {
        blockDefaults = Optional.of(BlockDefaultObservations.read(input));
        require(input, Token.KEY);
      }

      var candidates = new LinkedHashMap<SettingDefaults.Key, SettingDefaults.Candidate>();
      var bound = boundConstraints(input, candidates);
      Token tail = bound.tail();
      Optional<Map<SettingDefaults.Key, JsonValue>> defaults = Optional.empty();
      if (tail == Token.KEY && input.string().equals("settingDefaults")) {
        defaults = Optional.of(SettingDefaults.read(input, candidates));
        tail = input.next();
      }
      Optional<Predicate<PhysicalCheck>> strandedQueries = Optional.empty();
      if (tail == Token.KEY && input.string().equals("strandedQueries")) {
        require(input, Token.START_ARRAY);
        strandedQueries = Optional.of(StrandedQueries.read(input));
        tail = input.next();
      }
      List<SurfaceReads.Read> surfaceReads = List.of();
      if (tail == Token.KEY && input.string().equals("surfaceReads")) {
        surfaceReads = SurfaceReads.read(input, SolvedData::validKitReference);
        tail = input.next();
      }
      Optional<WholeOwnership.Saved> whole = Optional.empty();
      if (tail == Token.KEY && input.string().equals(WholeOwnership.KEY)) {
        require(input, Token.START_OBJECT);
        whole = Optional.of(WholeOwnership.read(input.value()));
        tail = input.next();
      }
      return new Header(
          new Context(
              bound,
              surfaceReads,
              areas,
              intersections,
              whole,
              new SettingDefaults(Map.copyOf(candidates), defaults)),
          blockDefaults,
          bound.loweredBlocks(),
          strandedQueries,
          hasWorld,
          tail);
    } catch (IllegalArgumentException
        | ArithmeticException
        | ClassCastException
        | IndexOutOfBoundsException
        | NullPointerException invalid) {
      throw new InvalidContext(invalid);
    }
  }

  /// Reads the binding fields in canonical key order and checks their typed values.
  private static BoundConstraints boundConstraints(
      CanonicalStream input, Map<SettingDefaults.Key, SettingDefaults.Candidate> candidates)
      throws NotCanonical {
    field(input, "bounds", Token.START_ARRAY);
    JsonValue bounds = input.value();
    box(bounds);
    require(input, Token.KEY);
    var builders = builders(input);
    var currentInputs = currentInputs(input);
    var firstBlocks = firstBlocks(input);
    field(input, "groups", Token.START_ARRAY);
    JsonValue declarations = input.value();
    groups(declarations, candidates);

    require(input, Token.KEY);
    Optional<InheritanceObservations.Replay> inheritance = Optional.empty();
    if (input.string().equals("inheritance")) {
      inheritance = Optional.of(InheritanceObservations.read(input));
      require(input, Token.KEY);
    }
    Optional<KitReferences> kitReferences = Optional.empty();
    if (input.string().equals("kitReferences")) {
      kitReferences = Optional.of(KitReferences.read(input, SolvedData::validKitReference));
      require(input, Token.KEY);
    }
    var links = links(input);
    Optional<Predicate<CapturedWorld>> loweredBlocks = Optional.empty();
    if (input.string().equals("loweredBlocks")) {
      loweredBlocks = Optional.of(LoweredBlockObservations.read(input));
      require(input, Token.KEY);
    }
    field(input, "member", Token.STRING);
    JsonValue member = input.value();
    name(member);
    Token tail = input.next();
    Optional<MemberDefaultObservations.Replay> memberDefaults = Optional.empty();
    if (tail == Token.KEY && input.string().equals("memberDefaults")) {
      memberDefaults = Optional.of(MemberDefaultObservations.read(input));
      tail = input.next();
    }
    Optional<NamedByQueries.Saved> namedBy = Optional.empty();
    if (tail == Token.KEY && input.string().equals("namedBy")) {
      require(input, Token.START_ARRAY);
      namedBy = Optional.of(NamedByQueries.read(input));
      tail = input.next();
    }
    var originals = originalBlocks(input, tail);
    if (originals.isPresent()) tail = input.next();
    if (tail == Token.KEY && input.string().equals("ownBlocks")) {
      require(input, Token.START_ARRAY);
      var own = BuilderQueries.readOwn(input);
      builders = Optional.of(builders.map(own::and).orElse(own));
      tail = input.next();
    }
    var queries = peerFields(input, tail);
    tail = queries.tail();
    links.ifPresent(saved -> saved.validateOrigins(queries));
    var proposed = proposed(input, queries, links.orElse(null));
    if (proposed.isPresent()) tail = input.next();
    var constraints = constraints(bounds, declarations, member);
    tail = protections(input, tail, constraints);
    var spatial = referencePlaces(input, queries, tail);

    return new BoundConstraints(
        new JsonObject(constraints),
        builders,
        currentInputs,
        firstBlocks,
        inheritance,
        kitReferences,
        links,
        loweredBlocks,
        memberDefaults,
        namedBy,
        originals,
        queries.peers(),
        spatial.selections(),
        proposed,
        spatial.tail());
  }

  /// Both namespaces take the same kit suffix. Component stores are private to solvers.
  private static boolean validKitReference(String reference) {
    if (!Formatter.isKit(reference)) return false;
    if (LibraryPath.meant(reference)) {
      return LibraryPath.read(reference).filter(path -> !path.reserved()).isPresent();
    }
    return Forms.DATA_PATH.matcher(reference).matches() && !reference.startsWith("stores/");
  }

  /// Read an optional builders array and leave the next key ready for the current inputs.
  private static Optional<BuilderQueries.Saved> builders(CanonicalStream input)
      throws NotCanonical {
    if (!input.string().equals("builders")) return Optional.empty();
    require(input, Token.START_ARRAY);
    var result = BuilderQueries.read(input);
    require(input, Token.KEY);
    return Optional.of(result);
  }

  /// The optional marker follows both protection answers and belongs to the original graph alone.
  private record Spatial(Optional<PeerSelections.Saved> selections, Token tail) {}

  /// A marker without a matching parent is invalid before the payload becomes available.
  private static Spatial referencePlaces(CanonicalStream input, PeerFields queries, Token tail)
      throws NotCanonical {
    if (tail != Token.KEY || !input.string().equals("referencePlaces")) {
      return new Spatial(queries.selections(), tail);
    }
    require(input, Token.START_ARRAY);
    var saved = queries.selections().orElseThrow(SolvedData::invalid);
    return new Spatial(Optional.of(saved.withReferencePlaces(input.value())), input.next());
  }

  private static Map<String, JsonValue> constraints(
      JsonValue bounds, JsonValue declarations, JsonValue member) {
    return new LinkedHashMap<>(Map.of("bounds", bounds, "groups", declarations, "member", member));
  }

  /// A solve that did not ask for original blocks has no history member.
  private static Optional<OriginalBlocks.Saved> originalBlocks(CanonicalStream input, Token tail)
      throws NotCanonical {
    if (tail != Token.KEY || !input.string().equals("originalBlocks")) return Optional.empty();
    require(input, Token.START_OBJECT);
    return Optional.of(OriginalBlocks.read((JsonObject) input.value()));
  }

  /// A proposed view supplies its own roots and does not inherit the original peer graph.
  private static Optional<ProposedAnswers> proposed(
      CanonicalStream input, PeerFields queries, DesignLinks.@Nullable Saved links)
      throws NotCanonical {
    if (queries.tail() != Token.KEY || !input.string().equals("proposed")) return Optional.empty();
    require(input, Token.START_OBJECT);
    var edited = new ProposedAnswers((JsonObject) input.value());
    queries.requireSolver(edited);
    if (links != null) edited.requireSolver(links.solver());
    return Optional.of(edited);
  }

  /// The ordinary list and direct questions have independent optional fields.
  private record PeerFields(
      Optional<PeerQueries.Saved> peers, Optional<PeerSelections.Saved> selections, Token tail)
      implements PeerOrigin.Parents {
    /// An empty membership, nearby or design answer still binds the solver identity.
    void requireSolver(ProposedAnswers proposed) {
      peers.ifPresent(saved -> proposed.requireSolver(saved.component()));
      selections.ifPresent(saved -> proposed.requireSolver(saved.component()));
    }

    @Override
    public boolean supplied(String solver, PeerOrigin origin, String name) {
      return peers.filter(saved -> saved.supplied(solver, origin, name)).isPresent()
          || selections.filter(saved -> saved.supplied(solver, origin, name)).isPresent();
    }
  }

  /// Keeps the ordinary list in its original position between the new fields.
  private static PeerFields peerFields(CanonicalStream input, Token tail) throws NotCanonical {
    var direct = new LinkedHashMap<String, JsonValue>();
    for (String field : List.of("peerByName", "peerEnds", "peerNames", "peerNeighborhoods")) {
      if (tail == Token.KEY && input.string().equals(field)) {
        require(input, Token.START_ARRAY);
        direct.put(field, input.value());
        tail = input.next();
      }
    }
    Optional<PeerQueries.Saved> peers = Optional.empty();
    if (tail == Token.KEY && input.string().equals("peers")) {
      require(input, Token.START_ARRAY);
      peers = Optional.of(PeerQueries.read(input));
      tail = input.next();
    }
    if (tail == Token.KEY && input.string().equals("peersNear")) {
      require(input, Token.START_ARRAY);
      direct.put("peersNear", input.value());
      tail = input.next();
    }
    var selections =
        direct.isEmpty()
            ? Optional.<PeerSelections.Saved>empty()
            : Optional.of(
                peers.isPresent()
                    ? PeerSelections.read(direct, peers.orElseThrow())
                    : PeerSelections.read(direct, "", Set.of()));
    return new PeerFields(peers, selections, tail);
  }

  /// Leaves the next key ready for the remaining optional fields.
  private static Optional<JsonArray> currentInputs(CanonicalStream input) throws NotCanonical {
    if (!input.string().equals("currentInputs")) return Optional.empty();
    require(input, Token.START_ARRAY);
    var rows = CurrentInputs.read((JsonArray) input.value());
    require(input, Token.KEY);
    return Optional.of(rows);
  }

  /// Leave the next key in place when the solve asked about no first blocks.
  private static Optional<FirstBlockQueries.Saved> firstBlocks(CanonicalStream input)
      throws NotCanonical {
    if (!input.string().equals("firstBlocks")) return Optional.empty();
    require(input, Token.START_ARRAY);
    var saved = FirstBlockQueries.read(input);
    require(input, Token.KEY);
    return Optional.of(saved);
  }

  /// Consume the following key only when a design question was present.
  private static Optional<DesignLinks.Saved> links(CanonicalStream input) throws NotCanonical {
    if (!input.string().equals("links")) return Optional.empty();
    require(input, Token.START_ARRAY);
    var saved = DesignLinks.read(input);
    require(input, Token.KEY);
    return Optional.of(saved);
  }

  private static void field(CanonicalStream input, String key, Token type) throws NotCanonical {
    if (!input.string().equals(key)) throw invalid();
    require(input, type);
  }

  private static void require(CanonicalStream input, Token expected) throws NotCanonical {
    if (input.next() != expected) throw invalid();
  }

  /// Each question can be absent or have an empty answer. Both use the same row validation.
  private static Token protections(
      CanonicalStream input, Token tail, Map<String, JsonValue> constraints) throws NotCanonical {
    for (String key : List.of("protections", "protectionsForNewElement")) {
      if (tail == Token.KEY && input.string().equals(key)) {
        require(input, Token.START_ARRAY);
        JsonValue rows = input.value();
        protections(rows);
        constraints.put(key, rows);
        tail = input.next();
      }
    }
    return tail;
  }

  /// Checks boxes and the order and uniqueness of their protection names.
  private static void protections(JsonValue value) {
    String previous = "";
    for (JsonValue entry : array(value)) {
      List<JsonValue> pair = exact(entry, PAIR_SIZE);
      String current = name(pair.get(FIRST_INDEX));
      if (CodePointOrder.INSTANCE.compare(previous, current) >= 0) throw invalid();
      previous = current;
      box(pair.get(SECOND_INDEX));
    }
  }

  /// An empty lookup list is redundant when the generated base context already accounts for every
  /// setting that could take a default. Keep those contexts byte-identical to legacy ones.
  public static boolean hasSettingDefaultCandidates(JsonObject constraints) {
    for (JsonValue group : array(Objects.requireNonNull(constraints.members().get("groups")))) {
      for (JsonValue item : array(array(group).get(FOURTH_INDEX))) {
        var declaration = array(item);
        var state = array(declaration.get(SIXTH_INDEX)).getFirst();
        if (!text(state).equals("present")
            && canDefault(
                text(declaration.get(SECOND_INDEX)), text(declaration.get(THIRD_INDEX)))) {
          return true;
        }
      }
    }
    return false;
  }

  /// Checks group order and all declarations against their own typed values.
  private static void groups(
      JsonValue value, Map<SettingDefaults.Key, SettingDefaults.Candidate> candidates) {
    List<JsonValue> groups = array(value);
    var components = new LinkedHashSet<String>();
    var names = new LinkedHashSet<String>();
    String previousComponent = "";
    String previousGroup = "";
    for (JsonValue item : groups) {
      List<JsonValue> group = exact(item, GROUP_SIZE);
      String component = text(group.get(FIRST_INDEX));
      if (!Forms.COMPONENT_ID.matcher(component).matches()) throw invalid();

      String groupName = name(group.get(SECOND_INDEX));
      boolean firstGroupOfName = names.add(groupName);
      int order = CodePointOrder.INSTANCE.compare(previousComponent, component);
      if (!(order < 0
          || (order == 0 && CodePointOrder.INSTANCE.compare(previousGroup, groupName) < 0)))
        throw invalid();
      if (!components.add(component)) throw invalid();
      previousComponent = component;
      previousGroup = groupName;

      boolean used = bool(group.get(THIRD_INDEX));
      long usedOfName =
          groups.stream()
              .map(g -> exact(g, GROUP_SIZE))
              .filter(g -> text(g.get(SECOND_INDEX)).equals(groupName) && bool(g.get(THIRD_INDEX)))
              .count();
      State state = !used ? State.ABSENT : usedOfName > 1 ? State.AMBIGUOUS : State.ACCESSIBLE;
      // An ambiguous group or an unused non-representative is only readable through an element.
      var access =
          state == State.AMBIGUOUS || (!used && (usedOfName > 0 || !firstGroupOfName))
              ? SettingDefaults.Access.ELEMENT_ONLY
              : SettingDefaults.Access.SOLVER;
      members(group.get(FOURTH_INDEX), component, state, access, candidates);
    }
  }

  /// How the values of a selected group can be read.
  private enum State {
    ABSENT,
    AMBIGUOUS,
    ACCESSIBLE
  }

  /// Checks member declarations and the states of their values.
  private static void members(
      JsonValue value,
      String component,
      State groupState,
      SettingDefaults.Access access,
      Map<SettingDefaults.Key, SettingDefaults.Candidate> candidates) {
    String previous = "";
    for (JsonValue item : array(value)) {
      List<JsonValue> declaration = exact(item, DECLARATION_SIZE);
      String current = name(declaration.get(FIRST_INDEX));
      if (CodePointOrder.INSTANCE.compare(previous, current) >= 0) throw invalid();
      previous = current;

      String type = text(declaration.get(SECOND_INDEX));
      if (!Set.of(
              "INTEGER",
              "RESOURCE_ID",
              "CHOICE",
              "BOX",
              "POSITIONS",
              "NUMBER",
              "RECORDS",
              "INTEGERS")
          .contains(type)) throw invalid();
      String presence = text(declaration.get(THIRD_INDEX));
      if (!presence.equals("REQUIRED") && !presence.equals("OPTIONAL")) throw invalid();

      JsonValue choices = choices(type, declaration.get(FOURTH_INDEX));
      List<JsonValue> fields = fields(type, declaration.get(FIFTH_INDEX));
      List<JsonValue> held = array(declaration.get(SIXTH_INDEX));
      if (unwritten(type, choices, fields, held, groupState) && canDefault(type, presence)) {
        candidates.put(
            new SettingDefaults.Key(component, current),
            new SettingDefaults.Candidate(type, choices, access));
      }
    }
  }

  private static boolean canDefault(String type, String presence) {
    return presence.equals("OPTIONAL") && DEFAULT_TYPES.contains(type);
  }

  /// An unwritten value can have a fallback only if its declaration allows one.
  private static boolean unwritten(
      String type,
      JsonValue choices,
      List<JsonValue> fields,
      List<JsonValue> held,
      State groupState) {
    if (held.isEmpty()) throw invalid();
    String state = text(held.getFirst());
    if (groupState == State.ABSENT && !state.equals("absent")) throw invalid();
    if (groupState == State.AMBIGUOUS && !state.equals("ambiguous")) throw invalid();
    if (groupState == State.ACCESSIBLE && state.equals("ambiguous")) throw invalid();

    return switch (state) {
      case "absent", "ambiguous" -> {
        if (held.size() != 1) throw invalid();
        yield true;
      }
      case "present" -> {
        if (held.size() != PAIR_SIZE) throw invalid();
        typed(type, choices, fields, held.get(SECOND_INDEX));
        yield false;
      }
      default -> throw invalid();
    };
  }

  /// Checks the choices of a declaration.
  private static JsonValue choices(String type, JsonValue value) {
    if (SavedChoice.source(type, value).isPresent()) return value;
    List<JsonValue> choices = array(value);
    if (type.equals("CHOICE") == choices.isEmpty()) throw invalid();
    var seen = new LinkedHashSet<String>();
    for (JsonValue choice : choices) if (!seen.add(name(choice))) throw invalid();
    return value;
  }

  /// Checks record fields, whose order is declaration order rather than name order.
  private static List<JsonValue> fields(String type, JsonValue value) {
    List<JsonValue> fields = array(value);
    if (type.equals("RECORDS") == fields.isEmpty()) throw invalid();
    var seen = new LinkedHashSet<String>();
    for (JsonValue item : fields) {
      List<JsonValue> field = exact(item, FIELD_SIZE);
      if (!seen.add(name(field.get(FIRST_INDEX)))) throw invalid();
      String fieldType = text(field.get(SECOND_INDEX));
      if (!Set.of("BOX", "INTEGER", "RESOURCE_ID", "CHOICE").contains(fieldType)) throw invalid();
      if (!text(field.get(THIRD_INDEX)).equals("REQUIRED")) throw invalid();
      choices(fieldType, field.get(FOURTH_INDEX));
      if (!array(field.get(FIFTH_INDEX)).isEmpty()) throw invalid();
    }
    return fields;
  }

  /// Checks a typed setting or record field without coercing it.
  private static void typed(
      String type, JsonValue choices, List<JsonValue> fields, JsonValue value) {
    switch (type) {
      case "INTEGER" -> integer(value);
      case "RESOURCE_ID" -> {
        if (!text(value).matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) throw invalid();
      }
      case "CHOICE" -> {
        if (choices instanceof JsonObject) {
          name(value);
        } else if (integer(value) < 0 || integer(value) >= array(choices).size()) throw invalid();
      }
      case "BOX" -> box(value);
      case "POSITIONS" -> array(value).forEach(SolvedData::position);
      case "INTEGERS" -> array(value).forEach(SolvedData::integer);
      case "NUMBER" -> {
        List<JsonValue> terms = exact(value, PAIR_SIZE);
        new Rational(integer(terms.get(FIRST_INDEX)), integer(terms.get(SECOND_INDEX)));
      }
      case "RECORDS" -> {
        for (JsonValue item : array(value)) {
          List<JsonValue> record = exact(item, fields.size());
          for (int i = 0; i < fields.size(); i++) {
            List<JsonValue> field = exact(fields.get(i), FIELD_SIZE);
            typed(
                text(field.get(SECOND_INDEX)),
                field.get(FOURTH_INDEX),
                List.of(),
                record.get(i));
          }
        }
      }
      default -> throw new IllegalArgumentException("invalid setting type");
    }
  }

  /// Checks the two ordered corners of a box.
  private static void box(JsonValue value) {
    List<JsonValue> corners = exact(value, PAIR_SIZE);
    List<JsonValue> min = position(corners.get(FIRST_INDEX));
    List<JsonValue> max = position(corners.get(SECOND_INDEX));
    for (int i = 0; i < POSITION_SIZE; i++)
      if (integer(min.get(i)) > integer(max.get(i))) throw invalid();
  }

  private static List<JsonValue> position(JsonValue value) {
    List<JsonValue> position = exact(value, POSITION_SIZE);
    position.forEach(SolvedData::integer);
    return position;
  }

  private static List<JsonValue> exact(JsonValue value, int size) {
    List<JsonValue> result = array(value);
    if (result.size() != size) throw invalid();
    return result;
  }

  private static List<JsonValue> array(JsonValue value) {
    return ((JsonArray) value).elements();
  }

  private static String text(JsonValue value) {
    return ((JsonString) value).value();
  }

  private static String name(JsonValue value) {
    return new Name(text(value)).text();
  }

  private static long integer(JsonValue value) {
    return ((JsonInteger) value).value();
  }

  private static boolean bool(JsonValue value) {
    if (!(value instanceof JsonBoolean)) throw invalid();
    return value == JsonBoolean.TRUE;
  }

  /// A malformed context, distinguished from faults in the snapshot used for comparison.
  static final class InvalidContext extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    private InvalidContext() {
      super("invalid solved context");
    }

    InvalidContext(Throwable cause) {
      super("invalid solved context", cause);
    }
  }

  static InvalidContext invalid() {
    return new InvalidContext();
  }
}
