package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.ProtectionList;
import org.assemblyengine.sync.protocol.ProtectionLists;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Route;

/// What the conformance tests of the mod's routes share: where the fixtures are, the server they
/// were answered by, and how an answer is compared with a case.
final class ConformanceFixtures {
  static final Path FIXTURES = Path.of("..", "conformance", "fixtures", "sync-protocol");
  static final String KEY = "fixture-key";

  private ConformanceFixtures() {}

  /// The routes of a mod over a fixture world, with the transactions behind them.
  ///
  /// @param routes the routes
  /// @param transactions the record of transactions, opened over the world's journal
  record Mod(SyncRoutes routes, Transactions transactions) {}

  /// The site the fixture server holds a protection list for.
  static final String SITE = "harbor";

  /// The version of the protection list the fixture server holds for [#SITE], which the `info` case
  /// reports.
  static final long PROTECTION_VERSION = 3;

  /// The configuration the fixture server runs with, whose scratch box is the `info` case's.
  static SyncConfig config() throws IOException {
    Info info = accepted(Info.read(file("info", "response.json")));
    return new SyncConfig(KEY, 0, "daily at 04:00", false, info.scratchBox());
  }

  /// The configuration of the server that answers `transaction-no-scratch-box`: the fixture
  /// server's, with no scratch box.
  static SyncConfig configWithoutScratchBox() {
    return new SyncConfig(
        KEY, 0, "daily at 04:00", false, org.assemblyengine.sync.protocol.ScratchBox.Absent.NONE);
  }

  /// A mod over a fixture world whose journal is in a fresh directory, holding the protection boxes
  /// at [#PROTECTION_VERSION].
  static Mod mod(
      FixtureWorld.Fault fault,
      FixtureWorld.Terrain terrain,
      List<Box> protections,
      Journal.Flush flush)
      throws IOException {
    return mod(fault, terrain, config(), protections, flush);
  }

  /// A mod over a fixture world whose journal is in a fresh directory, with a configuration and
  /// holding the protection boxes at [#PROTECTION_VERSION].
  static Mod mod(
      FixtureWorld.Fault fault,
      FixtureWorld.Terrain terrain,
      SyncConfig config,
      List<Box> protections,
      Journal.Flush flush)
      throws IOException {
    Path journal = Files.createTempDirectory("fixture-journal");
    return mod(new FixtureWorld(registry(), fault, terrain, journal), config, protections, flush);
  }

  /// A mod over a fixture world, opening the journal in the world's directory with the protection
  /// boxes at [#PROTECTION_VERSION] beside it, as a list published before a restart is.
  static Mod mod(FixtureWorld world, List<Box> protections, Journal.Flush flush)
      throws IOException {
    return mod(world, config(), protections, flush, () -> false, StreamTrace.NONE);
  }

  /// The same, with streams that end in a `stopped` frame once `stopping` is true and record their
  /// steps in the trace.
  static Mod mod(FixtureWorld world, BooleanSupplier stopping, StreamTrace trace)
      throws IOException {
    return mod(world, config(), List.of(), Journal::force, stopping, trace);
  }

  /// A mod over a fixture world with a configuration, opening the journal as [#mod(FixtureWorld,
  /// List, Journal.Flush)] does.
  private static Mod mod(
      FixtureWorld world, SyncConfig config, List<Box> protections, Journal.Flush flush)
      throws IOException {
    return mod(world, config, protections, flush, () -> false, StreamTrace.NONE);
  }

  private static Mod mod(
      FixtureWorld world,
      SyncConfig config,
      List<Box> protections,
      Journal.Flush flush,
      BooleanSupplier stopping,
      StreamTrace trace)
      throws IOException {
    Files.write(
        world.journalDirectory().resolve(Protections.FILE),
        new ProtectionLists(List.of(new ProtectionList(SITE, protections, PROTECTION_VERSION)))
            .toBytes());
    Transactions transactions = Transactions.open(world, config, Transactions.STALL, flush);
    return new Mod(new SyncRoutes(world, config, transactions, stopping, trace), transactions);
  }

  /// The bytes of a case's file.
  static byte[] file(String name, String file) throws IOException {
    return Files.readAllBytes(FIXTURES.resolve(name).resolve(file));
  }

  /// The registry of the server, which is the `registry` case.
  static Registry registry() throws IOException {
    return accepted(Registry.read(file("registry", "response.json")));
  }

  /// The value a parse accepted, which fails the test when the fixture is not valid.
  static <T> T accepted(Parsed<T> parsed) {
    if (parsed instanceof Parsed.Accepted<T> accepted) {
      return accepted.value();
    }
    throw new AssertionError("the fixture is not valid: " + parsed);
  }

  /// A refusal must carry the case's status, code and places; the message is the mod's own words,
  /// so it is not compared, and neither are the places of a fault.
  static void assertSameRefusal(byte[] expected, Reply reply, Route route) {
    Refusal wanted = accepted(Refusal.read(expected, route));
    Refusal actual = accepted(Refusal.read(reply.bytes(), route));
    assertEquals(wanted.code().status(), reply.status());
    assertEquals(wanted.code(), actual.code());
    if (wanted.code() != RefusalCode.FAULT) {
      assertEquals(wanted.places(), actual.places());
      assertEquals(wanted.unlisted(), actual.unlisted());
    }
  }
}
