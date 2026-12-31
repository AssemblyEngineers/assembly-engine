package org.assemblyengine.engine.apply.fidelity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.core.Corner;
import org.assemblyengine.engine.plan.directory.BlockFamily;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Cleanup;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the order of the two halves of the fidelity step: the checks made before any request come
/// first, so a plan one of whose families they refuse sends nothing, even when another of its
/// families has no record and would be sampled.
class FidelityTest {
  private static final String PAYLOAD = "AQID";
  private static final String BARREL = "minecraft:barrel";
  private static final String CHEST = "minecraft:chest";
  private static final Map<String, BlockFamily> PLAN_FAMILIES =
      Map.of(
          BARREL, new BlockFamily("sha256:" + "1".repeat(64), "traits"),
          CHEST, new BlockFamily("sha256:" + "2".repeat(64), "traits"));
  private static final Registry.States NO_STATES = new Registry.States(Map.of(), Map.of());

  @TempDir Path site;

  /// Makes one unit of payload writes, with each block at the next position along x.
  private static PlanReading.Request payloadRequest(String... blocks) {
    var air = new Content.Plain("minecraft:air", Map.of());
    var writes = new ArrayList<Cell>(blocks.length);
    var families = new TreeMap<String, BlockFamily>(CodePointOrder.INSTANCE);
    for (String block : blocks) {
      var payload = new Content.WithPayload(block, Map.of(), PAYLOAD);
      writes.add(new Cell(new Position(writes.size(), 0, 0), air, payload));
      families.put(block, PLAN_FAMILIES.get(block));
    }
    return new PlanReading.Request(
        "p-" + "0".repeat(64),
        "minecraft:overworld",
        new PlanReading.Origin("model", "snapshot"),
        new PlanReading.Declared(new TreeSet<>(), new TreeMap<>()),
        new PlanReading.PlanMetadata(families, List.of(), List.of()),
        OptionalInt.empty(),
        new PlanReading.Cells(List.of(writes), List.of(), List.of(), Map.of(), Map.of()),
        List.of(),
        new PlanReading.Releases(List.of(), 0));
  }

  private static Registry registry() {
    var family = RegistryFixtures.family(NO_STATES, RegistryFixtures.blockEntity());
    return new Registry(
        "1.20.1", Map.of("minecraft", "1.20.1"), Map.of(BARREL, family, CHEST, family));
  }

  private static Info info() {
    return info(Info.PROTOCOL_WITHOUT_PREDICTED);
  }

  private static Info info(String protocol) {
    var settings = new Info.Settings(3, "0 0 * * *", Map.of(), true, true, true);
    return new Info(
        "0.1.0",
        "1.20.1",
        1728000,
        List.of(new Info.Dimension("minecraft:overworld", 0, 16)),
        0,
        new Box("minecraft:overworld", new Position(0, 0, 0), new Position(15, 15, 15)),
        settings,
        protocol);
  }

  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());

  private static Snapshot snapshot(long tick, Content held) {
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0), List.of(held), List.of(new SnapshotChunk.Run(0, 4096)));
    return new Snapshot(
        "minecraft:overworld", tick, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
  }

  // A barrel family without a default payload, and a chest family with the one the plan writes.
  private static List<Family> declared() {
    return List.of(family(BARREL), family(CHEST, PAYLOAD));
  }

  private static Family family(String block) {
    return family(
        block,
        new Family.Writes(
            Optional.empty(), new Mask(List.of(), List.of(), List.of()), List.of(), List.of()));
  }

  private static Family family(String block, String payload) {
    return family(
        block,
        new Family.Writes(
            Optional.of(payload), new Mask(List.of(), List.of(), List.of()), List.of(), List.of()));
  }

  private static Family family(String block, Family.Writes writes) {
    var origin = new Family.Origin("core:storage", "pack.jar");
    String fingerprint = Fingerprint.of(block.getBytes(StandardCharsets.UTF_8)).text();
    var declared = new Family.Declared("{}", fingerprint);
    var behavior = new Family.Behavior(new TreeMap<>(), Optional.empty(), Optional.empty(), false);
    return new Family(block, origin, declared, writes, behavior);
  }

  private static List<String> described(List<Finding> findings) {
    return findings.stream()
        .map(finding -> finding.code().text() + " " + finding.cause().text())
        .toList();
  }

  private static void await(CountDownLatch latch, String message) throws IOException {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        throw new IOException(message);
      }
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IOException(message, exception);
    }
  }

  @Test
  void refusesRedirectedWorldRecordsBeforeSamplingOrWriting() throws IOException {
    Files.createDirectories(site.resolve("bay"));
    Files.createDirectories(site.resolve(".ae-world"));
    Files.writeString(site.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        site.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        site.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    var layout = org.assemblyengine.engine.WorldLayout.open(site);
    var records = Files.createDirectories(site.resolve(Fidelity.RECORDS));
    var sentinel = Files.writeString(records.resolve("prior.json"), "keep");
    Files.createSymbolicLink(layout.store().resolve("fidelity"), records);
    try (var mod = new ScriptedMod()) {
      var server = new Servers.Server(mod.port(), "sandbox-key", true, List.of("/home/m/site"));
      var request = payloadRequest(CHEST);
      assertThrows(
          EngineIoException.class,
          () ->
              Fidelity.run(
                  site,
                  layout,
                  request,
                  server,
                  registry(),
                  request.metadata().families(),
                  declared()));
      assertEquals(List.of(), mod.requests());
    }
    assertEquals("keep", Files.readString(sentinel));
    try (var files = Files.list(records)) {
      assertEquals(1, files.count());
    }
  }

  @Test
  void refusesAPlanWithAFamilyTheChecksRefuseBeforeSamplingAnotherThatHasNoRecord()
      throws IOException {
    try (var mod = new ScriptedMod()) {
      var server = new Servers.Server(mod.port(), "sandbox-key", true, List.of("/home/m/site"));

      // The barrel has no default payload, which refuses it, and the chest has no record.
      PlanReading.Request request = payloadRequest(BARREL, CHEST);
      Outcome<Optional<Info>> outcome =
          Fidelity.run(
              site, request, server, registry(), request.metadata().families(), declared());

      assertInstanceOf(Outcome.Refused.class, outcome);
      List<Finding> findings = ((Outcome.Refused<Optional<Info>>) outcome).findings();
      assertEquals(List.of("AE6013 no_family"), described(findings));
      assertEquals(List.of(), mod.requests());
      assertFalse(Files.exists(site.resolve(Fidelity.RECORDS)));
    }
  }

  @Test
  void collectsEveryScreeningFindingInBlockOrderBeforeRefusing() throws IOException {
    try (var mod = new ScriptedMod()) {
      var server = new Servers.Server(mod.port(), "sandbox-key", true, List.of("/home/m/site"));
      PlanReading.Request request = payloadRequest(BARREL, CHEST);

      Outcome<Optional<Info>> outcome =
          Fidelity.run(
              site,
              request,
              server,
              registry(),
              request.metadata().families(),
              List.of(family(BARREL), family(CHEST)));

      assertInstanceOf(Outcome.Refused.class, outcome);
      List<Finding> findings = ((Outcome.Refused<Optional<Info>>) outcome).findings();
      assertEquals(
          List.of(BARREL, CHEST),
          findings.stream().map(finding -> ((Finding.Named) finding).name()).toList());
      assertEquals(List.of("AE6013 no_family", "AE6013 no_family"), described(findings));
      assertEquals(List.of(), mod.requests());
      assertFalse(Files.exists(site.resolve(Fidelity.RECORDS)));
    }
  }

  @Test
  void restoresTheLastReadRunAfterAnInterruptedPollAndKeepsTheIoFailure() throws IOException {
    Thread applying = Thread.currentThread();
    PlanReading.Request request = payloadRequest(CHEST);
    Family declaredChest = family(CHEST, PAYLOAD);
    try (var mod = new InterruptedPollMod(applying)) {
      var server = new Servers.Server(mod.port(), "sandbox-key", true, List.of("/home/m/site"));

      EngineIoException failure =
          assertThrows(
              EngineIoException.class,
              () ->
                  Fidelity.run(
                      site,
                      request,
                      server,
                      registry(),
                      request.metadata().families(),
                      List.of(declaredChest)));

      String transaction = mod.transactionPath();
      String url = "http://127.0.0.1:" + mod.port() + transaction;
      assertEquals(url, failure.path());
      assertInstanceOf(InterruptedIOException.class, failure.getCause());

      assertEquals(1, failure.getSuppressed().length);
      EngineIoException restoreFailure =
          assertInstanceOf(EngineIoException.class, failure.getSuppressed()[0]);
      assertEquals(url + "/restore", restoreFailure.path());
      assertInstanceOf(IOException.class, restoreFailure.getCause());

      assertEquals(0, mod.restoreArrived.getCount(), "restore reached the mod");
      assertTrue(applying.isInterrupted());
      assertEquals(
          List.of(
              "GET /v1/info",
              "GET /v1/snapshot?dimension=minecraft%3Aoverworld&cx=0&cz=0&count_x=1&count_z=1",
              "POST /v1/transactions",
              "GET " + transaction,
              "POST " + transaction + "/restore"),
          List.copyOf(mod.requests));
    } finally {
      Thread.interrupted();
    }
  }

  // A chest family whose mask names the property of its corner.
  private static Family cornered() {
    var mask = new Mask(List.of("shape"), List.of(), List.of());
    var corner =
        new Corner(
            "shape",
            "facing",
            "half",
            "straight",
            "inner_left",
            "inner_right",
            "outer_left",
            "outer_right");
    Family plain = family(CHEST, PAYLOAD);
    return new Family(
        CHEST,
        plain.origin(),
        plain.declared(),
        new Family.Writes(Optional.of(PAYLOAD), mask, List.of(), List.of()),
        new Family.Behavior(
            new TreeMap<>(), Optional.empty(), Optional.empty(), false, Optional.of(corner)));
  }

  // The masks of the run that samples the chest over a scratch cell holding the content.
  private Map<String, Mask> maskedOver(Content held) throws IOException {
    return maskedOver(held, Info.PROTOCOL_WITHOUT_PREDICTED);
  }

  // The same on a mod of the protocol given.
  private Map<String, Mask> maskedOver(Content held, String protocol) throws IOException {
    Thread applying = Thread.currentThread();
    PlanReading.Request request = payloadRequest(CHEST);
    try (var mod = new InterruptedPollMod(applying, held, protocol)) {
      var server = new Servers.Server(mod.port(), "sandbox-key", true, List.of("/home/m/site"));

      assertThrows(
          EngineIoException.class,
          () ->
              Fidelity.run(
                  site,
                  request,
                  server,
                  registry(),
                  request.metadata().families(),
                  List.of(cornered())));

      return mod.masks.get();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void masksTheCornerPropertyOfARunOnlyWhenTheScratchCellHoldsAnotherBlock() throws IOException {
    assertEquals(List.of("shape"), maskedOver(AIR).get(CHEST).properties());

    var chest = new Content.WithPayload(CHEST, Map.of(), PAYLOAD);
    assertEquals(List.of(), maskedOver(chest).get(CHEST).properties());
  }

  @Test
  void givesTheCornerPropertyOfARunAsPredictedToAModThatTakesIt() throws IOException {
    var chest = new Content.WithPayload(CHEST, Map.of(), PAYLOAD);

    for (Content held : List.of(AIR, chest)) {
      Mask mask = maskedOver(held, Info.PROTOCOL).get(CHEST);
      assertEquals(List.of(), mask.properties());
      assertEquals(List.of("shape"), mask.predicted());
    }
  }

  /// Keeps the poll in flight until cleanup reaches the mod. The restore needs its own handler
  /// thread and intentionally drops the connection to exercise failure precedence.
  private static final class InterruptedPollMod implements AutoCloseable {
    private final Thread applying;
    private final HttpServer server;
    private final ExecutorService executor;
    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private final AtomicReference<TransactionState> state = new AtomicReference<>();
    private final CountDownLatch releaseInterruptedGet = new CountDownLatch(1);
    private final CountDownLatch restoreArrived = new CountDownLatch(1);
    private final AtomicReference<Map<String, Mask>> masks = new AtomicReference<>();
    private final Content held;
    private final String protocol;

    InterruptedPollMod(Thread applying) throws IOException {
      this(applying, AIR, Info.PROTOCOL_WITHOUT_PREDICTED);
    }

    InterruptedPollMod(Thread applying, Content held, String protocol) throws IOException {
      this.applying = applying;
      this.held = held;
      this.protocol = protocol;
      server =
          HttpServer.create(
              new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0), 0);
      executor = Executors.newFixedThreadPool(2);
      server.setExecutor(executor);
      server.createContext("/", this::answer);
      server.start();
    }

    int port() {
      return server.getAddress().getPort();
    }

    String transactionPath() {
      TransactionState running = state.get();
      assertNotNull(running, "the mod accepted the fidelity run");
      return "/v1/transactions/" + running.id();
    }

    private void answer(HttpExchange exchange) throws IOException {
      String route = exchange.getRequestMethod() + " " + exchange.getRequestURI().getRawPath();
      String query = exchange.getRequestURI().getRawQuery();
      requests.add(query == null ? route : route + "?" + query);
      byte[] sent = exchange.getRequestBody().readAllBytes();
      switch (route) {
        case "GET /v1/info" -> respond(exchange, 200, info(protocol).toBytes());
        case "GET /v1/snapshot" -> respond(exchange, 200, snapshot(info().tick(), held).toBytes());
        case "POST /v1/transactions" -> respond(exchange, 202, startRun(sent).toBytes());
        default -> answerTransaction(exchange, route);
      }
    }

    private TransactionState startRun(byte[] sent) {
      TransactionRequest transaction =
          switch (TransactionRequest.read(sent)) {
            case Parsed.Accepted<TransactionRequest> accepted -> accepted.value();
            case Parsed.Invalid<TransactionRequest> _ ->
                throw new IllegalStateException("test request must be valid");
          };
      masks.set(transaction.masks());
      var running =
          new TransactionState(
              transaction.key(),
              new TransactionState.Request.Recorded(Fingerprint.of(sent).text()),
              1,
              0,
              new Progress.Running(),
              Purpose.FIDELITY,
              new Cleanup.None());
      state.set(running);
      return running;
    }

    private void answerTransaction(HttpExchange exchange, String route) throws IOException {
      if (route.startsWith("GET /v1/transactions/")) {
        applying.interrupt();
        await(releaseInterruptedGet, "restore handler did not release the interrupted GET");
        respond(exchange, 200, state.get().toBytes());
      } else if (route.startsWith("POST ") && route.endsWith("/restore")) {
        restoreArrived.countDown();
        releaseInterruptedGet.countDown();
        exchange.close();
      } else {
        respond(exchange, 404, new byte[0]);
      }
    }

    private static void respond(HttpExchange exchange, int status, byte[] response)
        throws IOException {
      exchange.sendResponseHeaders(status, response.length == 0 ? -1 : response.length);
      try (OutputStream output = exchange.getResponseBody()) {
        output.write(response);
      }
    }

    @Override
    public void close() {
      releaseInterruptedGet.countDown();
      server.stop(0);
      executor.shutdownNow();
      boolean interrupted = Thread.interrupted();
      try {
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS), "the mod handlers stopped");
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      } finally {
        if (interrupted) {
          Thread.currentThread().interrupt();
        }
      }
    }
  }
}
