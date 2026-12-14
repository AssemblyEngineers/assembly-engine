package org.assemblyengine.engine.apply.fidelity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.directory.BlockFamily;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.store.Servers;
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
  private static final Registry.States NO_STATES = new Registry.States(Map.of(), Map.of());

  @TempDir Path site;

  // A plan that writes a barrel and a chest, each with a payload.
  private static PlanReading.Accepted plan() {
    var air = new Content.Plain("minecraft:air", Map.of());
    var barrel = new Cell(new Position(0, 0, 0), air, payload("minecraft:barrel"));
    var chest = new Cell(new Position(1, 0, 0), air, payload("minecraft:chest"));
    var families = new TreeMap<String, BlockFamily>(CodePointOrder.INSTANCE);
    families.put("minecraft:barrel", new BlockFamily("sha256:" + "1".repeat(64), "traits"));
    families.put("minecraft:chest", new BlockFamily("sha256:" + "2".repeat(64), "traits"));
    return new PlanReading.Accepted(
        "p-" + "0".repeat(64),
        "minecraft:overworld",
        new PlanReading.Origin("model", "snapshot"),
        false,
        new PlanReading.Cells(
            List.of(List.of(barrel, chest)), List.of(), List.of(), Map.of(), Map.of()),
        families,
        new PlanReading.Declared(new TreeSet<>(), new TreeMap<>()),
        new PlanReading.Supports(List.of(), List.of()),
        Optional.empty(),
        new PlanReading.Releases(List.of(), 0),
        List.of(),
        List.of());
  }

  private static PlanReading.Accepted chestPlan() {
    var air = new Content.Plain("minecraft:air", Map.of());
    var chest = new Cell(new Position(0, 0, 0), air, payload("minecraft:chest"));
    var families = new TreeMap<String, BlockFamily>(CodePointOrder.INSTANCE);
    families.put("minecraft:chest", new BlockFamily("sha256:" + "2".repeat(64), "traits"));
    return new PlanReading.Accepted(
        "p-" + "0".repeat(64),
        "minecraft:overworld",
        new PlanReading.Origin("model", "snapshot"),
        false,
        new PlanReading.Cells(List.of(List.of(chest)), List.of(), List.of(), Map.of(), Map.of()),
        families,
        new PlanReading.Declared(new TreeSet<>(), new TreeMap<>()),
        new PlanReading.Supports(List.of(), List.of()),
        Optional.empty(),
        new PlanReading.Releases(List.of(), 0),
        List.of(),
        List.of());
  }

  private static Content payload(String block) {
    return new Content.WithPayload(block, Map.of(), PAYLOAD);
  }

  private static Registry registry() {
    var family = RegistryFixtures.family(NO_STATES, RegistryFixtures.blockEntity());
    return new Registry(
        "1.20.1",
        Map.of("minecraft", "1.20.1"),
        Map.of("minecraft:barrel", family, "minecraft:chest", family));
  }

  private static Info info() {
    var settings = new Info.Settings(3, "0 0 * * *", Map.of(), true, true, true);
    return new Info(
        "0.1.0",
        "1.20.1",
        1728000,
        List.of(new Info.Dimension("minecraft:overworld", 0, 16)),
        0,
        new Box("minecraft:overworld", new Position(0, 0, 0), new Position(15, 15, 15)),
        settings);
  }

  private static Snapshot snapshot(long tick) {
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(new Content.Plain("minecraft:air", Map.of())),
            List.of(new SnapshotChunk.Run(0, 4096)));
    return new Snapshot(
        "minecraft:overworld", tick, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
  }

  // A barrel family without a default payload, and a chest family with the one the plan writes.
  private static List<Family> declared() {
    return List.of(family("minecraft:barrel"), family("minecraft:chest", PAYLOAD));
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
  void refusesAPlanWithAFamilyTheChecksRefuseBeforeSamplingAnotherThatHasNoRecord()
      throws IOException {
    try (var mod = new ScriptedMod()) {
      var server = new Servers.Server(mod.port(), "sandbox-key", true, List.of("/home/m/site"));

      // The barrel has no default payload, which refuses it, and the chest has no record.
      PlanReading.Accepted plan = plan();
      Outcome<Optional<Info>> outcome =
          Fidelity.run(site, plan, server, registry(), plan.families(), declared());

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
      PlanReading.Accepted accepted = plan();

      Outcome<Optional<Info>> outcome =
          Fidelity.run(
              site,
              accepted,
              server,
              registry(),
              accepted.families(),
              List.of(family("minecraft:barrel"), family("minecraft:chest")));

      assertInstanceOf(Outcome.Refused.class, outcome);
      List<Finding> findings = ((Outcome.Refused<Optional<Info>>) outcome).findings();
      assertEquals(
          List.of("minecraft:barrel", "minecraft:chest"),
          findings.stream().map(finding -> ((Finding.Named) finding).name()).toList());
      assertEquals(List.of("AE6013 no_family", "AE6013 no_family"), described(findings));
      assertEquals(List.of(), mod.requests());
      assertFalse(Files.exists(site.resolve(Fidelity.RECORDS)));
    }
  }

  @Test
  void restoresTheLastReadRunAfterAnInterruptedPollAndKeepsTheIoFailure() throws IOException {
    Thread applying = Thread.currentThread();
    PlanReading.Accepted plan = chestPlan();
    Family declaredChest = declared().getLast();
    var requests = Collections.synchronizedList(new ArrayList<String>());
    var state = new AtomicReference<TransactionState>();
    var releaseInterruptedGet = new CountDownLatch(1);
    var restoreArrived = new CountDownLatch(1);

    HttpServer mod =
        HttpServer.create(
            new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0), 0);
    var executor = Executors.newFixedThreadPool(2);
    mod.setExecutor(executor);
    mod.createContext(
        "/",
        exchange -> {
          String method = exchange.getRequestMethod();
          String path = exchange.getRequestURI().getRawPath();
          String query = exchange.getRequestURI().getRawQuery();
          requests.add(method + " " + path + (query == null ? "" : "?" + query));
          byte[] sent = exchange.getRequestBody().readAllBytes();
          int status;
          byte[] response;

          if (method.equals("GET") && path.equals("/v1/info")) {
            status = 200;
            response = info().toBytes();
          } else if (method.equals("GET") && path.equals("/v1/snapshot")) {
            status = 200;
            response = snapshot(info().tick()).toBytes();
          } else if (method.equals("POST") && path.equals("/v1/transactions")) {
            TransactionRequest transaction =
                switch (TransactionRequest.read(sent)) {
                  case Parsed.Accepted<TransactionRequest> accepted -> accepted.value();
                  case Parsed.Invalid<TransactionRequest> _ ->
                      throw new IllegalStateException("test request must be valid");
                };
            TransactionState running =
                new TransactionState(
                    transaction.key(),
                    new TransactionState.Request.Recorded(Fingerprint.of(sent).text()),
                    1,
                    0,
                    new Progress.Running(),
                    Purpose.FIDELITY,
                    new Cleanup.None());
            state.set(running);
            status = 202;
            response = running.toBytes();
          } else if (method.equals("GET") && path.startsWith("/v1/transactions/")) {
            applying.interrupt();
            await(releaseInterruptedGet, "restore handler did not release the interrupted GET");
            status = 200;
            response = state.get().toBytes();
          } else if (method.equals("POST") && path.endsWith("/restore")) {
            restoreArrived.countDown();
            releaseInterruptedGet.countDown();
            exchange.close();
            return;
          } else {
            status = 404;
            response = new byte[0];
          }

          exchange.sendResponseHeaders(status, response.length == 0 ? -1 : response.length);
          try (OutputStream output = exchange.getResponseBody()) {
            output.write(response);
          }
        });
    mod.start();
    try {
      var server =
          new Servers.Server(
              mod.getAddress().getPort(), "sandbox-key", true, List.of("/home/m/site"));

      EngineIoException failure =
          assertThrows(
              EngineIoException.class,
              () ->
                  Fidelity.run(
                      site, plan, server, registry(), plan.families(), List.of(declaredChest)));

      assertEquals(
          "http://127.0.0.1:" + mod.getAddress().getPort() + "/v1/transactions/" + state.get().id(),
          failure.path());
      assertInstanceOf(InterruptedIOException.class, failure.getCause());

      assertEquals(1, failure.getSuppressed().length);
      EngineIoException restoreFailure =
          assertInstanceOf(EngineIoException.class, failure.getSuppressed()[0]);
      assertEquals(
          "http://127.0.0.1:"
              + mod.getAddress().getPort()
              + "/v1/transactions/"
              + state.get().id()
              + "/restore",
          restoreFailure.path());
      assertInstanceOf(IOException.class, restoreFailure.getCause());

      assertEquals(0, restoreArrived.getCount());
      assertTrue(applying.isInterrupted());
      assertEquals(
          List.of(
              "GET /v1/info",
              "GET /v1/snapshot?dimension=minecraft%3Aoverworld&cx=0&cz=0&count_x=1&count_z=1",
              "POST /v1/transactions",
              "GET /v1/transactions/" + state.get().id(),
              "POST /v1/transactions/" + state.get().id() + "/restore"),
          List.copyOf(requests));
    } finally {
      releaseInterruptedGet.countDown();
      mod.stop(0);
      executor.shutdownNow();
      try {
        executor.awaitTermination(5, TimeUnit.SECONDS);
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      } finally {
        Thread.interrupted();
      }
    }
  }
}
