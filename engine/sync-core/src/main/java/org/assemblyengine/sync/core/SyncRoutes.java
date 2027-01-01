package org.assemblyengine.sync.core;

import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.core.game.GameSettings;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// The routes of the sync protocol: `GET /v1/info`, `GET /v1/registry`, `GET /v1/snapshot`, `POST
/// /v1/snapshot/stream`, which [StreamRoutes] answers, `PUT /v1/protections`, which
/// [ProtectionRoutes] answers, and the three transaction routes, which [TransactionRoutes] answers.
///
/// Every request needs the configured Bearer key, checked before the route is looked at so that an
/// unauthorized request learns nothing.
final class SyncRoutes {
  private static final Logger LOG = LoggerFactory.getLogger("assembly-sync");
  private static final String BEARER = "Bearer ";
  private static final int MAX_CHUNKS = 2112;
  private static final int MIN_COUNT = 1;
  private static final int MAX_RESOURCE_ID = 256;
  private static final int MAX_INTEGER_LENGTH = 10;
  private static final Pattern RESOURCE_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
  private static final Pattern INTEGER = Pattern.compile("-?(0|[1-9][0-9]*)");

  private static final String TRANSACTIONS = "/v1/transactions";
  private static final String TRANSACTION_PREFIX = TRANSACTIONS + "/";
  private static final String RESTORE = "/restore";
  private static final String PROTECTIONS = "/v1/protections";
  private static final String SNAPSHOT_STREAM = "/v1/snapshot/stream";

  private static final Comparator<Info.Dimension> BY_ID =
      Comparator.comparing(Info.Dimension::id, CodePointOrder.INSTANCE);

  private static final Map<String, Predicate<String>> SNAPSHOT_PARAMETERS = snapshotParameters();

  private final GameAccess game;
  private final SyncConfig config;
  private final Protections protections;
  private final TransactionRoutes transactions;
  private final ProtectionRoutes protectionRoutes;
  private final StreamRoutes streamRoutes;
  private final byte[] key;

  /// Serves a game, which the config's key protects and whose scratch box the config names, with
  /// the transactions and the protection list of its journal. No stream ever sees the server stop.
  SyncRoutes(GameAccess game, SyncConfig config, Transactions transactions) {
    this(game, config, transactions, () -> false, StreamTrace.NONE);
  }

  /// The same, with streams that end in a `stopped` frame once `stopping` is true and record what
  /// they do in the trace.
  SyncRoutes(
      GameAccess game,
      SyncConfig config,
      Transactions transactions,
      BooleanSupplier stopping,
      StreamTrace trace) {
    this.game = game;
    this.config = config;
    this.protections = transactions.protections;
    this.transactions = new TransactionRoutes(game, config.scratchBox(), transactions);
    this.protectionRoutes = new ProtectionRoutes(game, transactions);
    this.streamRoutes = new StreamRoutes(game, stopping, trace);
    this.key = config.key().getBytes(StandardCharsets.UTF_8);
  }

  /// Answers a request. A broken invariant of the mod is answered 500 `fault`.
  Reply handle(Request request) {
    if (!carriesKey(request)) {
      return Refusals.unauthorized();
    }
    if (!request.validProtocol()) {
      return Refusals.of(RefusalCode.INVALID_MEMBERS, "Invalid Assembly-Protocol header.");
    }
    try {
      return route(request);
    } catch (IllegalArgumentException | IllegalStateException | UncheckedIOException e) {
      LOG.error("A route broke an invariant", e);
      return Refusals.fault(String.valueOf(e.getMessage()));
    }
  }

  /// Whether the request carries the configured key as a Bearer credential. The comparison takes
  /// the same time wherever the keys first differ.
  private boolean carriesKey(Request request) {
    String header = request.authorization();
    if (!header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
      return false;
    }
    byte[] given = header.substring(BEARER.length()).getBytes(StandardCharsets.UTF_8);
    return MessageDigest.isEqual(given, key);
  }

  /// Answers an authorized request by its method.
  private Reply route(Request request) {
    Query query = Query.parse(request.query());
    return switch (request.method()) {
      case "GET" -> get(request, query);
      case "POST" -> post(request, query);
      case "PUT" -> put(request, query);
      default -> noSuchRoute();
    };
  }

  private Reply put(Request request, Query query) {
    return request.path().equals(PROTECTIONS)
        ? protectionRoutes.replace(request, query)
        : noSuchRoute();
  }

  /// Answers a `GET` of a path, which is one of the read routes, a transaction's state or nothing
  /// the server serves.
  private Reply get(Request request, Query query) {
    String path = request.path();
    return switch (path) {
      case "/v1/info" -> info(query, request.profile());
      case "/v1/registry" -> registry(query);
      case "/v1/snapshot" -> snapshot(query);
      default ->
          path.startsWith(TRANSACTION_PREFIX)
              ? transactions.read(
                  path.substring(TRANSACTION_PREFIX.length()), query, request.profile())
              : noSuchRoute();
    };
  }

  /// Answers a `POST` of a path, which submits a transaction, restores a fidelity run or is nothing
  /// the server serves. A restore takes no body, so a body it carries is not read.
  private Reply post(Request request, Query query) {
    String path = request.path();
    if (path.equals(TRANSACTIONS)) {
      return transactions.create(request, query);
    }
    if (path.equals(SNAPSHOT_STREAM)) {
      return streamRoutes.stream(request, query);
    }
    // The length check keeps `/v1/transactions/restore`, whose slashes the prefix and the suffix
    // share, from naming an id.
    if (path.length() >= TRANSACTION_PREFIX.length() + RESTORE.length()
        && path.startsWith(TRANSACTION_PREFIX)
        && path.endsWith(RESTORE)) {
      String id = path.substring(TRANSACTION_PREFIX.length(), path.length() - RESTORE.length());
      return transactions.restore(id, query);
    }
    return noSuchRoute();
  }

  // The protocol has no refusal for a route it does not define, so a request that matches no route
  // is answered as one that breaks the wire format.
  private static Reply noSuchRoute() {
    return Refusals.of(
        RefusalCode.INVALID_MEMBERS, "The server does not serve this method and path.");
  }

  /// Report the protocol of this request alongside the settings of one tick.
  private Reply info(Query query, Info.Profile profile) {
    Optional<Reply> mismatch = query.mismatch(Map.of());
    String protocol =
        profile == Info.Profile.CURRENT ? Info.PROTOCOL : Info.PROTOCOL_WITHOUT_RUNNING_WATER;
    return mismatch.orElseGet(
        () -> Reply.ok(game.onServerThread(() -> currentInfo(protocol)).toBytes()));
  }

  /// The info of one tick: the game time and the settings are read together, with the greatest
  /// version among the protection lists held then and the configured scratch box.
  private Info currentInfo(String protocol) {
    long tick = game.gameTime();
    var dimensions = new ArrayList<>(game.dimensions());
    dimensions.sort(BY_ID);
    GameSettings owned = game.settings();
    var forceloaded = new LinkedHashMap<String, List<ChunkPos>>();
    for (Map.Entry<String, List<ChunkPos>> held : owned.forceloaded().entrySet()) {
      if (!held.getValue().isEmpty()) {
        var chunks = new ArrayList<>(held.getValue());
        chunks.sort(Chunks.BY_Z_THEN_X);
        forceloaded.put(held.getKey(), chunks);
      }
    }

    var settings =
        new Info.Settings(
            owned.randomTickSpeed(),
            config.backupSchedule(),
            forceloaded,
            owned.tileDrops(),
            config.transactionItemDrops(),
            owned.saving());
    return new Info(
        game.modVersion(),
        game.gameVersion(),
        tick,
        dimensions,
        protections.held().version(),
        config.scratchBox(),
        settings,
        protocol);
  }

  private Reply registry(Query query) {
    Optional<Reply> mismatch = query.mismatch(Map.of());
    return mismatch.orElseGet(() -> Reply.ok(registryOf().toBytes()));
  }

  private Registry registryOf() {
    return game.onServerThread(game::registry);
  }

  /// Answers a snapshot request: the refusals of a mismatched parameter, too many chunks, a box
  /// past the largest chunk coordinate and an unknown dimension in that order, then the snapshot.
  private Reply snapshot(Query query) {
    Optional<Reply> mismatch = query.mismatch(SNAPSHOT_PARAMETERS);
    if (mismatch.isPresent()) {
      return mismatch.get();
    }

    var box =
        new Snapshot.Area(
            Integer.parseInt(query.value("cx")),
            Integer.parseInt(query.value("cz")),
            Integer.parseInt(query.value("count_x")),
            Integer.parseInt(query.value("count_z")));
    if ((long) box.countX() * box.countZ() > MAX_CHUNKS) {
      return Refusals.of(
          RefusalCode.TOO_MANY_CHUNKS,
          "The box holds more than " + MAX_CHUNKS + " chunks.",
          List.of(new Place.Parameter("count_x"), new Place.Parameter("count_z")));
    }

    Optional<Reply> beyond = beyondTheWorld(box);
    if (beyond.isPresent()) {
      return beyond.get();
    }

    return DimensionLookup.find(game, query.value("dimension"))
        .map(dimension -> Reply.ok(new SnapshotReader(game).read(dimension, box).toBytes()))
        .orElseGet(() ->
            Refusals.of(
                RefusalCode.UNKNOWN_DIMENSION,
                "The server has no such dimension.",
                List.of(new Place.Parameter("dimension"))));
  }

  /// A box whose far edge passes the largest chunk coordinate cannot be named in a snapshot, which
  /// lists every chunk by its coordinates, so the request breaks the wire format.
  private static Optional<Reply> beyondTheWorld(Snapshot.Area box) {
    var places = new ArrayList<Place>();
    if ((long) box.cx() + box.countX() - 1 > SnapshotReader.MAX_COORDINATE) {
      places.add(new Place.Parameter("count_x"));
    }
    if ((long) box.cz() + box.countZ() - 1 > SnapshotReader.MAX_COORDINATE) {
      places.add(new Place.Parameter("count_z"));
    }
    if (places.isEmpty()) {
      return Optional.empty();
    }

    return Optional.of(
        Refusals.of(
            RefusalCode.INVALID_MEMBERS,
            "The box reaches past the largest chunk coordinate.",
            places));
  }

  /// The parameters of a snapshot request in the order the protocol lists them, each with the test
  /// its value must pass.
  private static Map<String, Predicate<String>> snapshotParameters() {
    int farthest = SnapshotReader.MAX_COORDINATE;
    Predicate<String> coordinate = value -> isIntegerWithin(value, -farthest, farthest);
    Predicate<String> count = value -> isIntegerWithin(value, MIN_COUNT, MAX_CHUNKS);
    var parameters = new LinkedHashMap<String, Predicate<String>>();
    parameters.put("dimension", SyncRoutes::isResourceId);
    parameters.put("cx", coordinate);
    parameters.put("cz", coordinate);
    parameters.put("count_x", count);
    parameters.put("count_z", count);
    return Collections.unmodifiableMap(parameters);
  }

  /// Whether a text is a resource location of at most 256 characters.
  private static boolean isResourceId(String value) {
    return value.length() <= MAX_RESOURCE_ID && RESOURCE_ID.matcher(value).matches();
  }

  /// Whether a text is a decimal integer, with no sign but a minus and no leading zero, in a range.
  private static boolean isIntegerWithin(String value, int least, int most) {
    if (value.length() > MAX_INTEGER_LENGTH || !INTEGER.matcher(value).matches()) {
      return false;
    }
    long number = Long.parseLong(value);
    return number >= least && number <= most;
  }
}
