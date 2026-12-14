package org.assemblyengine.sync.protocol;

import static org.assemblyengine.sync.protocol.Bodies.with;
import static org.assemblyengine.sync.protocol.Bodies.without;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.JsonValue;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Pins the 400 `invalid_members` refusal for each rule of the schemas that a model holds: a body
/// that is a valid one with a single member broken is refused, and the place of the refusal is that
/// member. The fixtures reach three of these rules; the rest are here, each beside the valid body
/// it was broken from. Those of a fidelity run pin its purpose, which transactions hold a cleanup
/// and the order of the cells that differ.
class InvalidBodiesTest {
  private static final Function<JsonValue, Parsed<?>> REQUEST = TransactionRequest::fromJson;
  private static final Function<JsonValue, Parsed<?>> STATE = TransactionState::fromJson;
  private static final Function<JsonValue, Parsed<?>> SNAPSHOT = Snapshot::fromJson;
  private static final Function<JsonValue, Parsed<?>> INFO = Info::fromJson;
  private static final Function<JsonValue, Parsed<?>> REGISTRY = Registry::fromJson;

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
            valid("registry", REGISTRY, Bodies.REGISTRY))
        .map(body ->
            dynamicTest(
                body.name(),
                () -> assertInstanceOf(Parsed.Accepted.class, body.reader().apply(body.body()))));
  }

  @TestFactory
  Stream<DynamicTest> brokenBodiesAreRefusedAtTheBrokenMember() {
    var cases = new ArrayList<Case>();
    cases.addAll(requests());
    cases.addAll(states());
    cases.addAll(snapshots());
    cases.addAll(infos());
    cases.addAll(registries());
    return cases.stream()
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

  private static Case valid(String name, Function<JsonValue, Parsed<?>> reader, String text) {
    return new Case(name, reader, Bodies.json(text), "");
  }

  /// The broken request bodies, which `RequestScanTest` also reads.
  static List<Case> requests() {
    String text = Bodies.REQUEST;
    return List.of(
        new Case("request lacks key", REQUEST, without(text, "/key"), ""),
        new Case(
            "request has a member the schema lacks", REQUEST, with(text, "/extra", "1"), "/extra"),
        // Canonical keys ascend, so `z` comes after `units`, the last member a request has.
        new Case(
            "request has a member the schema lacks after units",
            REQUEST,
            with(text, "/z", "1"),
            "/z"),
        new Case("key is a number", REQUEST, with(text, "/key", "1"), "/key"),
        new Case("key has a space", REQUEST, with(text, "/key", "\"a b\""), "/key"),
        new Case("key is empty", REQUEST, with(text, "/key", "\"\""), "/key"),
        new Case(
            "dimension has an uppercase letter",
            REQUEST,
            with(text, "/dimension", "\"Minecraft:x\""),
            "/dimension"),
        new Case(
            "dimension has no namespace",
            REQUEST,
            with(text, "/dimension", "\"overworld\""),
            "/dimension"),
        new Case(
            "not_after_tick is negative",
            REQUEST,
            with(text, "/not_after_tick", "-1"),
            "/not_after_tick"),
        new Case(
            "not_after_tick is a string",
            REQUEST,
            with(text, "/not_after_tick", "\"1\""),
            "/not_after_tick"),
        new Case(
            "purpose is plan (R-SYNC-121)",
            REQUEST,
            with(text, "/purpose", "\"plan\""),
            "/purpose"),
        new Case("purpose is a number", REQUEST, with(text, "/purpose", "1"), "/purpose"),
        new Case("units is empty", REQUEST, with(text, "/units", "[]"), "/units"),
        new Case("a unit is empty", REQUEST, with(text, "/units/0", "[]"), "/units/0"),
        new Case(
            "a position has two coordinates",
            REQUEST,
            with(text, "/units/0/0/at", "[1,2]"),
            "/units/0/0/at"),
        new Case(
            "a coordinate is a string",
            REQUEST,
            with(text, "/units/0/0/at/1", "\"64\""),
            "/units/0/0/at/1"),
        new Case("a cell lacks expect", REQUEST, without(text, "/units/0/0/expect"), "/units/0/0"),
        new Case(
            "a content has a member the schema lacks",
            REQUEST,
            with(text, WRITE + "/extra", "1"),
            WRITE + "/extra"),
        new Case(
            "a property name has an uppercase letter",
            REQUEST,
            with(text, WRITE + "/properties/Facing", "\"north\""),
            WRITE + "/properties/Facing"),
        new Case(
            "a property value has an uppercase letter",
            REQUEST,
            with(text, WRITE + "/properties/facing", "\"North\""),
            WRITE + "/properties/facing"),
        new Case(
            "a property value is a number",
            REQUEST,
            with(text, WRITE + "/properties/facing", "1"),
            WRITE + "/properties/facing"),
        new Case(
            "a payload is not whole base64 groups",
            REQUEST,
            with(text, WRITE + "/payload", "\"AAA\""),
            WRITE + "/payload"),
        new Case(
            "a payload is empty",
            REQUEST,
            with(text, WRITE + "/payload", "\"\""),
            WRITE + "/payload"),
        new Case(
            "a payload has padding in the middle",
            REQUEST,
            with(text, WRITE + "/payload", "\"AA=AAAAA\""),
            WRITE + "/payload"),
        new Case(
            "a payload has too much padding",
            REQUEST,
            with(text, WRITE + "/payload", "\"A===\""),
            WRITE + "/payload"),
        new Case(
            "a payload has a digit outside the alphabet",
            REQUEST,
            with(text, WRITE + "/payload", "\"AA-A\""),
            WRITE + "/payload"),
        new Case(
            "a mask has a member the schema lacks",
            REQUEST,
            with(text, "/masks/minecraft:dirt/extra", "1"),
            "/masks/minecraft:dirt/extra"),
        new Case("a mask lacks transition", REQUEST, without(text, MASKS + "/transition"), MASKS),
        new Case(
            "a mask repeats a property",
            REQUEST,
            with(text, MASKS + "/properties", "[\"snowy\",\"snowy\"]"),
            MASKS + "/properties/1"),
        new Case(
            "a mask property is not a name",
            REQUEST,
            with(text, MASKS + "/properties/0", "\"Snowy\""),
            MASKS + "/properties/0"),
        new Case(
            "a mask field starts with id",
            REQUEST,
            with(text, MASKS + "/fields", "[[\"id\"]]"),
            MASKS + "/fields/0/0"),
        new Case(
            "a mask field starts with x",
            REQUEST,
            with(text, MASKS + "/fields", "[[\"x\"]]"),
            MASKS + "/fields/0/0"),
        new Case(
            "a mask field has a path that is empty",
            REQUEST,
            with(text, MASKS + "/fields", "[[]]"),
            MASKS + "/fields/0"),
        new Case(
            "a mask field has an empty name",
            REQUEST,
            with(text, MASKS + "/fields", "[[\"Items\",\"\"]]"),
            MASKS + "/fields/0/1"),
        new Case(
            "a mask repeats a field",
            REQUEST,
            with(text, MASKS + "/fields", "[[\"Items\"],[\"Items\"]]"),
            MASKS + "/fields/1"),
        new Case(
            "a mask transition is not a resource location",
            REQUEST,
            with(text, MASKS + "/transition", "[\"dirt\"]"),
            MASKS + "/transition/0"),
        new Case(
            "a mask repeats a transition",
            REQUEST,
            with(text, MASKS + "/transition", "[\"minecraft:dirt\",\"minecraft:dirt\"]"),
            MASKS + "/transition/1"),
        new Case(
            "a transition has no mask to come back (R-SYNC-44)",
            REQUEST,
            without(text, "/masks/minecraft:dirt"),
            MASKS + "/transition/0"),
        new Case(
            "a transition is not listed back (R-SYNC-44)",
            REQUEST,
            with(text, "/masks/minecraft:dirt/transition", "[]"),
            MASKS + "/transition/0"),
        new Case(
            "a transition goes to a block with no mask (R-SYNC-44)",
            REQUEST,
            with(text, "/masks/minecraft:dirt/transition/0", "\"minecraft:stone\""),
            "/masks/minecraft:dirt/transition/0"),
        new Case(
            "a place with a slash in a block id is escaped (RFC 6901)",
            REQUEST,
            with(
                text,
                "/masks",
                "{\"minecraft:a/b\":{\"fields\":[],\"properties\":[],\"transition\":[\"minecraft:c\"]}}"),
            "/masks/minecraft:a~1b/transition/0"));
  }

  private static List<Case> states() {
    String failed = Bodies.FAILED;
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
            "/state"),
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
        new Case("done has skipped", STATE, with(Bodies.DONE, "/skipped", "[]"), "/skipped"),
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
            CLEANUP + "/extra"),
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
            "/skipped/1"),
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

  private static List<Case> snapshots() {
    String text = Bodies.SNAPSHOT;
    String chunk = "/chunks/0";
    return List.of(
        new Case(
            "height is not a multiple of 16", SNAPSHOT, with(text, "/height", "17"), "/height"),
        new Case("height is below 16", SNAPSHOT, with(text, "/height", "0"), "/height"),
        new Case("tick is negative", SNAPSHOT, with(text, "/tick", "-1"), "/tick"),
        new Case("chunks is empty", SNAPSHOT, with(text, "/chunks", "[]"), "/chunks"),
        new Case(
            "a chunk of the box is missing (R-SYNC-23)",
            SNAPSHOT,
            without(text, "/chunks/1"),
            "/chunks"),
        new Case(
            "chunks are not ascending (R-SYNC-23)",
            SNAPSHOT,
            with(with(text, "/chunks/0/chunk", "[1,0]"), "/chunks/1/chunk", "[0,0]"),
            chunk + "/chunk"),
        new Case(
            "a chunk repeats (R-SYNC-23)",
            SNAPSHOT,
            with(text, "/chunks/1/chunk", "[0,0]"),
            "/chunks/1/chunk"),
        new Case("box count_x is 0", SNAPSHOT, with(text, "/box/count_x", "0"), "/box/count_x"),
        new Case(
            "box count_z is over 2112",
            SNAPSHOT,
            with(text, "/box/count_z", "2113"),
            "/box/count_z"),
        new Case("box cx is out of range", SNAPSHOT, with(text, "/box/cx", "1875001"), "/box/cx"),
        new Case("an ok chunk lacks runs", SNAPSHOT, without(text, chunk + "/runs"), chunk),
        new Case("an ok chunk lacks palette", SNAPSHOT, without(text, chunk + "/palette"), chunk),
        new Case(
            "a chunk that is not ok has a palette",
            SNAPSHOT,
            with(text, "/chunks/1/palette", "[]"),
            "/chunks/1/palette"),
        new Case(
            "a chunk that is not ok has runs",
            SNAPSHOT,
            with(text, "/chunks/1/runs", "[]"),
            "/chunks/1/runs"),
        new Case(
            "a chunk status is not one the schema lists",
            SNAPSHOT,
            with(text, "/chunks/1/status", "\"lost\""),
            "/chunks/1/status"),
        new Case(
            "runs are not pairs",
            SNAPSHOT,
            with(text, chunk + "/runs", "[0,2048,1]"),
            chunk + "/runs"),
        new Case("runs are empty", SNAPSHOT, with(text, chunk + "/runs", "[]"), chunk + "/runs"),
        new Case(
            "runs cover fewer cells than the chunk (R-SYNC-54)",
            SNAPSHOT,
            with(text, chunk + "/runs/1", "2047"),
            chunk + "/runs"),
        new Case(
            "runs cover more cells than the chunk (R-SYNC-54)",
            SNAPSHOT,
            with(text, chunk + "/runs/3", "2049"),
            chunk + "/runs"),
        new Case(
            "a run counts 0 (R-SYNC-54)",
            SNAPSHOT,
            with(text, chunk + "/runs", "[0,0,1,4096]"),
            chunk + "/runs/1"),
        new Case(
            "a run names no palette entry (R-SYNC-54)",
            SNAPSHOT,
            with(text, chunk + "/runs/2", "2"),
            chunk + "/runs/2"),
        new Case(
            "a run index is negative (R-SYNC-54)",
            SNAPSHOT,
            with(text, chunk + "/runs/2", "-1"),
            chunk + "/runs/2"),
        new Case(
            "adjacent runs have one index (R-SYNC-55)",
            SNAPSHOT,
            with(text, chunk + "/runs", "[0,1024,0,1024,1,2048]"),
            chunk + "/runs/2"),
        new Case(
            "the palette holds an entry no run uses (R-SYNC-53)",
            SNAPSHOT,
            with(text, chunk + "/runs", "[0,4096]"),
            chunk + "/palette"),
        new Case(
            "the palette repeats a content (R-SYNC-53)",
            SNAPSHOT,
            with(text, chunk + "/palette/1", "{\"block\":\"minecraft:air\",\"properties\":{}}"),
            chunk + "/palette/1"),
        new Case(
            "the palette is not in first-use order (R-SYNC-53)",
            SNAPSHOT,
            with(text, chunk + "/runs", "[1,2048,0,2048]"),
            chunk + "/runs/0"),
        new Case(
            "a palette content has a bad block",
            SNAPSHOT,
            with(text, chunk + "/palette/0/block", "\"AIR\""),
            chunk + "/palette/0/block"));
  }

  private static List<Case> infos() {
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
        new Case("scratch_box is absent", INFO, without(text, "/scratch_box"), ""),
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

  private static List<Case> registries() {
    String text = Bodies.REGISTRY;
    String states = FAMILY + "/states";
    return List.of(
        new Case("game is empty", REGISTRY, with(text, "/game", "\"\""), "/game"),
        new Case("mods is empty", REGISTRY, with(text, "/mods", "{}"), "/mods"),
        new Case(
            "a mod has no version",
            REGISTRY,
            with(text, "/mods/minecraft", "\"\""),
            "/mods/minecraft"),
        new Case("blocks is empty", REGISTRY, with(text, "/blocks", "{}"), "/blocks"),
        new Case(
            "a block id is not a resource location",
            REGISTRY,
            with(text, "/blocks", "{\"Grass\":" + family() + "}"),
            "/blocks/Grass"),
        new Case(
            "a family has no mod", REGISTRY, with(text, FAMILY + "/mod", "\"\""), FAMILY + "/mod"),
        new Case(
            "traits lacks block_entity",
            REGISTRY,
            with(text, FAMILY + "/traits", "{}"),
            FAMILY + "/traits"),
        new Case(
            "block_entity is a string",
            REGISTRY,
            with(text, FAMILY + "/traits/block_entity", "\"no\""),
            FAMILY + "/traits/block_entity"),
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
            PARTNER + "/1/when"),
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
        new Case(
            "sturdy rules are out of product order (R-SYNC-223)",
            REGISTRY,
            with(
                text,
                STURDY,
                "[{\"faces\":[\"down\"],\"when\":{\"type\":\"bottom\"}},"
                    + "{\"faces\":[\"up\"],\"when\":{\"type\":\"top\"}}]"),
            STURDY + "/1/when"),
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
