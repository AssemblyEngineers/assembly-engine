package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Route;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs the `PUT /v1/protections` cases of `engine/conformance/fixtures/sync-protocol` against the
/// routes of the mod, as that directory's README asks of a conformance test of the mod: it sends
/// each case's request to a server holding the protection list of the site `harbor` at version 3,
/// as the first request of the operation, and expects its status and body.
///
/// An answer 200 must equal the case's bytes. A refusal must carry the case's status, code and
/// places; the message is the mod's own words, so it is not compared. Three cases need the server
/// in a state a request alone does not give: `protections-transaction-active` is sent after the
/// `transaction-accepted` case, `protections-body-too-large` has no request body to send, so one
/// past the limit is built, and `protections-fault` is sent to a mod whose flushes fail.
class ProtectionRoutesConformanceTest {
  private static final String ACCEPTED = "protections-accepted";

  private static Request putOf(byte[] body, boolean withKey) {
    return new Request(
        "PUT",
        "/v1/protections",
        "",
        withKey ? "Bearer " + ConformanceFixtures.KEY : "",
        ByteBuffer.wrap(body));
  }

  private static ConformanceFixtures.Mod mod(Journal.Flush flush) throws IOException {
    return ConformanceFixtures.mod(
        FixtureWorld.Fault.NONE, FixtureWorld.Terrain.READY, List.of(), flush);
  }

  private static List<String> plainCases() {
    return List.of(
        ACCEPTED,
        "protections-invalid-json",
        "protections-other-site",
        "protections-inverted-box",
        "protections-stale-version",
        "protections-unknown-dimension");
  }

  @TestFactory
  Stream<DynamicTest> everyPutCaseIsAnsweredAsTheFixtureSays() {
    return plainCases().stream()
        .map(name -> dynamicTest(name, () -> assertPut(name, Journal::force, true)));
  }

  @Test
  void aRequestWithoutTheKeyIsAnsweredAsTheFixtureSays() throws IOException {
    assertPut("protections-unauthorized", Journal::force, false);
  }

  @Test
  void aListThatCannotBeWrittenIsAnsweredAsTheFixtureSays() throws IOException {
    Journal.Flush broken =
        channel -> {
          throw new IOException("the protection list could not be flushed");
        };

    assertPut("protections-fault", broken, true);
  }

  @Test
  void aListSentWhileATransactionIsActiveIsAnsweredAsTheFixtureSays() throws IOException {
    var mod = mod(Journal::force);
    var post =
        new Request(
            "POST",
            "/v1/transactions",
            "",
            "Bearer " + ConformanceFixtures.KEY,
            ByteBuffer.wrap(ConformanceFixtures.file("transaction-accepted", "request.json")));
    assertEquals(202, mod.routes().handle(post).status());

    Reply reply =
        mod.routes()
            .handle(
                putOf(
                    ConformanceFixtures.file("protections-transaction-active", "request.json"),
                    true));

    ConformanceFixtures.assertSameRefusal(
        ConformanceFixtures.file("protections-transaction-active", "response.json"),
        reply,
        Route.PUT_PROTECTIONS);
    mod.transactions().close();
  }

  @Test
  void aBodyOverTheLimitIsAnsweredAsTheFixtureSays() throws IOException {
    var mod = mod(Journal::force);

    Reply reply = mod.routes().handle(putOf(new byte[TransactionRoutes.MAX_BODY_BYTES + 1], true));

    ConformanceFixtures.assertSameRefusal(
        ConformanceFixtures.file("protections-body-too-large", "response.json"),
        reply,
        Route.PUT_PROTECTIONS);
    mod.transactions().close();
  }

  // After the accepted case, the info reports the version it published.
  @Test
  void theInfoReportsTheVersionTheAcceptedCasePublished() throws IOException {
    var mod = mod(Journal::force);
    assertEquals(
        200,
        mod.routes()
            .handle(putOf(ConformanceFixtures.file(ACCEPTED, "request.json"), true))
            .status());

    Reply info =
        mod.routes()
            .handle(new Request("GET", "/v1/info", "", "Bearer " + ConformanceFixtures.KEY));

    assertEquals(
        ConformanceFixtures.PROTECTION_VERSION + 1,
        ConformanceFixtures.accepted(Info.read(info.bytes())).protectionVersion());
    mod.transactions().close();
  }

  private static void assertPut(String name, Journal.Flush flush, boolean withKey)
      throws IOException {
    byte[] expected = ConformanceFixtures.file(name, "response.json");
    var mod = mod(flush);

    Reply reply =
        mod.routes().handle(putOf(ConformanceFixtures.file(name, "request.json"), withKey));

    if (reply.status() == 200) {
      assertEquals(new String(expected, StandardCharsets.UTF_8), reply.body());
    } else {
      ConformanceFixtures.assertSameRefusal(expected, reply, Route.PUT_PROTECTIONS);
    }
    mod.transactions().close();
  }

  @Test
  void everyProtectionsCaseOfTheDirectoryIsRun() throws IOException {
    var onDisk = new ArrayList<String>();
    try (Stream<Path> cases = Files.list(ConformanceFixtures.FIXTURES)) {
      cases
          .map(path -> path.getFileName().toString())
          .filter(name -> name.startsWith("protections-"))
          .sorted()
          .forEach(onDisk::add);
    }
    var run = new ArrayList<>(plainCases());
    run.addAll(
        List.of(
            "protections-unauthorized",
            "protections-fault",
            "protections-transaction-active",
            "protections-body-too-large"));
    Collections.sort(run);

    assertEquals(onDisk, run);
  }
}
