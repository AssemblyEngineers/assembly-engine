package org.assemblyengine.engine.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.apply.JsonPaths;
import org.assemblyengine.engine.command.FetchedSnapshot;
import org.assemblyengine.engine.command.SnapshotBox;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.engine.store.StreamingMod;
import org.assemblyengine.sync.protocol.Info;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins how a fetch judges the protocol of a mod before it asks for anything else: the version is
/// compared as numbers and read before any other member, a protocol that is no version or an info
/// that does not match is an answer not accepted, an answer that is not a 200 is mapped as the same
/// answer to the fetch's other requests, and every fetch asks for the info first and sends nothing
/// more to a mod it refuses.
class ModProtocolTest {
  private static final String KEY = "c3RvcmUta2V5LWZvci1maXh0dXJlcw==";
  private static final Path INFO =
      Path.of(
          System.getProperty("assembly.fixtureRoot"), "streamed-fetch", "info", "response.json");

  @TempDir Path site;

  @Test
  void aProtocolEarlierThanTheEnginesIsTooOldAndALaterOneIsTooNew() throws Exception {
    assertEquals(cause(Code.SYNC_PROTOCOL, Cause.TOO_OLD), judged(200, info("0.1.0")));
    assertEquals(cause(Code.SYNC_PROTOCOL, Cause.TOO_OLD), judged(200, info("0.1.99")));
    assertEquals(cause(Code.SYNC_PROTOCOL, Cause.TOO_NEW), judged(200, info("0.2.1")));
    assertEquals(cause(Code.SYNC_PROTOCOL, Cause.TOO_NEW), judged(200, info("0.3.1")));
    assertEquals(cause(Code.SYNC_PROTOCOL, Cause.TOO_NEW), judged(200, info("0.4.1")));
    assertEquals(cause(Code.SYNC_PROTOCOL, Cause.TOO_NEW), judged(200, info("1.0.0")));
  }

  @Test
  void versionsAreComparedAsNumbersSoTenIsLaterThanTwo() throws Exception {
    assertEquals(cause(Code.SYNC_PROTOCOL, Cause.TOO_NEW), judged(200, info("0.10.0")));
    assertEquals(cause(Code.SYNC_PROTOCOL, Cause.TOO_NEW), judged(200, info("0.2.10")));
    assertEquals(cause(Code.SYNC_PROTOCOL, Cause.TOO_OLD), judged(200, info("0.1.10")));
  }

  @Test
  void aVersionTooBigForAnIntIsStillLater() throws Exception {
    assertEquals(
        cause(Code.SYNC_PROTOCOL, Cause.TOO_NEW), judged(200, info("0.99999999999999999999999.0")));
  }

  @Test
  void theEnginesOwnProtocolAndTheOneBeforeItAreAccepted() throws Exception {
    assertEquals(Optional.empty(), judged(200, info("0.2.0")));
    assertEquals(Optional.empty(), judged(200, info("0.3.0")));
    assertEquals(Optional.empty(), judged(200, info("0.4.0")));
  }

  @Test
  void aProtocolThatIsNoVersionIsAnAnswerNotAccepted() throws Exception {
    Finding notAccepted = new Finding.Plain(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS, Place.NONE);
    for (String protocol :
        List.of(
            "0.2", "0.2.0.0", "00.2.0", "0.02.0", "v0.2.0", "", "0.2.x", "-1.2.0", "00.1.0",
            "0.03.0")) {
      assertEquals(Optional.of(notAccepted), judged(200, info(protocol)), protocol);
    }
  }

  @Test
  void anInfoThatIsNotCanonicalJsonIsAnAnswerNotAcceptedWhateverItsProtocol() throws Exception {
    // A space after the colon, on an older protocol and on the engine's own.
    for (String protocol : List.of("0.1.0", "0.2.0")) {
      byte[] spaced =
          bytes(
              text(info(protocol))
                  .replace(
                      "\"protocol\":\"" + protocol + "\"", "\"protocol\": \"" + protocol + "\""));

      assertEquals(cause(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS), judged(200, spaced), protocol);
    }
  }

  @Test
  void anInfoOfTheEnginesProtocolThatDoesNotMatchIsAnAnswerNotAccepted() throws Exception {
    byte[] lacksTick = bytes(text(info("0.2.0")).replace("\"tick\":", "\"tock\":"));

    assertEquals(cause(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS), judged(200, lacksTick));
    assertEquals(cause(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS), judged(200, bytes("{}")));
    assertEquals(cause(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS), judged(200, bytes("[]")));
    assertEquals(cause(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS), judged(200, bytes("not json")));
    assertEquals(
        cause(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS), judged(200, bytes("{\"protocol\":2}")));
  }

  @Test
  void theProtocolIsReadBeforeAnyOtherMemberSoAnOlderInfoIsNotAnInvalidInfo() throws Exception {
    // An info of an older mod has other members than this engine's, and is judged on its protocol.
    byte[] older = bytes("{\"protocol\":\"0.1.0\",\"somethingElse\":1}");

    assertEquals(cause(Code.SYNC_PROTOCOL, Cause.TOO_OLD), judged(200, older));
  }

  @Test
  void aRefusalTheRouteListsIsTheServersRefusalAndAnyOtherAnswerIsNotAccepted() throws Exception {
    assertEquals(
        cause(Code.SYNC_REFUSED, Cause.UNAUTHORIZED), judged(401, refusal("unauthorized")));
    assertEquals(
        cause(Code.SYNC_REFUSED, Cause.INVALID_MEMBERS), judged(400, refusal("invalid_members")));
    assertEquals(
        cause(Code.SYNC_REFUSED, Cause.INVALID_JSON), judged(400, refusal("invalid_json")));
    assertEquals(cause(Code.SYNC_REFUSED, Cause.FAULT), judged(500, refusal("fault")));
    // A refusal with another status than its code carries, a refusal the route does not list, a
    // status with no refusal and a refusal that is not one are all answers not accepted.
    Finding unexpected = new Finding.Plain(Code.APPLY_ANSWER, Cause.UNEXPECTED_STATUS, Place.NONE);
    assertEquals(Optional.of(unexpected), judged(503, refusal("fault")));
    assertEquals(Optional.of(unexpected), judged(422, refusal("unknown_dimension")));
    assertEquals(Optional.of(unexpected), judged(404, new byte[0]));
    assertEquals(Optional.of(unexpected), judged(201, info("0.2.0")));
    assertEquals(Optional.of(unexpected), judged(500, bytes("not a refusal")));
  }

  @Test
  void everyFetchAsksForTheInfoFirstAndSendsNothingMoreToAModItRefuses() throws Exception {
    try (StreamingMod mod = StreamingMod.start()) {
      mod.info(200, info("0.1.0"));
      Files.writeString(site.resolve("servers.json"), servers(mod));
      var store = new SnapshotStore(site);

      Outcome<String> registry = store.fetchRegistry("servers.json", "main");
      Outcome<String> snapshot =
          store
              .fetchSnapshot(
                  "servers.json", "main", new SnapshotBox("minecraft:overworld", 0, 0, 1, 1))
              .map(FetchedSnapshot::path);

      assertTrue(registry instanceof Outcome.Refused<String>);
      assertTrue(snapshot instanceof Outcome.Refused<String>);
      assertEquals(
          List.of("GET /v1/info", "GET /v1/info"),
          mod.requests().stream().map(r -> r.substring(0, r.indexOf('\n'))).toList());
    }
  }

  @Test
  void aFetchThatIsNotRefusedAsksForInfoBeforeItsOwnRequest() throws Exception {
    try (StreamingMod mod = StreamingMod.start()) {
      mod.info(200, info("0.2.0"));
      Files.writeString(site.resolve("servers.json"), servers(mod));

      new SnapshotStore(site).fetchRegistry("servers.json", "main");

      assertEquals(
          List.of("GET /v1/info", "GET /v1/registry"),
          mod.requests().stream().map(r -> r.substring(0, r.indexOf('\n'))).toList());
    }
  }

  @Test
  void theInfoOfAnAcceptedAnswerIsGivenWithItsDimensionsInTheOrderOfTheAnswer() throws Exception {
    try (StreamingMod mod = StreamingMod.start()) {
      mod.info(200, info("0.2.0"));

      var done =
          assertInstanceOf(
              Outcome.Done.class,
              ModProtocol.info(new Servers.Server(mod.port(), KEY, false, List.of())));

      var info = assertInstanceOf(Info.class, done.value());
      assertEquals("1.20.1", info.game());
      assertEquals(
          List.of("minecraft:overworld", "minecraft:the_end", "minecraft:the_nether"),
          info.dimensions().stream().map(Info.Dimension::id).toList());
    }
  }

  @Test
  void theInfoOfARefusedAnswerIsTheFindingCheckGives() throws Exception {
    try (StreamingMod mod = StreamingMod.start()) {
      mod.info(200, info("0.5.0"));

      var refused =
          assertInstanceOf(
              Outcome.Refused.class,
              ModProtocol.info(new Servers.Server(mod.port(), KEY, false, List.of())));

      assertEquals(
          List.of(new Finding.Plain(Code.SYNC_PROTOCOL, Cause.TOO_NEW, Place.NONE)),
          refused.findings());
    }
  }

  // ---- helpers

  private Optional<Finding> judged(int status, byte[] body) throws Exception {
    try (StreamingMod mod = StreamingMod.start()) {
      mod.info(status, body);
      return ModProtocol.check(new Servers.Server(mod.port(), KEY, false, List.of()));
    }
  }

  private static Optional<Finding> cause(Code code, Cause cause) {
    return Optional.of(new Finding.Plain(code, cause, Place.NONE));
  }

  private static byte[] info(String protocol) throws IOException {
    return bytes(
        text(Files.readAllBytes(INFO))
            .replace("\"protocol\":\"0.2.0\"", "\"protocol\":\"" + protocol + "\""));
  }

  private static String text(byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] refusal(String code) {
    return bytes(
        "{\"code\":\""
            + code
            + "\",\"message\":\"The request is refused.\",\"places\":[],\"unlisted\":0}");
  }

  private String servers(StreamingMod mod) {
    return "{\"main\": {\"key\": \""
        + KEY
        + "\", \"port\": "
        + mod.port()
        + ", \"sandbox\": false, \"sites\": [\""
        + JsonPaths.inString(site.toString())
        + "\"]}}";
  }
}
