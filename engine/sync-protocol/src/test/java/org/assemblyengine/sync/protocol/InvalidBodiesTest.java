package org.assemblyengine.sync.protocol;

import static org.assemblyengine.sync.protocol.Bodies.with;
import static org.assemblyengine.sync.protocol.Bodies.without;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.JsonValue;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Pins each invalid body's refusal and JSON Pointer. The valid bodies establish the starting point
/// for the edits, including fidelity cleanup and the ordering of differing cells.
class InvalidBodiesTest {
  private static final Function<JsonValue, Parsed<?>> REQUEST = TransactionRequest::fromJson;
  private static final Function<JsonValue, Parsed<?>> STATE = TransactionState::fromJson;
  private static final Function<JsonValue, Parsed<?>> SNAPSHOT = Snapshot::fromJson;
  private static final Function<JsonValue, Parsed<?>> INFO = Info::fromJson;
  private static final Function<JsonValue, Parsed<?>> REGISTRY = Registry::fromJson;

  private static final BodyFixture REQUEST_BODY = new BodyFixture(REQUEST, Bodies.REQUEST);
  private static final BodyFixture SNAPSHOT_BODY = new BodyFixture(SNAPSHOT, Bodies.SNAPSHOT);
  private static final BodyFixture REGISTRY_BODY = new BodyFixture(REGISTRY, Bodies.REGISTRY);

  private static final String MASKS = "/masks/minecraft:grass_block";
  private static final String WRITE = "/units/0/0/write";
  private static final String FAMILY = "/blocks/minecraft:grass_block";
  private static final String SUPPORT = "/blocks/minecraft:lantern/traits/support";
  private static final String PARTNER = "/blocks/minecraft:tall_grass/traits/partner";
  private static final String STURDY = "/blocks/minecraft:oak_slab/traits/sturdy";
  private static final String REPLACEABLE = "/blocks/minecraft:tall_grass/traits/replaceable";
  private static final String EXCEPTION = "/blocks/minecraft:pumpkin/traits/connection_exception";
  private static final String FORCELOADED = "/settings/forceloaded/minecraft:overworld";
  private static final String FAILURE = "/failure";
  private static final String CLEANUP = "/cleanup";
  private static final String AWAITING = "{\"state\":\"awaiting\"}";
  private static final String FAILED_WITH =
      "{\"code\":\"fault\",\"message\":\"A batch broke.\",\"places\":%s,\"unlisted\":%s}";

  /// A body that should be refused, and the pointer of the member that should be named.
  record Case(String name, Function<JsonValue, Parsed<?>> reader, JsonValue body, String place) {}

  /// Each edit starts from the same valid body. Cases with a different refusal location name it
  /// explicitly, for example when deleting a member or breaking the order of an array.
  private record BodyFixture(Function<JsonValue, Parsed<?>> reader, String valid) {
    Case replace(String name, String member, String replacement) {
      return replace(name, member, replacement, member);
    }

    Case replace(String name, String member, String replacement, String place) {
      return invalid(name, with(valid, member, replacement), place);
    }

    Case remove(String name, String member, String place) {
      return invalid(name, without(valid, member), place);
    }

    Case invalid(String name, JsonValue body, String place) {
      return new Case(name, reader, body, place);
    }
  }

  @TestFactory
  Stream<DynamicTest> validBodiesAreAccepted() {
    return Stream.of(
        valid("request", REQUEST, Bodies.REQUEST),
        valid("fidelity request", REQUEST, Bodies.FIDELITY_REQUEST),
        valid("queued", STATE, Bodies.QUEUED),
        valid("cleaned", STATE, Bodies.CLEANED),
        valid(
            "awaiting cleanup",
            STATE,
            Bodies.CLEANED.replace(
                "{\"differing\":[[1,64,1],[2,64,1]],\"state\":\"restored\"}",
                "{\"state\":\"awaiting\"}")),
        valid(
            "restored with no cell differing",
            STATE,
            Bodies.CLEANED.replace("[[1,64,1],[2,64,1]]", "[]")),
        valid("running", STATE, Bodies.RUNNING),
        valid("restoring", STATE, Bodies.RESTORING),
        valid("done", STATE, Bodies.DONE),
        valid("failed", STATE, Bodies.FAILED),
        valid("snapshot", SNAPSHOT, Bodies.SNAPSHOT),
        valid("info", INFO, Bodies.INFO),
        valid("registry", REGISTRY, Bodies.REGISTRY));
  }

  @TestFactory
  Stream<DynamicTest> brokenBodiesAreRefusedAtTheBrokenMember() {
    return Stream.of(
            requests(),
            stateMetadata(),
            stateLifecycle(),
            cleanupStates(),
            failedStates(),
            failureDetails(),
            snapshotChunks(),
            snapshotRuns(),
            infoMetadata(),
            infoSettings(),
            registryFamilies(),
            supportAndPartnerRules(),
            sturdyRules(),
            registryStates())
        .flatMap(Collection::stream)
        .map(broken ->
            dynamicTest(
                broken.name(),
                () -> {
                  Parsed<?> parsed = broken.reader().apply(broken.body());

                  Refusal refusal = assertInstanceOf(Parsed.Invalid.class, parsed).refusal();
                  assertEquals(RefusalCode.INVALID_MEMBERS, refusal.code());
                  assertEquals(List.of(new Place.Member(broken.place())), refusal.places());
                  assertEquals(0, refusal.unlisted());
                }));
  }

  private static DynamicTest valid(
      String name, Function<JsonValue, Parsed<?>> reader, String text) {
    JsonValue body = Bodies.json(text);
    return dynamicTest(name, () -> assertInstanceOf(Parsed.Accepted.class, reader.apply(body)));
  }

  /// The broken request bodies, which `RequestScanTest` also reads.
  static List<Case> requests() {
    return Stream.of(requestEnvelope(), requestCells(), requestMasks(), maskTransitions())
        .flatMap(Collection::stream)
        .toList();
  }

  private static List<Case> requestEnvelope() {
    return List.of(
        REQUEST_BODY.remove("request lacks key", "/key", ""),
        REQUEST_BODY.replace("request has a member the schema lacks", "/extra", "1"),
        // Canonical keys ascend, so `z` comes after `units`, the last member a request has.
        REQUEST_BODY.replace("request has a member the schema lacks after units", "/z", "1"),
        REQUEST_BODY.replace("key is a number", "/key", "1"),
        REQUEST_BODY.replace("key has a space", "/key", "\"a b\""),
        REQUEST_BODY.replace("key is empty", "/key", "\"\""),
        REQUEST_BODY.replace("dimension has an uppercase letter", "/dimension", "\"Minecraft:x\""),
        REQUEST_BODY.replace("dimension has no namespace", "/dimension", "\"overworld\""),
        REQUEST_BODY.replace("not_after_tick is negative", "/not_after_tick", "-1"),
        REQUEST_BODY.replace("not_after_tick is a string", "/not_after_tick", "\"1\""),
        REQUEST_BODY.replace("purpose is plan (R-SYNC-121)", "/purpose", "\"plan\""),
        REQUEST_BODY.replace("purpose is a number", "/purpose", "1"));
  }

  private static List<Case> requestCells() {
    return List.of(
        REQUEST_BODY.replace("units is empty", "/units", "[]"),
        REQUEST_BODY.replace("a unit is empty", "/units/0", "[]"),
        REQUEST_BODY.replace("a position has two coordinates", "/units/0/0/at", "[1,2]"),
        REQUEST_BODY.replace("a coordinate is a string", "/units/0/0/at/1", "\"64\""),
        REQUEST_BODY.remove("a cell lacks expect", "/units/0/0/expect", "/units/0/0"),
        REQUEST_BODY.replace(
            "a rollback names a malformed id", "/units/0/0/running_water_of", "\"tx-abc\""),
        REQUEST_BODY.replace("a rollback names a null id", "/units/0/0/running_water_of", "null"),
        REQUEST_BODY.replace("a content has a member the schema lacks", WRITE + "/extra", "1"),
        REQUEST_BODY.replace(
            "a property name has an uppercase letter", WRITE + "/properties/Facing", "\"north\""),
        REQUEST_BODY.replace(
            "a property value has an uppercase letter", WRITE + "/properties/facing", "\"North\""),
        REQUEST_BODY.replace("a property value is a number", WRITE + "/properties/facing", "1"),
        REQUEST_BODY.replace("a payload is not whole base64 groups", WRITE + "/payload", "\"AAA\""),
        REQUEST_BODY.replace("a payload is empty", WRITE + "/payload", "\"\""),
        REQUEST_BODY.replace(
            "a payload has padding in the middle", WRITE + "/payload", "\"AA=AAAAA\""),
        REQUEST_BODY.replace("a payload has too much padding", WRITE + "/payload", "\"A===\""),
        REQUEST_BODY.replace(
            "a payload has a digit outside the alphabet", WRITE + "/payload", "\"AA-A\""));
  }

  private static List<Case> requestMasks() {
    return List.of(
        REQUEST_BODY.replace(
            "a mask has a member the schema lacks", "/masks/minecraft:dirt/extra", "1"),
        REQUEST_BODY.remove("a mask lacks transition", MASKS + "/transition", MASKS),
        REQUEST_BODY.replace(
            "a mask repeats a property",
            MASKS + "/properties",
            "[\"snowy\",\"snowy\"]",
            MASKS + "/properties/1"),
        REQUEST_BODY.replace("a mask property is not a name", MASKS + "/properties/0", "\"Snowy\""),
        REQUEST_BODY.replace(
            "a mask field starts with id", MASKS + "/fields", "[[\"id\"]]", MASKS + "/fields/0/0"),
        REQUEST_BODY.replace(
            "a mask field starts with x", MASKS + "/fields", "[[\"x\"]]", MASKS + "/fields/0/0"),
        REQUEST_BODY.replace(
            "a mask field has a path that is empty",
            MASKS + "/fields",
            "[[]]",
            MASKS + "/fields/0"),
        REQUEST_BODY.replace(
            "a mask field has an empty name",
            MASKS + "/fields",
            "[[\"Items\",\"\"]]",
            MASKS + "/fields/0/1"),
        REQUEST_BODY.replace(
            "a mask repeats a field",
            MASKS + "/fields",
            "[[\"Items\"],[\"Items\"]]",
            MASKS + "/fields/1"),
        REQUEST_BODY.replace("a mask predicts nothing", MASKS + "/predicted", "[]"),
        REQUEST_BODY.replace(
            "a mask predicts a property twice",
            MASKS + "/predicted",
            "[\"shape\",\"shape\"]",
            MASKS + "/predicted/1"),
        REQUEST_BODY.replace(
            "a mask predicts what is not a name",
            MASKS + "/predicted",
            "[\"Shape\"]",
            MASKS + "/predicted/0"),
        REQUEST_BODY.replace(
            "a mask predicts a property it keeps (R-SYNC-308)",
            MASKS + "/predicted",
            "[\"shape\",\"snowy\"]",
            MASKS + "/predicted/1"));
  }

  private static List<Case> maskTransitions() {
    return List.of(
        REQUEST_BODY.replace(
            "a mask transition is not a resource location",
            MASKS + "/transition",
            "[\"dirt\"]",
            MASKS + "/transition/0"),
        REQUEST_BODY.replace(
            "a mask repeats a transition",
            MASKS + "/transition",
            "[\"minecraft:dirt\",\"minecraft:dirt\"]",
            MASKS + "/transition/1"),
        REQUEST_BODY.remove(
            "a transition has no mask to come back (R-SYNC-44)",
            "/masks/minecraft:dirt",
            MASKS + "/transition/0"),
        REQUEST_BODY.replace(
            "a transition is not listed back (R-SYNC-44)",
            "/masks/minecraft:dirt/transition",
            "[]",
            MASKS + "/transition/0"),
        REQUEST_BODY.replace(
            "a transition goes to a block with no mask (R-SYNC-44)",
            "/masks/minecraft:dirt/transition/0",
            "\"minecraft:stone\""),
        REQUEST_BODY.replace(
            "a place with a slash in a block id is escaped (RFC 6901)",
            "/masks",
            "{\"minecraft:a/b\":{\"fields\":[],\"properties\":[],\"transition\":[\"minecraft:c\"]}}",
            "/masks/minecraft:a~1b/transition/0"));
  }

  private static List<Case> stateMetadata() {
    return List.of(
        new Case(
            "request has an uppercase digit",
            STATE,
            with(Bodies.QUEUED, "/request", "\"sha256:" + "A".repeat(64) + "\""),
            "/request"),
        new Case(
            "request is not a string", STATE, with(Bodies.QUEUED, "/request", "1"), "/request"),
        new Case(
            "id is another key's",
            STATE,
            with(Bodies.QUEUED, "/id", "\"tx-" + "0".repeat(64) + "\""),
            "/id"),
        new Case(
            "id has an uppercase digit",
            STATE,
            with(Bodies.QUEUED, "/id", "\"" + Bodies.ID_OF_A.toUpperCase(Locale.ROOT) + "\""),
            "/id"),
        new Case("written exceeds cells", STATE, with(Bodies.QUEUED, "/written", "4"), "/written"),
        new Case("written is negative", STATE, with(Bodies.QUEUED, "/written", "-1"), "/written"),
        new Case("cells is 0", STATE, with(Bodies.QUEUED, "/cells", "0"), "/cells"),
        new Case(
            "cells is over 2000000", STATE, with(Bodies.QUEUED, "/cells", "2000001"), "/cells"),
        new Case(
            "state is not one the schema lists",
            STATE,
            with(Bodies.QUEUED, "/state", "\"paused\""),
            "/state"));
  }

  private static List<Case> stateLifecycle() {
    return List.of(
        new Case(
            "queued has finished_tick",
            STATE,
            with(Bodies.QUEUED, "/finished_tick", "9"),
            "/finished_tick"),
        new Case(
            "running has failure",
            STATE,
            with(Bodies.RUNNING, "/failure", String.format(Locale.ROOT, FAILED_WITH, "[]", "0")),
            "/failure"),
        new Case("running has skipped", STATE, with(Bodies.RUNNING, "/skipped", "[]"), "/skipped"),
        new Case("restoring lacks failure", STATE, without(Bodies.RESTORING, "/failure"), ""),
        new Case(
            "restoring has finished_tick",
            STATE,
            with(Bodies.RESTORING, "/finished_tick", "9"),
            "/finished_tick"),
        new Case(
            "restoring has skipped", STATE, with(Bodies.RESTORING, "/skipped", "[]"), "/skipped"),
        new Case("done lacks finished_tick", STATE, without(Bodies.DONE, "/finished_tick"), ""),
        new Case(
            "done has failure",
            STATE,
            with(Bodies.DONE, "/failure", String.format(Locale.ROOT, FAILED_WITH, "[]", "0")),
            "/failure"),
        new Case("done has skipped", STATE, with(Bodies.DONE, "/skipped", "[]"), "/skipped"));
  }

  private static List<Case> cleanupStates() {
    return List.of(
        new Case(
            "purpose is plan (R-SYNC-121)",
            STATE,
            with(Bodies.CLEANED, "/purpose", "\"plan\""),
            "/purpose"),
        new Case(
            "a fidelity run that is done lacks cleanup (R-SYNC-122)",
            STATE,
            without(Bodies.CLEANED, "/cleanup"),
            ""),
        new Case(
            "a plan transaction has cleanup (R-SYNC-122)",
            STATE,
            with(Bodies.DONE, "/cleanup", AWAITING),
            "/cleanup"),
        new Case(
            "a queued fidelity run has cleanup (R-SYNC-122)",
            STATE,
            with(with(Bodies.QUEUED, "/purpose", "\"fidelity\""), "/cleanup", AWAITING),
            "/cleanup"),
        new Case(
            "cleanup state is not one the schema lists",
            STATE,
            with(Bodies.CLEANED, CLEANUP + "/state", "\"pending\""),
            CLEANUP + "/state"),
        new Case(
            "restored lacks differing",
            STATE,
            without(Bodies.CLEANED, CLEANUP + "/differing"),
            CLEANUP),
        new Case(
            "awaiting has differing",
            STATE,
            with(Bodies.CLEANED, CLEANUP + "/state", "\"awaiting\""),
            CLEANUP + "/differing"),
        new Case(
            "differing is not ascending by y (R-SYNC-124)",
            STATE,
            with(Bodies.CLEANED, CLEANUP + "/differing", "[[1,65,1],[2,64,1]]"),
            CLEANUP + "/differing/1"),
        new Case(
            "differing repeats a cell (R-SYNC-124)",
            STATE,
            with(Bodies.CLEANED, CLEANUP + "/differing", "[[1,64,1],[1,64,1]]"),
            CLEANUP + "/differing/1"),
        new Case(
            "cleanup has a member the schema lacks",
            STATE,
            with(Bodies.CLEANED, CLEANUP + "/extra", "1"),
            CLEANUP + "/extra"));
  }

  private static List<Case> failedStates() {
    String failed = Bodies.FAILED;
    return List.of(
        new Case("failed lacks skipped", STATE, without(failed, "/skipped"), ""),
        new Case("failed lacks finished_tick", STATE, without(failed, "/finished_tick"), ""),
        new Case("failed lacks failure", STATE, without(failed, "/failure"), ""),
        new Case(
            "finished_tick is negative",
            STATE,
            with(failed, "/finished_tick", "-1"),
            "/finished_tick"),
        new Case(
            "skipped is not ascending by y (R-SYNC-70)",
            STATE,
            with(failed, "/skipped", "[[1,65,1],[2,64,1]]"),
            "/skipped/1"),
        new Case(
            "skipped is not ascending by z (R-SYNC-70)",
            STATE,
            with(failed, "/skipped", "[[1,64,2],[2,64,1]]"),
            "/skipped/1"),
        new Case(
            "skipped is not ascending by x (R-SYNC-70)",
            STATE,
            with(failed, "/skipped", "[[2,64,1],[1,64,1]]"),
            "/skipped/1"),
        new Case(
            "skipped repeats a cell (R-SYNC-70)",
            STATE,
            with(failed, "/skipped", "[[1,64,1],[1,64,1]]"),
            "/skipped/1"));
  }

  private static List<Case> failureDetails() {
    String failed = Bodies.FAILED;
    return List.of(
        new Case(
            "failure code is not one the schema lists",
            STATE,
            with(failed, FAILURE + "/code", "\"oops\""),
            FAILURE + "/code"),
        new Case(
            "failure message is empty",
            STATE,
            with(failed, FAILURE + "/message", "\"\""),
            FAILURE + "/message"),
        new Case(
            "failure lists more than 64 places",
            STATE,
            with(failed, FAILURE + "/places", places(65)),
            FAILURE + "/places"),
        new Case(
            "failure has unlisted places before 64 are listed (R-SYNC-11)",
            STATE,
            with(failed, FAILURE + "/unlisted", "1"),
            FAILURE + "/unlisted"),
        new Case(
            "failure has a negative unlisted",
            STATE,
            with(failed, FAILURE + "/unlisted", "-1"),
            FAILURE + "/unlisted"),
        new Case(
            "a place names a cell and a chunk",
            STATE,
            with(failed, FAILURE + "/places", "[{\"cell\":[1,2,3],\"chunk\":[0,0]}]"),
            FAILURE + "/places/0"),
        new Case(
            "a place names nothing",
            STATE,
            with(failed, FAILURE + "/places", "[{}]"),
            FAILURE + "/places/0"),
        new Case(
            "a place names a kind the schema lacks",
            STATE,
            with(failed, FAILURE + "/places", "[{\"block\":\"minecraft:air\"}]"),
            FAILURE + "/places/0/block"),
        new Case(
            "a place member is a number",
            STATE,
            with(failed, FAILURE + "/places", "[{\"member\":1}]"),
            FAILURE + "/places/0/member"),
        new Case(
            "a place parameter is empty",
            STATE,
            with(failed, FAILURE + "/places", "[{\"parameter\":\"\"}]"),
            FAILURE + "/places/0/parameter"),
        new Case(
            "a place chunk is outside the range",
            STATE,
            with(failed, FAILURE + "/places", "[{\"chunk\":[1875001,0]}]"),
            FAILURE + "/places/0/chunk/0"));
  }

  private static List<Case> snapshotChunks() {
    String chunk = "/chunks/0";
    return List.of(
        SNAPSHOT_BODY.replace("height is not a multiple of 16", "/height", "17"),
        SNAPSHOT_BODY.replace("height is below 16", "/height", "0"),
        SNAPSHOT_BODY.replace("tick is negative", "/tick", "-1"),
        SNAPSHOT_BODY.replace("chunks is empty", "/chunks", "[]"),
        SNAPSHOT_BODY.remove("a chunk of the box is missing (R-SYNC-23)", "/chunks/1", "/chunks"),
        SNAPSHOT_BODY.invalid(
            "chunks are not ascending (R-SYNC-23)",
            with(with(Bodies.SNAPSHOT, "/chunks/0/chunk", "[1,0]"), "/chunks/1/chunk", "[0,0]"),
            chunk + "/chunk"),
        SNAPSHOT_BODY.replace("a chunk repeats (R-SYNC-23)", "/chunks/1/chunk", "[0,0]"),
        SNAPSHOT_BODY.replace("box count_x is 0", "/box/count_x", "0"),
        SNAPSHOT_BODY.replace("box count_z is over 2112", "/box/count_z", "2113"),
        SNAPSHOT_BODY.replace("box cx is out of range", "/box/cx", "1875001"),
        SNAPSHOT_BODY.remove("an ok chunk lacks runs", chunk + "/runs", chunk),
        SNAPSHOT_BODY.remove("an ok chunk lacks palette", chunk + "/palette", chunk),
        SNAPSHOT_BODY.replace("a chunk that is not ok has a palette", "/chunks/1/palette", "[]"),
        SNAPSHOT_BODY.replace("a chunk that is not ok has runs", "/chunks/1/runs", "[]"),
        SNAPSHOT_BODY.replace(
            "a chunk status is not one the schema lists", "/chunks/1/status", "\"lost\""));
  }

  private static List<Case> snapshotRuns() {
    String chunk = "/chunks/0";
    return List.of(
        SNAPSHOT_BODY.replace("runs are not pairs", chunk + "/runs", "[0,2048,1]"),
        SNAPSHOT_BODY.replace("runs are empty", chunk + "/runs", "[]"),
        SNAPSHOT_BODY.replace(
            "runs cover fewer cells than the chunk (R-SYNC-54)",
            chunk + "/runs/1",
            "2047",
            chunk + "/runs"),
        SNAPSHOT_BODY.replace(
            "runs cover more cells than the chunk (R-SYNC-54)",
            chunk + "/runs/3",
            "2049",
            chunk + "/runs"),
        SNAPSHOT_BODY.replace(
            "a run counts 0 (R-SYNC-54)", chunk + "/runs", "[0,0,1,4096]", chunk + "/runs/1"),
        SNAPSHOT_BODY.replace("a run names no palette entry (R-SYNC-54)", chunk + "/runs/2", "2"),
        SNAPSHOT_BODY.replace("a run index is negative (R-SYNC-54)", chunk + "/runs/2", "-1"),
        SNAPSHOT_BODY.replace(
            "adjacent runs have one index (R-SYNC-55)",
            chunk + "/runs",
            "[0,1024,0,1024,1,2048]",
            chunk + "/runs/2"),
        SNAPSHOT_BODY.replace(
            "the palette holds an entry no run uses (R-SYNC-53)",
            chunk + "/runs",
            "[0,4096]",
            chunk + "/palette"),
        SNAPSHOT_BODY.replace(
            "the palette repeats a content (R-SYNC-53)",
            chunk + "/palette/1",
            "{\"block\":\"minecraft:air\",\"properties\":{}}"),
        SNAPSHOT_BODY.replace(
            "the palette is not in first-use order (R-SYNC-53)",
            chunk + "/runs",
            "[1,2048,0,2048]",
            chunk + "/runs/0"),
        SNAPSHOT_BODY.replace(
            "a palette content has a bad block", chunk + "/palette/0/block", "\"AIR\""));
  }

  private static List<Case> infoMetadata() {
    String text = Bodies.INFO;
    String overworld = "{\"height\":384,\"id\":\"minecraft:overworld\",\"min_y\":-64}";
    String nether = "{\"height\":256,\"id\":\"minecraft:the_nether\",\"min_y\":0}";
    return List.of(
        new Case(
            "protocol is the earlier version",
            INFO,
            with(text, "/protocol", "\"0.1.0\""),
            "/protocol"),
        new Case(
            "protocol is a later version",
            INFO,
            with(text, "/protocol", "\"0.10.0\""),
            "/protocol"),
        new Case("protocol is a number", INFO, with(text, "/protocol", "1"), "/protocol"),
        new Case("mod is empty", INFO, with(text, "/mod", "\"\""), "/mod"),
        new Case("game is empty", INFO, with(text, "/game", "\"\""), "/game"),
        new Case("tick is negative", INFO, with(text, "/tick", "-1"), "/tick"),
        new Case(
            "protection_version is negative (R-SYNC-104)",
            INFO,
            with(text, "/protection_version", "-1"),
            "/protection_version"),
        new Case(
            "protection_version is absent (R-SYNC-104)",
            INFO,
            without(text, "/protection_version"),
            ""),
        new Case("dimensions is empty", INFO, with(text, "/dimensions", "[]"), "/dimensions"),
        new Case(
            "dimensions are not ascending by id (R-SYNC-16)",
            INFO,
            with(text, "/dimensions", "[" + nether + "," + overworld + "]"),
            "/dimensions/1"),
        new Case(
            "a dimension repeats (R-SYNC-16)",
            INFO,
            with(text, "/dimensions", "[" + overworld + "," + overworld + "]"),
            "/dimensions/1"),
        new Case(
            "a height is not a multiple of 16",
            INFO,
            with(text, "/dimensions/0/height", "100"),
            "/dimensions/0/height"),
        new Case(
            "a dimension id is not a resource location",
            INFO,
            with(text, "/dimensions/0/id", "\"overworld\""),
            "/dimensions/0/id"),
        new Case(
            "scratch_box is a string",
            INFO,
            with(text, "/scratch_box", "\"none\""),
            "/scratch_box"),
        new Case(
            "scratch_box has a member the schema lacks",
            INFO,
            with(
                text,
                "/scratch_box",
                "{\"dimension\":\"minecraft:overworld\",\"max\":[1,1,1],\"min\":[0,0,0],\"x\":1}"),
            "/scratch_box/x"),
        new Case(
            "scratch_box lacks min",
            INFO,
            with(text, "/scratch_box", "{\"dimension\":\"minecraft:overworld\",\"max\":[1,1,1]}"),
            "/scratch_box"),
        new Case("scratch_box is absent", INFO, without(text, "/scratch_box"), ""));
  }

  private static List<Case> infoSettings() {
    String text = Bodies.INFO;
    return List.of(
        new Case("settings lacks saving", INFO, without(text, "/settings/saving"), "/settings"),
        new Case(
            "saving is a string",
            INFO,
            with(text, "/settings/saving", "\"yes\""),
            "/settings/saving"),
        new Case(
            "random_tick_speed is negative",
            INFO,
            with(text, "/settings/random_tick_speed", "-1"),
            "/settings/random_tick_speed"),
        new Case(
            "backup_schedule is empty",
            INFO,
            with(text, "/settings/backup_schedule", "\"\""),
            "/settings/backup_schedule"),
        new Case(
            "forceloaded chunks are not ascending by cz then cx",
            INFO,
            with(text, FORCELOADED, "[[0,1],[1,0]]"),
            FORCELOADED + "/1"),
        new Case(
            "forceloaded chunks are not ascending by cx within a cz",
            INFO,
            with(text, FORCELOADED, "[[1,0],[0,0]]"),
            FORCELOADED + "/1"),
        new Case(
            "a forceloaded chunk repeats",
            INFO,
            with(text, FORCELOADED, "[[1,0],[1,0]]"),
            FORCELOADED + "/1"),
        new Case(
            "a dimension lists no forceloaded chunk",
            INFO,
            with(text, FORCELOADED, "[]"),
            FORCELOADED),
        new Case(
            "a forceloaded chunk is out of range",
            INFO,
            with(text, FORCELOADED + "/0/1", "-1875001"),
            FORCELOADED + "/0/1"),
        new Case(
            "a forceloaded dimension is not a resource location",
            INFO,
            with(text, "/settings/forceloaded", "{\"Over\":[[0,0]]}"),
            "/settings/forceloaded/Over"));
  }

  private static List<Case> registryFamilies() {
    return List.of(
        REGISTRY_BODY.replace("game is empty", "/game", "\"\""),
        REGISTRY_BODY.replace("mods is empty", "/mods", "{}"),
        REGISTRY_BODY.replace("a mod has no version", "/mods/minecraft", "\"\""),
        REGISTRY_BODY.replace("blocks is empty", "/blocks", "{}"),
        REGISTRY_BODY.replace(
            "a block id is not a resource location",
            "/blocks",
            "{\"Grass\":" + family() + "}",
            "/blocks/Grass"),
        REGISTRY_BODY.replace("a family has no mod", FAMILY + "/mod", "\"\""),
        REGISTRY_BODY.replace("traits lacks block_entity", FAMILY + "/traits", "{}"),
        REGISTRY_BODY.replace(
            "block_entity is a string", FAMILY + "/traits/block_entity", "\"no\""));
  }

  private static List<Case> supportAndPartnerRules() {
    String text = Bodies.REGISTRY;
    return List.of(
        new Case("support holds no rule", REGISTRY, with(text, SUPPORT, "[]"), SUPPORT),
        new Case(
            "a support direction is not one of the six",
            REGISTRY,
            with(text, SUPPORT + "/0/direction", "\"sideways\""),
            SUPPORT + "/0/direction"),
        new Case(
            "a support rule lacks when",
            REGISTRY,
            without(text, SUPPORT + "/0/when"),
            SUPPORT + "/0"),
        new Case(
            "a support rule names a property the block lacks (R-SYNC-95)",
            REGISTRY,
            with(text, SUPPORT + "/0/when", "{\"lit\":\"true\"}"),
            SUPPORT + "/0/when/lit"),
        new Case(
            "a support rule gives a value the property lacks (R-SYNC-95)",
            REGISTRY,
            with(text, SUPPORT + "/0/when/hanging", "\"maybe\""),
            SUPPORT + "/0/when/hanging"),
        new Case(
            "support rules name different properties (R-SYNC-95)",
            REGISTRY,
            with(text, SUPPORT + "/1/when", "{}"),
            SUPPORT + "/1/when"),
        new Case(
            "support rules repeat a state (R-SYNC-95)",
            REGISTRY,
            with(text, SUPPORT + "/1/when/hanging", "\"true\""),
            SUPPORT + "/1/when"),
        new Case(
            "support rules are out of product order (R-SYNC-96)",
            REGISTRY,
            with(
                text,
                SUPPORT,
                "[{\"direction\":\"down\",\"when\":{\"hanging\":\"false\"}},"
                    + "{\"direction\":\"up\",\"when\":{\"hanging\":\"true\"}}]"),
            SUPPORT + "/1/when"),
        new Case("partner holds no rule", REGISTRY, with(text, PARTNER, "[]"), PARTNER),
        new Case(
            "a partner direction is not up or down",
            REGISTRY,
            with(text, PARTNER + "/0/direction", "\"north\""),
            PARTNER + "/0/direction"),
        new Case(
            "a partner rule gives a value the property lacks (R-SYNC-135)",
            REGISTRY,
            with(text, PARTNER + "/0/when/half", "\"middle\""),
            PARTNER + "/0/when/half"),
        new Case(
            "partner rules name different properties (R-SYNC-135)",
            REGISTRY,
            with(text, PARTNER + "/1/when", "{}"),
            PARTNER + "/1/when"),
        new Case(
            "partner rules are out of product order (R-SYNC-136)",
            REGISTRY,
            with(
                text,
                PARTNER,
                "[{\"direction\":\"up\",\"when\":{\"half\":\"lower\"}},"
                    + "{\"direction\":\"down\",\"when\":{\"half\":\"upper\"}}]"),
            PARTNER + "/1/when"));
  }

  private static List<Case> sturdyRules() {
    String text = Bodies.REGISTRY;
    return List.of(
        new Case("sturdy holds no rule", REGISTRY, with(text, STURDY, "[]"), STURDY),
        new Case(
            "a sturdy face is not one of the six",
            REGISTRY,
            with(text, STURDY + "/0/faces/0", "\"sideways\""),
            STURDY + "/0/faces/0"),
        new Case(
            "a sturdy rule lists no face (R-SYNC-220)",
            REGISTRY,
            with(text, STURDY + "/0/faces", "[]"),
            STURDY + "/0/faces"),
        new Case(
            "a sturdy rule repeats a face (R-SYNC-221)",
            REGISTRY,
            with(text, STURDY + "/2/faces", "[\"down\",\"down\"]"),
            STURDY + "/2/faces/1"),
        new Case(
            "a sturdy rule lists its faces out of order (R-SYNC-221)",
            REGISTRY,
            with(text, STURDY + "/2/faces", "[\"up\",\"down\"]"),
            STURDY + "/2/faces/1"),
        new Case(
            "a sturdy rule lacks faces",
            REGISTRY,
            without(text, STURDY + "/0/faces"),
            STURDY + "/0"),
        new Case(
            "a sturdy rule lacks when", REGISTRY, without(text, STURDY + "/0/when"), STURDY + "/0"),
        new Case(
            "a sturdy rule names a property the block lacks (R-SYNC-222)",
            REGISTRY,
            with(text, STURDY + "/0/when", "{\"lit\":\"true\"}"),
            STURDY + "/0/when/lit"),
        new Case(
            "a sturdy rule gives a value the property lacks (R-SYNC-222)",
            REGISTRY,
            with(text, STURDY + "/0/when/type", "\"middle\""),
            STURDY + "/0/when/type"),
        new Case(
            "sturdy rules name different properties (R-SYNC-222)",
            REGISTRY,
            with(text, STURDY + "/1/when", "{}"),
            STURDY + "/1/when"),
        new Case(
            "sturdy rules repeat a state (R-SYNC-222)",
            REGISTRY,
            with(text, STURDY + "/1/when/type", "\"top\""),
            STURDY + "/1/when"),
        REGISTRY_BODY.replace(
            "sturdy rules are out of product order (R-SYNC-223)",
            STURDY,
            "[{\"faces\":[\"down\"],\"when\":{\"type\":\"bottom\"}},"
                + "{\"faces\":[\"up\"],\"when\":{\"type\":\"top\"}}]",
            STURDY + "/1/when"));
  }

  private static List<Case> registryStates() {
    String text = Bodies.REGISTRY;
    String states = FAMILY + "/states";
    return List.of(
        new Case(
            "replaceable is false, which the wire leaves out (R-SYNC-280)",
            REGISTRY,
            with(text, REPLACEABLE, "false"),
            REPLACEABLE),
        new Case(
            "replaceable is not a boolean",
            REGISTRY,
            with(text, REPLACEABLE, "\"true\""),
            REPLACEABLE),
        new Case(
            "connection_exception is false, which the wire leaves out (R-SYNC-300)",
            REGISTRY,
            with(text, EXCEPTION, "false"),
            EXCEPTION),
        new Case(
            "connection_exception is not a boolean",
            REGISTRY,
            with(text, EXCEPTION, "\"true\""),
            EXCEPTION),
        new Case(
            "a property has one value",
            REGISTRY,
            with(text, states + "/properties/snowy", "[\"false\"]"),
            states + "/properties/snowy"),
        new Case(
            "a property repeats a value",
            REGISTRY,
            with(text, states + "/properties/snowy", "[\"false\",\"false\"]"),
            states + "/properties/snowy/1"),
        new Case(
            "a property value is not a name",
            REGISTRY,
            with(text, states + "/properties/snowy/1", "\"True\""),
            states + "/properties/snowy/1"),
        new Case(
            "a property name is not a name",
            REGISTRY,
            with(text, states + "/properties", "{\"Snowy\":[\"false\",\"true\"]}"),
            states + "/properties/Snowy"),
        new Case(
            "a default is not one of the values (R-SYNC-18)",
            REGISTRY,
            with(text, states + "/default/snowy", "\"maybe\""),
            states + "/default/snowy"),
        new Case(
            "a default names a property the block lacks",
            REGISTRY,
            with(text, states + "/default/extra", "\"false\""),
            states + "/default/extra"),
        new Case(
            "defaults lack a property",
            REGISTRY,
            with(text, states + "/default", "{}"),
            states + "/default"),
        new Case("states lacks default", REGISTRY, without(text, states + "/default"), states));
  }

  private static String family() {
    return "{\"mod\":\"minecraft\",\"states\":{\"default\":{},\"properties\":{}},\"traits\":{\"block_entity\":false}}";
  }

  // A list of this many cell places, each at a different position.
  private static String places(int count) {
    var places = new StringBuilder("[");
    for (int i = 0; i < count; i++) {
      places.append(i == 0 ? "" : ",").append("{\"cell\":[").append(i).append(",0,0]}");
    }
    return places.append(']').toString();
  }
}
