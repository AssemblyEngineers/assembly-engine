package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Pins the info and registry routes, the Bearer key and the refusals of the read routes, with a
/// fake game.
class ReadRoutesTest {
  private static final String SNAPSHOT_QUERY =
      "/v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1";
  private static final List<String> READ_ROUTES =
      List.of("/v1/info", "/v1/registry", SNAPSHOT_QUERY);

  @Test
  void infoGathersTheGameAndConfigSettingsInTheContractsOrder() {
    var game =
        new FakeGame()
            .withDimensions(
                new Info.Dimension(FakeGame.NETHER, 0, 32),
                new Info.Dimension(FakeGame.OVERWORLD, -64, 32))
            .forceloaded(
                Map.of(
                    FakeGame.OVERWORLD,
                    List.of(new ChunkPos(1, 0), new ChunkPos(0, 1), new ChunkPos(0, 0))));
    var routes = Fixtures.routes(game);

    Reply reply = routes.handle(Fixtures.get("/v1/info"));

    // Dimensions ascend by id and forceloaded chunks by cz then cx, whatever order the game gave;
    // the tick is the first task's, one past FIRST_TICK; the schedule comes from the config.
    String expected =
        """
        {"dimensions":[{"height":32,"id":"minecraft:overworld","min_y":-64},\
        {"height":32,"id":"minecraft:the_nether","min_y":0}],"game":"1.20.1","mod":"0.1.0",\
        "protection_version":0,"protocol":"0.2.0","scratch_box":null,\
        "settings":{"backup_schedule":"daily at 04:00",\
        "forceloaded":{"minecraft:overworld":[[0,0],[1,0],[0,1]]},"random_tick_speed":3,\
        "saving":true,"tile_drops":true,"transaction_item_drops":false},"tick":1001}\
        """;
    assertEquals(200, reply.status());
    assertEquals(expected, reply.body());
  }

  @Test
  void infoLeavesOutADimensionWithNoForcedChunks() {
    var game = new FakeGame().forceloaded(Map.of(FakeGame.NETHER, List.of()));
    var routes = Fixtures.routes(game);

    Reply reply = routes.handle(Fixtures.get("/v1/info"));

    assertTrue(reply.body().contains("\"forceloaded\":{}"), reply.body());
  }

  @Test
  void infoReadsEverythingInOneServerThreadTask() {
    var game = new FakeGame();
    var routes = Fixtures.routes(game);

    routes.handle(Fixtures.get("/v1/info"));

    assertEquals(List.of("task"), game.questions());
  }

  @Test
  void registryIsTheGamesDumpAsCanonicalJson() {
    var game = new FakeGame();
    var routes = Fixtures.routes(game);

    Reply reply = routes.handle(Fixtures.get("/v1/registry"));

    String dump = new String(Fixtures.registry().toBytes(), StandardCharsets.UTF_8);
    assertEquals(200, reply.status());
    assertEquals(dump, reply.body());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "Bearer",
        "Bearer ",
        "Bearer wrong-key",
        "Bearer correct-horse-battery-stapl",
        "Bearer correct-horse-battery-staples",
        "Bearer  correct-horse-battery-staple",
        "Bearer correct-horse-battery-staple ",
        "Bearer CORRECT-HORSE-BATTERY-STAPLE",
        "Basic correct-horse-battery-staple",
        "correct-horse-battery-staple"
      })
  void everyRouteRefusesAnythingButTheConfiguredKey(String authorization) {
    for (String target : READ_ROUTES) {
      var game = new FakeGame();
      var routes = Fixtures.routes(game);
      int question = target.indexOf('?');
      var request =
          new Request(
              "GET",
              question < 0 ? target : target.substring(0, question),
              question < 0 ? "" : target.substring(question + 1),
              authorization);

      Reply reply = routes.handle(request);

      Refusal refusal = Fixtures.refusal(reply, Route.INFO);
      assertEquals(401, reply.status(), target);
      assertEquals(RefusalCode.UNAUTHORIZED, refusal.code(), target);
      assertEquals(List.of(), game.questions(), "an unauthorized request reads nothing: " + target);
    }
  }

  @Test
  void theBearerSchemeNameIsCaseInsensitive() {
    var routes = Fixtures.routes(new FakeGame());
    var request = new Request("GET", "/v1/info", "", "bEaReR " + Fixtures.KEY);

    Reply reply = routes.handle(request);

    assertEquals(200, reply.status());
  }

  @Test
  void theKeyIsCheckedBeforeTheRouteSoAnUnknownPathStillAsksForIt() {
    var routes = Fixtures.routes(new FakeGame());
    var request = new Request("GET", "/v1/nothing", "", "");

    Reply reply = routes.handle(request);

    assertEquals(401, reply.status());
  }

  @Test
  void aRouteTheServerDoesNotServeIsRefusedAsNotMatchingTheOperations() {
    var routes = Fixtures.routes(new FakeGame());
    var post = new Request("POST", "/v1/info", "", "Bearer " + Fixtures.KEY);

    Reply unknownPath = routes.handle(Fixtures.get("/v1/nothing"));
    Reply wrongMethod = routes.handle(post);

    assertEquals(RefusalCode.INVALID_MEMBERS, Fixtures.refusal(unknownPath, Route.INFO).code());
    assertEquals(RefusalCode.INVALID_MEMBERS, Fixtures.refusal(wrongMethod, Route.INFO).code());
  }

  @ParameterizedTest
  @ValueSource(strings = {"/v1/info", "/v1/registry"})
  void aRouteWithNoParametersNamesEachParameterItIsGiven(String path) {
    var routes = Fixtures.routes(new FakeGame());

    Reply reply = routes.handle(Fixtures.get(path + "?x=1&y=2&x=3"));

    Refusal refusal = Fixtures.refusal(reply, Route.INFO);
    assertEquals(400, reply.status());
    assertEquals(RefusalCode.INVALID_MEMBERS, refusal.code());
    assertEquals(List.of(new Place.Parameter("x"), new Place.Parameter("y")), refusal.places());
  }

  @Test
  void aSnapshotRepeatingAParameterIsRefusedNotServedFromTheFirst() {
    var game = new FakeGame();
    var routes = Fixtures.routes(game);

    Reply reply = routes.handle(Fixtures.get(SNAPSHOT_QUERY + "&cx=0"));

    Refusal refusal = Fixtures.refusal(reply, Route.SNAPSHOT);
    assertEquals(400, reply.status());
    assertEquals(RefusalCode.INVALID_MEMBERS, refusal.code());
    assertEquals(List.of(new Place.Parameter("cx")), refusal.places());
    assertEquals(List.of(), game.questions(), "a refused request reads nothing");
  }

  @Test
  void aSnapshotMissingParametersIsRefusedNamingThemNotAFault() {
    var routes = Fixtures.routes(new FakeGame());

    Reply reply = routes.handle(Fixtures.get("/v1/snapshot?dimension=minecraft:overworld&cx=0"));

    Refusal refusal = Fixtures.refusal(reply, Route.SNAPSHOT);
    assertEquals(400, reply.status());
    assertEquals(RefusalCode.INVALID_MEMBERS, refusal.code());
    assertEquals(
        List.of(
            new Place.Parameter("cz"),
            new Place.Parameter("count_x"),
            new Place.Parameter("count_z")),
        refusal.places());
  }

  // `+5` reaches the route as a space and a five, `%2B5` as a plus and a five, and `%D9%A5` is an
  // Arabic-indic five: none is a decimal integer.
  @ParameterizedTest
  @ValueSource(strings = {"+5", "%2B5", "05", "5.0", "0x5", "%205", "%D9%A5", "-"})
  void aCoordinateThatIsNotACanonicalDecimalIntegerIsRefused(String cx) {
    var routes = Fixtures.routes(new FakeGame());
    String target =
        "/v1/snapshot?dimension=minecraft:overworld&cx=" + cx + "&cz=0&count_x=1&count_z=1";

    Reply reply = routes.handle(Fixtures.get(target));

    Refusal refusal = Fixtures.refusal(reply, Route.SNAPSHOT);
    assertEquals(400, reply.status());
    assertEquals(List.of(new Place.Parameter("cx")), refusal.places());
  }

  @ParameterizedTest
  @ValueSource(strings = {"-5", "0", "5"})
  void aCanonicalDecimalIntegerIsAcceptedAsACoordinate(String cx) {
    var routes = Fixtures.routes(new FakeGame());
    String target =
        "/v1/snapshot?dimension=minecraft:overworld&cx=" + cx + "&cz=0&count_x=1&count_z=1";

    Reply reply = routes.handle(Fixtures.get(target));

    assertEquals(200, reply.status());
  }

  @Test
  void aSnapshotUsesTheFirstMatchingDimensionInServerOrder() {
    var game =
        new FakeGame()
            .withDimensions(
                new Info.Dimension(FakeGame.OVERWORLD, -64, 32),
                new Info.Dimension(FakeGame.OVERWORLD, 0, 256));
    var routes = Fixtures.routes(game);

    Reply reply = routes.handle(Fixtures.get(SNAPSHOT_QUERY));

    assertEquals(200, reply.status());
    assertTrue(reply.body().contains("\"min_y\":-64"), reply.body());
  }

  @Test
  void aBrokenInvariantOfTheModIsAFaultThatNamesIt() {
    var game = new FakeGame().failingRegistry("the registry holds a block twice");
    var routes = Fixtures.routes(game);

    Reply reply = routes.handle(Fixtures.get("/v1/registry"));

    Refusal refusal = Fixtures.refusal(reply, Route.REGISTRY);
    assertEquals(500, reply.status());
    assertEquals(RefusalCode.FAULT, refusal.code());
    assertTrue(refusal.message().contains("the registry holds a block twice"), refusal.message());
  }

  @Test
  void aGameWithNoDimensionsIsAFaultNotAnInfoThatBreaksTheContract() {
    var game = new FakeGame().withDimensions();
    var routes = Fixtures.routes(game);

    Reply reply = routes.handle(Fixtures.get("/v1/info"));

    assertEquals(500, reply.status());
    assertEquals(RefusalCode.FAULT, Fixtures.refusal(reply, Route.INFO).code());
  }
}
