package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.StringJoiner;
import org.assemblyengine.build.NestedBuild;
import org.assemblyengine.build.reference.ReferenceJson;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Copies the real sync protocol contract and fixtures into a throwaway repository, breaks them in
/// each way `syncProtocolFixtures` enforces, and checks that the build names each break, while the
/// unbroken copy passes. Every finding the task can raise is provoked by at least one break here.
class SyncProtocolFixturesGateTest {
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();
  private static final String CONTRACT = "contracts/sync-protocol.openapi.yaml";
  private static final String FIXTURES = "engine/conformance/fixtures/sync-protocol/";
  private static final String SNAPSHOT =
      "GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=4&count_z=1";

  @TempDir Path temp;
  private FixtureFiles fixtureFiles;

  @BeforeEach
  void setUpFixtureFiles() {
    fixtureFiles = new FixtureFiles(REPOSITORY, temp);
  }

  @Test
  void theRepositoryFixturesPass() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    BuildResult result = build.succeeds("syncProtocolFixtures");

    assertEquals(TaskOutcome.SUCCESS, result.task(":syncProtocolFixtures").getOutcome());
  }

  @Test
  void savedRecordPrecedenceInputsAndAnswersAreChecked() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    replace(
        FIXTURES + "region-storage.json",
        "\"expected_status\":\"ok\",\"held\":false,\"neighbors_full\":true,\"region_bytes\":8192,\"storage_reads\":1",
        "\"expected_status\":\"unreadable\",\"held\":false,\"neighbors_full\":true,\"region_bytes\":8192,\"storage_reads\":0");

    String output = build.fails("syncProtocolFixtures").getOutput();

    assertFindingsInOrder(
        output,
        FIXTURES + "region-storage.json",
        "snapshot-queued-full computes ok, not unreadable",
        "snapshot-queued-full must make 1 storage lookup(s), not 0");
  }

  @Test
  void neighborScenarioCannotOverrideShortHeaderOrOmitTargetLookup() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    String neighbor =
        "\"neighbors_full\":false,\"region_bytes\":8192,\"storage_reads\":2,\"storage_record\":\"full\",\"table_entry\":\"00000001\"";
    replace(
        FIXTURES + "region-storage.json",
        neighbor,
        "\"neighbors_full\":false,\"region_bytes\":1,\"storage_reads\":0,\"storage_record\":\"full\",\"table_entry\":\"00000001\"");

    String shortHeader = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(
        shortHeader.contains("snapshot-queued-below-full-neighbor computes unreadable, not unsafe"),
        shortHeader);

    replace(
        FIXTURES + "region-storage.json",
        "\"neighbors_full\":false,\"region_bytes\":1,\"storage_reads\":0,\"storage_record\":\"full\",\"table_entry\":\"00000001\"",
        "\"neighbors_full\":false,\"region_bytes\":8192,\"storage_reads\":1,\"storage_record\":\"full\",\"table_entry\":\"00000001\"");

    String missingTarget = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(
        missingTarget.contains(
            "snapshot-queued-below-full-neighbor must make 2 storage lookup(s), not 1"),
        missingTarget);
  }

  @Test
  void zeroEntryDoesNotOverrideQueuedRecord() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    replace(
        FIXTURES + "region-storage.json",
        "\"case\":\"snapshot-zero-entry-queued-record\",\"expected_status\":\"unsafe\"",
        "\"case\":\"snapshot-zero-entry-queued-record\",\"expected_status\":\"ungenerated\"");

    String output = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(
        output.contains("snapshot-zero-entry-queued-record computes unsafe, not ungenerated"),
        output);
  }

  @Test
  void everyBreakOfTheLayoutAndTheIndexIsReported() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    remove(FIXTURES + "state-stopped");
    build.write(temp.resolve(FIXTURES + "unlisted/response.json"), "{}");
    build.write(temp.resolve(FIXTURES + "notes.txt"), "notes");
    build.write(temp.resolve(FIXTURES + "transaction-fault/notes.txt"), "notes");
    build.write(temp.resolve(FIXTURES + "state-unauthorized/request.json"), "{}");
    remove(FIXTURES + "snapshot-fault/response.json");

    replace(
        FIXTURES + "README.md",
        "| `info-fault` | `GET /v1/info` |",
        "| `info-fault` | `GET /v1/infos` |");
    replace(
        FIXTURES + "README.md",
        "| `info-unauthorized` | `GET /v1/info` |",
        "| `info-unauthorized` | GET /v1/info |");
    replace(FIXTURES + "README.md", "`R-SYNC-48` | An id", "`R-SYNC-999` | An id");
    replace(
        FIXTURES + "README.md",
        "| `registry-unauthorized` | `GET /v1/registry` | 401 |",
        "| `registry-unauthorized` | `GET /v1/registry` | 4O1 |");
    replace(
        FIXTURES + "README.md",
        "| `registry-fault` | `GET /v1/registry` | 500 | `R-SYNC-12` |",
        "| `registry-fault` | `GET /v1/registry` | 500 |  |");
    replace(FIXTURES + "README.md", "| `state-fault` |", "| state-fault |");
    replace(
        FIXTURES + "README.md",
        "`state-fault-lookup` | `GET /v1/transactions/tx-4a4bf1e5308ef99696a19f3addd552f1da0bd339fad42d9414b7973caac05ede` | 500",
        "`state-fault-lookup` | `GET /v1/transactions/tx-4a4bf1e5308ef99696a19f3addd552f1da0bd339fad42d9414b7973caac05ede` | 503");
    append(
        FIXTURES + "README.md",
        "| `transaction-fault` | `POST /v1/transactions` | 500 | `R-SYNC-12` | Again |\n");

    String output = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(output.contains("`state-stopped` is listed but has no directory"), output);
    assertTrue(output.contains("no case answers with the FailureCode `stopped`"), output);
    assertTrue(
        output.contains(FIXTURES + "unlisted:0: has no row under `## Cases` in README.md"), output);
    assertTrue(
        output.contains(FIXTURES + "notes.txt:0: is not part of the fixture layout"), output);
    assertTrue(
        output.contains(FIXTURES + "transaction-fault/notes.txt:0: is not a file a case holds"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "state-unauthorized/request.json:0: GET /v1/transactions/{id} takes no body"),
        output);
    assertTrue(output.contains(FIXTURES + "snapshot-fault:0: has no response.json"), output);

    assertTrue(output.contains("`GET /v1/infos` is not an operation of " + CONTRACT), output);
    assertTrue(
        output.contains(
            "the request must be one code span of a method and a path, not GET /v1/info"),
        output);
    assertTrue(output.contains("no case answers GET /v1/info with 500"), output);
    assertTrue(
        output.contains("`R-SYNC-999` is not a requirement id that " + CONTRACT + " defines"),
        output);
    assertTrue(output.contains("the status must be a three-digit HTTP status, not 4O1"), output);

    assertTrue(output.contains("a case must cite at least one requirement"), output);
    assertTrue(output.contains("the case must be one code span, not state-fault"), output);
    assertTrue(output.contains("GET /v1/transactions/{id} has no 503 response"), output);
    assertTrue(output.contains("`transaction-fault` is listed twice"), output);
  }

  @Test
  void everyBreakOfAnAnswerIsReported() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    replace(FIXTURES + "info/response.json", "\"random_tick_speed\":3", "\"random_tick_speed\":-1");
    replace(FIXTURES + "registry-fault/response.json", "\"places\":[]", "\"places\": []");
    replace(FIXTURES + "transaction-accepted/response.json", "\"cells\":3", "\"cells\":2");
    replace(FIXTURES + "state-done/response.json", "tx-16ab", "tx-26ab");
    replace(FIXTURES + "snapshot/response.json", "3,81919", "3,81918");
    replace(
        FIXTURES + "state-chunk-unavailable/response.json",
        "[[11,64,10],[10,65,10]]",
        "[[10,65,10],[11,64,10]]");
    replace(
        FIXTURES + "transaction-protected/response.json",
        "{\"cell\":[11,64,10]}",
        "{\"cell\":[12,64,10]}");

    replace(FIXTURES + "transaction-invalid-key/request.json", "site a:", "site-a:");
    append(FIXTURES + "transaction-active/request.json", "\n");
    remove(FIXTURES + "transaction-expired/request.json");
    replace(
        FIXTURES + "transaction-unknown-dimension/request.json",
        "\"minecraft:dirt\":{",
        "\"minecraft:dirt_path\":{");
    // An answer its schema refuses is reported as such, and its places are not read.
    replace(
        FIXTURES + "transaction-missing-member/response.json",
        "{\"member\":\"/units/0/0\"}",
        "{\"member\":0}");

    String output = build.fails("syncProtocolFixtures").getOutput();
    assertResponseErrors(output);
    assertRequestErrors(output);
  }

  private static void assertResponseErrors(String output) {
    assertTrue(
        output.contains(
            FIXTURES
                + "info/response.json:0: /settings/random_tick_speed: must have a minimum value of 0"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "info:0: describes the server every case is answered by, so it needs a valid response.json"),
        output);
    assertTrue(
        output.contains(FIXTURES + "registry-fault/response.json:0: is not canonical JSON"),
        output);
    assertTrue(
        output.contains(FIXTURES + "transaction-accepted/response.json:0: `cells` must be 3"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "state-done/response.json:0: the id of the key `site-a:apply:0012` is tx-16ab"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot/response.json:0: /chunks/0/runs cover 98303 cells, not the chunk's 98304"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "state-chunk-unavailable/response.json:0: /skipped/1 is not after the one before it"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "transaction-protected/response.json:0: /places/1 names a cell the request does not write"),
        output);
  }

  private static void assertRequestErrors(String output) {
    assertTrue(
        output.contains(
            FIXTURES
                + "transaction-invalid-key:0: the request is canonical and valid, so it is not answered 400"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "transaction-active:0: the request body is not canonical JSON, so the answer is 400 `invalid_json`"),
        output);
    assertTrue(output.contains(FIXTURES + "transaction-expired:0: has no request.json"), output);
    assertTrue(
        output.contains(
            FIXTURES
                + "transaction-missing-member/response.json:0: /places/0/member: integer found, string expected"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "transaction-unknown-dimension:0: the request is invalid, so the answer is 400 `invalid_members` (`R-SYNC-7`): the mask of `minecraft:dirt_path`"),
        output);
  }

  @Test
  void whatTheGateCannotRankOrDoesNotCheckPasses() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);
    // A 401 is refused whatever its body holds, and units of the wrong shape name no position.
    replace(FIXTURES + "transaction-unauthorized/request.json", "\"units\":", "\"units\":{\"a\":");
    append(FIXTURES + "transaction-unauthorized/request.json", "}");
    addCase("invalid-units", "transaction-invalid-key", "POST /v1/transactions", "400");
    replace(FIXTURES + "invalid-units/request.json", "\"units\":", "\"units\":{\"a\":");
    append(FIXTURES + "invalid-units/request.json", "}");
    // The cells and chunks of a refusal to an operation that takes no body are not checked.
    replace(FIXTURES + "snapshot-fault/response.json", "{\"chunk\":[0,0]}", "{\"cell\":[3,70,5]}");
    // With places unlisted, an object that lacks a member may be among them.
    addCase("missing-past-the-list", "transaction-missing-member", "POST /v1/transactions", "400");
    var cells = new StringJoiner(",");
    var places = new StringJoiner(",");
    for (int i = 0; i < 65; i++) {
      cells.add(
          "{\"at\":[" + i + ",64,10],\"write\":{\"block\":\"minecraft:stone\",\"properties\":{}}}");
    }
    for (int i = 0; i < 64; i++) {
      places.add("{\"member\":\"/units/0/" + i + "\"}");
    }

    String request = read(FIXTURES + "transaction-missing-member/request.json");
    write(
        FIXTURES + "missing-past-the-list/request.json",
        request.substring(0, request.indexOf("\"units\":")) + "\"units\":[[" + cells + "]]}");
    replace(
        FIXTURES + "missing-past-the-list/response.json",
        "[{\"member\":\"/units/0/0\"}],\"unlisted\":0",
        "[" + places + "],\"unlisted\":1");
    // Neighbor chunks ascending by cz first, so a higher cx may come first when its cz is lower.
    replace(
        FIXTURES + "state-neighbor-unavailable/response.json",
        "\"places\":[{\"chunk\":[1,0]}]",
        "\"places\":[{\"chunk\":[0,0]},{\"chunk\":[5,0]},{\"chunk\":[-3,1]}]");

    BuildResult result = build.succeeds("syncProtocolFixtures");

    assertEquals(TaskOutcome.SUCCESS, result.task(":syncProtocolFixtures").getOutcome());
  }

  @Test
  void a401ForARequestWithAMissingMemberIsNotHeldToNameIt() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);
    // The key is checked first, so a 401 request that lacks a member is refused for its key and
    // names no place, as the refusal of a request that holds every member does.
    write(
        FIXTURES + "transaction-unauthorized/request.json",
        read(FIXTURES + "transaction-missing-member/request.json"));

    BuildResult result = build.succeeds("syncProtocolFixtures");

    assertEquals(TaskOutcome.SUCCESS, result.task(":syncProtocolFixtures").getOutcome());
  }

  @Test
  void anObjectUnderAKeyWithASlashIsNamedByTheEscapedPointer() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);
    addCase("missing-under-slash", "transaction-missing-member", "POST /v1/transactions", "400");
    // A mask with no `transition`, under a block id that holds a slash, which a pointer writes as
    // ~1.
    replace(
        FIXTURES + "missing-under-slash/request.json",
        "\"transition\":[\"minecraft:dirt\"]}},\"not_after_tick\"",
        "\"transition\":[\"minecraft:dirt\"]},\"mod:a/b\":{\"fields\":[],\"properties\":[]}},\"not_after_tick\"");
    replace(
        FIXTURES + "missing-under-slash/response.json",
        "[{\"member\":\"/units/0/0\"}]",
        "[{\"member\":\"/masks/mod:a~1b\"},{\"member\":\"/units/0/0\"}]");

    BuildResult result = build.succeeds("syncProtocolFixtures");

    assertEquals(TaskOutcome.SUCCESS, result.task(":syncProtocolFixtures").getOutcome());
  }

  @Test
  void aMaskThatPredictsAPropertyItKeepsMakesTheRequestInvalid() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);
    replace(
        FIXTURES + "transaction-accepted/request.json",
        "\"properties\":[\"snowy\"]",
        "\"predicted\":[\"snowy\"],\"properties\":[\"snowy\"]");

    BuildResult result = build.fails("syncProtocolFixtures");

    assertTrue(
        result
            .getOutput()
            .contains(
                "the mask of `minecraft:grass_block` names `snowy` under both `properties` and `predicted`"),
        result::getOutput);
  }

  @Test
  void everyBreakOfARequestLineIsReported() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    replace(
        FIXTURES + "README.md", "count_x=4&count_z=1` | 200", "count_x=4&count_z=1&flag` | 200");
    replace(
        FIXTURES + "README.md", "dimension=example:moon&cx=0", "dimension=example:moon&cx=0&cx=0");
    replace(FIXTURES + "README.md", "count_x=1&count_z=1` | 500", "count_x=1` | 500");
    replace(FIXTURES + "README.md", "count_x=48&count_z=45", "count_x=4a8&count_z=45");
    addCase("snapshot-zero", "snapshot-fault", SNAPSHOT.replace("count_x=4", "count_x=0"), "500");
    addCase("registry-extra", "registry-fault", "GET /v1/registry?x=1", "500");

    String output = build.fails("syncProtocolFixtures").getOutput();

    String invalid =
        ":0: the request is invalid, so the answer is 400 `invalid_members` (`R-SYNC-7`): ";
    assertTrue(
        output.contains(FIXTURES + "snapshot" + invalid + "the parameter `flag` has no value"),
        output);
    assertTrue(
        output.contains(
            FIXTURES + "snapshot-unknown-dimension" + invalid + "the parameter `cx` is repeated"),
        output);
    assertTrue(
        output.contains(
            FIXTURES + "snapshot-fault" + invalid + "the parameter `count_z` is missing"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-too-many-chunks"
                + invalid
                + "the parameter `count_x` is not an integer"),
        output);
    assertTrue(
        output.contains(FIXTURES + "snapshot-zero" + invalid + "the parameter `count_x`: "),
        output);
    assertTrue(
        output.contains(
            FIXTURES + "registry-extra" + invalid + "`x` is not a parameter of GET /v1/registry"),
        output);
  }

  @Test
  void transactionStateRulesOutsideTheSchemasAreCheckedInOrder() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    replace(
        FIXTURES + "README.md",
        "`state-running` | `GET /v1/transactions/tx-4a4b",
        "`state-running` | `GET /v1/transactions/tx-5a4b");
    replace(FIXTURES + "state-running/response.json", "\"written\":2", "\"written\":4");
    replace(
        FIXTURES + "transaction-accepted/response.json",
        "\"key\":\"site-a:apply:0001\",\"request\":\"sha256:78e0",
        "\"key\":\"site-a:apply:0003\",\"request\":\"sha256:88e0");
    replace(
        FIXTURES + "transaction-accepted/response.json",
        "\"state\":\"queued\",\"written\":0",
        "\"state\":\"queued\",\"written\":1");
    replace(
        FIXTURES + "state-done/response.json",
        "\"request\":\"sha256:035a27bbad224f414ca1e54efc58a057ccf863cd15c522da2628cde98ced9434\",",
        "");

    String output = build.fails("syncProtocolFixtures").getOutput();

    assertFindingsInOrder(
        output,
        FIXTURES + "state-running/response.json",
        "the id is not the one the request names",
        "`written` exceeds `cells`");
    assertFindingsInOrder(
        output,
        FIXTURES + "transaction-accepted/response.json",
        "`request` must be sha256:78e0e05956d7e649cac12d9da080de8f6942d03937ab62d95d2b662d9d15c2e2, the fingerprint of the request's body (`R-SYNC-86`)",
        "the id of the key `site-a:apply:0003` is ",
        "the key is not the request's key",
        "an accepted transaction is queued with nothing written");
    assertTrue(
        output.contains(
            FIXTURES
                + "state-done/response.json:0: a transaction state must hold `request` (`R-SYNC-86`)"),
        output);
  }

  @Test
  void snapshotRulesOutsideTheSchemasAreChecked() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    addCase(
        "snapshot-dimension",
        "snapshot",
        SNAPSHOT.replace("minecraft:overworld", "minecraft:the_end"),
        "200");
    addCase("snapshot-box", "snapshot", SNAPSHOT.replace("cx=0", "cx=1"), "200");
    addCase("snapshot-count", "snapshot", SNAPSHOT.replace("count_x=4", "count_x=3"), "200");
    addCase(
        "snapshot-big",
        "snapshot",
        SNAPSHOT.replace("count_x=4&count_z=1", "count_x=48&count_z=45"),
        "200");
    addCase(
        "snapshot-few-chunks",
        "snapshot-too-many-chunks",
        SNAPSHOT.replace("count_x=4", "count_x=1"),
        "422");
    addCase("snapshot-position", "snapshot", SNAPSHOT, "200");
    replace(FIXTURES + "snapshot-position/response.json", "{\"chunk\":[1,0]", "{\"chunk\":[5,0]");

    addCase("snapshot-pairs", "snapshot", SNAPSHOT, "200");
    replace(FIXTURES + "snapshot-pairs/response.json", "3,81919]", "3,81919,3]");
    addCase("snapshot-index", "snapshot", SNAPSHOT, "200");
    replace(FIXTURES + "snapshot-index/response.json", "3,81919]", "4,81919]");
    addCase("snapshot-first-use", "snapshot", SNAPSHOT, "200");
    replace(FIXTURES + "snapshot-first-use/response.json", "1,16128,2,1,", "2,1,1,16128,");
    addCase("snapshot-count-zero", "snapshot", SNAPSHOT, "200");
    replace(FIXTURES + "snapshot-count-zero/response.json", "2,1,3", "2,0,3");

    addCase("snapshot-repeat", "snapshot", SNAPSHOT, "200");
    replace(FIXTURES + "snapshot-repeat/response.json", "[0,256,1", "[0,128,0,128,1");
    addCase("snapshot-unused", "snapshot", SNAPSHOT, "200");
    replace(
        FIXTURES + "snapshot-unused/response.json",
        "{\"block\":\"minecraft:air\",\"properties\":{}}]",
        "{\"block\":\"minecraft:air\",\"properties\":{}},{\"block\":\"minecraft:dirt\",\"properties\":{}}]");

    addCase("snapshot-repeated-entry", "snapshot", SNAPSHOT, "200");
    replace(
        FIXTURES + "snapshot-repeated-entry/response.json",
        "{\"block\":\"minecraft:air\",\"properties\":{}}",
        "{\"block\":\"minecraft:stone\",\"properties\":{}}");

    String output = build.fails("syncProtocolFixtures").getOutput();
    assertSnapshotCoverageErrors(output);
    assertSnapshotEncodingErrors(output);
  }

  private static void assertSnapshotCoverageErrors(String output) {
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-dimension/response.json:0: the dimension is not the one the request reads"),
        output);
    assertTrue(
        output.contains(FIXTURES + "snapshot-box/response.json:0: `box.cx` is not the request's 1"),
        output);
    assertTrue(
        output.contains(
            FIXTURES + "snapshot-count/response.json:0: the box has 3 chunks, not 4 (`R-SYNC-23`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-big/response.json:0: the box has 2160 chunks, so it is answered `too_many_chunks` exactly when"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-few-chunks/response.json:0: the box has 1 chunks, so it is answered `too_many_chunks` exactly when"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-position/response.json:0: /chunks/1 is not chunk [1,0] (`R-SYNC-23`)"),
        output);
  }

  private static void assertSnapshotEncodingErrors(String output) {
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-pairs/response.json:0: /chunks/0/runs is not pairs of an index and a count"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-index/response.json:0: /chunks/0/runs/6 is not an index of the palette"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-first-use/response.json:0: /chunks/0/runs/2 uses a palette entry before an earlier one"),
        output);
    assertTrue(
        output.contains(
            FIXTURES + "snapshot-count-zero/response.json:0: /chunks/0/runs/5 is a count below 1"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-repeat/response.json:0: /chunks/0/runs/2 repeats the index of the run before it"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-unused/response.json:0: /chunks/0/palette lists a content no run uses"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-repeated-entry/response.json:0: /chunks/0/palette/3 repeats /chunks/0/palette/1 (`R-SYNC-53`)"),
        output);
  }

  @Test
  void serverDescriptionRulesOutsideTheSchemasAreChecked() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    replace(
        FIXTURES + "info/response.json",
        "\"id\":\"minecraft:the_end\"",
        "\"id\":\"minecraft:zz_end\"");
    replace(FIXTURES + "info/response.json", "[[0,0],[1,0],[0,1]]", "[[1,0],[0,0],[0,1]]");
    replace(
        FIXTURES + "registry/response.json",
        "\"minecraft:stone\":{\"mod\":\"minecraft\",\"states\":{\"default\":{}",
        "\"minecraft:stone\":{\"mod\":\"minecraft\",\"states\":{\"default\":{\"x\":\"y\"}");
    replace(
        FIXTURES + "registry/response.json",
        "\"default\":{\"facing\":\"north\"",
        "\"default\":{\"facing\":\"up\"");

    addInvalidSupportRules();
    addInvalidPartnerRules();
    addInvalidSturdyRules();

    String output = build.fails("syncProtocolFixtures").getOutput();
    assertServerDescriptionErrors(output);
    assertSupportRuleErrors(output);
    assertPartnerRuleErrors(output);
    assertSturdyRuleErrors(output);
  }

  private void addInvalidSupportRules() {
    String lantern =
        "[{\"direction\":\"up\",\"when\":{\"hanging\":\"true\"}},{\"direction\":\"down\",\"when\":{\"hanging\":\"false\"}}]";
    addCase("support-properties", "registry-support", "GET /v1/registry", "200");
    replace(
        FIXTURES + "support-properties/response.json",
        lantern,
        lantern.replace("{\"hanging\":\"false\"}", "{\"waterlogged\":\"false\"}"));
    addCase("support-value", "registry-support", "GET /v1/registry", "200");
    replace(
        FIXTURES + "support-value/response.json",
        lantern,
        lantern.replace("\"true\"", "\"maybe\""));

    addCase("support-order", "registry-support", "GET /v1/registry", "200");
    replace(
        FIXTURES + "support-order/response.json",
        lantern,
        "[{\"direction\":\"down\",\"when\":{\"hanging\":\"false\"}},{\"direction\":\"up\",\"when\":{\"hanging\":\"true\"}}]");
    addCase("support-needless", "registry-support", "GET /v1/registry", "200");
    replace(
        FIXTURES + "support-needless/response.json",
        lantern,
        lantern.replace("\"up\"", "\"down\""));
  }

  private void addInvalidPartnerRules() {
    String tallGrass =
        "\"minecraft:tall_grass\":{\"mod\":\"minecraft\",\"states\":{\"default\":{\"half\":\"lower\"},\"properties\":{\"half\":[\"upper\",\"lower\"]}},\"traits\":{\"block_entity\":false,";
    String halves =
        "\"partner\":[{\"direction\":\"down\",\"when\":{\"half\":\"upper\"}},{\"direction\":\"up\",\"when\":{\"half\":\"lower\"}}]";
    addCase("partner-value", "registry-partner", "GET /v1/registry", "200");
    replace(
        FIXTURES + "partner-value/response.json",
        tallGrass + halves,
        tallGrass + halves.replace("\"lower\"}", "\"middle\"}"));
    addCase("partner-order", "registry-partner", "GET /v1/registry", "200");
    replace(
        FIXTURES + "partner-order/response.json",
        tallGrass + halves,
        tallGrass
            + "\"partner\":[{\"direction\":\"up\",\"when\":{\"half\":\"lower\"}},{\"direction\":\"down\",\"when\":{\"half\":\"upper\"}}]");
  }

  private void addInvalidSturdyRules() {
    String top = "{\"faces\":[\"up\"],\"when\":{\"type\":\"top\"}}";
    String bottom = "{\"faces\":[\"down\"],\"when\":{\"type\":\"bottom\"}}";
    String sixFaces = "[\"down\",\"up\",\"north\",\"south\",\"west\",\"east\"]";
    String doubled = "{\"faces\":" + sixFaces + ",\"when\":{\"type\":\"double\"}}";

    addCase("sturdy-properties", "registry-sturdy", "GET /v1/registry", "200");
    replace(
        FIXTURES + "sturdy-properties/response.json",
        bottom,
        bottom.replace("{\"type\":\"bottom\"}", "{\"waterlogged\":\"false\"}"));

    addCase("sturdy-value", "registry-sturdy", "GET /v1/registry", "200");
    replace(FIXTURES + "sturdy-value/response.json", top, top.replace("\"top\"", "\"maybe\""));

    addCase("sturdy-order", "registry-sturdy", "GET /v1/registry", "200");
    replace(FIXTURES + "sturdy-order/response.json", top + "," + bottom, bottom + "," + top);

    addCase("sturdy-faces", "registry-sturdy", "GET /v1/registry", "200");
    replace(
        FIXTURES + "sturdy-faces/response.json",
        doubled,
        doubled.replace(sixFaces, "[\"up\",\"down\",\"north\",\"south\",\"west\",\"east\"]"));

    addCase("sturdy-needless", "registry-sturdy", "GET /v1/registry", "200");
    replace(FIXTURES + "sturdy-needless/response.json", top, top.replace("\"up\"", "\"down\""));
    replace(
        FIXTURES + "sturdy-needless/response.json",
        doubled,
        doubled.replace(sixFaces, "[\"down\"]"));
  }

  private static void assertServerDescriptionErrors(String output) {
    assertTrue(
        output.contains(
            FIXTURES + "info/response.json:0: /dimensions/2 is not after the one before it by id"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "info/response.json:0: the forceloaded chunks of `minecraft:overworld` are not ascending"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "registry/response.json:0: the default of `minecraft:stone` does not name exactly its properties"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "registry/response.json:0: the default `facing` of `minecraft:chest` is not one of its values"),
        output);
  }

  private static void assertSupportRuleErrors(String output) {
    String rules = "/response.json:0: /blocks/minecraft:lantern/traits/support/";
    assertTrue(
        output.contains(
            FIXTURES
                + "support-properties"
                + rules
                + "1 does not name the properties the first rule names (`R-SYNC-95`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "support-value"
                + rules
                + "0 gives `hanging` a value that is not one of the block's (`R-SYNC-95`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "support-order"
                + rules
                + "1 is not after the rule before it in product order (`R-SYNC-96`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "support-needless/response.json:0: the support of `minecraft:lantern` names `hanging`, which changes no state's support (`R-SYNC-95`)"),
        output);
  }

  private static void assertPartnerRuleErrors(String output) {
    String partner = "/response.json:0: /blocks/minecraft:tall_grass/traits/partner/";
    assertTrue(
        output.contains(
            FIXTURES
                + "partner-value"
                + partner
                + "1 gives `half` a value that is not one of the block's (`R-SYNC-135`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "partner-order"
                + partner
                + "1 is not after the rule before it in product order (`R-SYNC-136`)"),
        output);
  }

  private static void assertSturdyRuleErrors(String output) {
    String sturdy = "/response.json:0: /blocks/minecraft:oak_slab/traits/sturdy/";
    assertTrue(
        output.contains(
            FIXTURES
                + "sturdy-properties"
                + sturdy
                + "1 does not name the properties the first rule names (`R-SYNC-222`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "sturdy-value"
                + sturdy
                + "0 gives `type` a value that is not one of the block's (`R-SYNC-222`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "sturdy-order"
                + sturdy
                + "1 is not after the rule before it in product order (`R-SYNC-223`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "sturdy-faces"
                + sturdy
                + "2 lists its faces out of the order down, up, north, south, west, east (`R-SYNC-221`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "sturdy-needless/response.json:0: the sturdy of `minecraft:oak_slab` names `type`, which changes no state's sturdy (`R-SYNC-222`)"),
        output);
  }

  @Test
  void refusalPlacesAndMessagesAreChecked() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    replace(
        FIXTURES + "transaction-key-used/response.json",
        "{\"member\":\"/key\"}",
        "{\"member\":\"/keys\"}");
    replace(
        FIXTURES + "transaction-protected/response.json",
        "[{\"cell\":[10,64,10]},{\"cell\":[11,64,10]}]",
        "[{\"cell\":[11,64,10]},{\"cell\":[10,64,10]}]");
    replace(FIXTURES + "state-unknown/response.json", "\"unlisted\":0", "\"unlisted\":3");
    replace(
        FIXTURES + "transaction-invalid-cells/response.json",
        "A cell is outside",
        "Cell 400 is outside");
    replace(FIXTURES + "transaction-active/response.json", "is running.", "is running at 5, 6.");

    // Only places the request can rank affect ordering. A chunk shares its first cell's rank.
    addCase("mixed-place-order", "transaction-protected", "POST /v1/transactions", "422");
    String mixedResponse = FIXTURES + "mixed-place-order/response.json";
    replace(
        mixedResponse,
        "[{\"cell\":[10,64,10]},{\"cell\":[11,64,10]}]",
        "[{\"cell\":[11,64,10]},{\"chunk\":[5,5]},{\"chunk\":[0,0]},{\"cell\":[10,64,10]},{\"member\":\"/key\"}]");

    String output = build.fails("syncProtocolFixtures").getOutput();

    assertFindingsInOrder(
        output,
        mixedResponse,
        "/places/2 comes before a place the request names after it (`R-SYNC-11`)",
        "/places/4 comes before a place the request names after it (`R-SYNC-11`)");
    assertFalse(output.contains(mixedResponse + ":0: /places/1"), output);
    assertFalse(output.contains(mixedResponse + ":0: /places/3"), output);
    assertTrue(
        output.contains(
            FIXTURES
                + "transaction-key-used/response.json:0: /places/0 names a member the request does not have"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "transaction-protected/response.json:0: /places/1 comes before a place the request names after it (`R-SYNC-11`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "state-unknown/response.json:0: /unlisted is 3 though fewer than 64 places are listed (`R-SYNC-11`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "transaction-invalid-cells/response.json:0: /message holds 400, a coordinate of a place it lists (`R-SYNC-10`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES + "transaction-active/response.json:0: /message holds a run of numbers"),
        output);
  }

  @Test
  void everyBreakOfACellRuleIsReported() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    replace(FIXTURES + "transaction-invalid-cells/request.json", "[10,400,10]", "[10,100,10]");
    replace(FIXTURES + "transaction-invalid-cells/response.json", "[10,400,10]", "[10,100,10]");

    String accepted = "POST /v1/transactions";
    addCase("accepted-twice", "transaction-accepted", accepted, "202");
    replace(FIXTURES + "accepted-twice/request.json", "[11,64,10]", "[10,64,10]");
    addCase("accepted-high", "transaction-accepted", accepted, "202");
    replace(FIXTURES + "accepted-high/request.json", "[10,65,10]", "[10,320,10]");
    addCase("accepted-low", "transaction-accepted", accepted, "202");
    replace(FIXTURES + "accepted-low/request.json", "[10,65,10]", "[10,-65,10]");
    // Chunk 1,875,001 in x and chunk -1,875,001 in z, each one past the range of `ChunkCoordinate`.
    // z -30000001 is the chunk's column nearest 0, which division toward zero would put in range.
    addCase("accepted-far-x", "transaction-accepted", accepted, "202");
    replace(FIXTURES + "accepted-far-x/request.json", "[10,65,10]", "[30000016,65,10]");
    addCase("accepted-far-z", "transaction-accepted", accepted, "202");
    replace(FIXTURES + "accepted-far-z/request.json", "[10,65,10]", "[10,65,-30000001]");
    // A cell in the last chunk of the range each way, which is inside it.
    addCase("refused-edge", "transaction-invalid-cells", "POST /v1/transactions", "422");
    replace(FIXTURES + "refused-edge/request.json", "[10,400,10]", "[30000015,65,-30000000]");
    replace(FIXTURES + "refused-edge/response.json", "[10,400,10]", "[30000015,65,-30000000]");

    addCase("accepted-block", "transaction-accepted", accepted, "202");
    replace(
        FIXTURES + "accepted-block/request.json",
        "\"write\":{\"block\":\"minecraft:stone\"",
        "\"write\":{\"block\":\"minecraft:granite\"");
    addCase("accepted-properties", "transaction-accepted", accepted, "202");
    replace(
        FIXTURES + "accepted-properties/request.json",
        "\"properties\":{\"snowy\":\"false\"}",
        "\"properties\":{}");
    addCase("accepted-value", "transaction-accepted", accepted, "202");
    replace(FIXTURES + "accepted-value/request.json", "\"snowy\":\"false\"", "\"snowy\":\"maybe\"");

    addCase("accepted-payload", "transaction-accepted", accepted, "202");
    replace(
        FIXTURES + "accepted-payload/request.json",
        "\"payload\":\"CgAACQAFSXRlbXMAAAAAAAA=\",",
        "");

    String output = build.fails("syncProtocolFixtures").getOutput();
    assertCellLocationErrors(output);
    assertCellContentErrors(output);
  }

  private static void assertCellLocationErrors(String output) {
    String valid = "transaction-invalid-cells/response.json:0: ";
    assertTrue(
        output.contains(
            FIXTURES
                + valid
                + "every cell of the request is valid, so it is not answered `invalid_cells` (`R-SYNC-39`)"),
        output);
    assertTrue(
        output.contains(FIXTURES + valid + "/places/0 names a cell that is valid (`R-SYNC-39`)"),
        output);

    String but = "/response.json:0: the request is accepted, but its cell ";
    assertTrue(
        output.contains(
            FIXTURES + "accepted-twice" + but + "[10,64,10] appears twice (`R-SYNC-39`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES + "accepted-high" + but + "[10,320,10] is outside the dimension's height"),
        output);
    assertTrue(
        output.contains(
            FIXTURES + "accepted-low" + but + "[10,-65,10] is outside the dimension's height"),
        output);
    String far = " lies in a chunk outside the range of `ChunkCoordinate` (`R-SYNC-39`)";
    assertTrue(
        output.contains(FIXTURES + "accepted-far-x" + but + "[30000016,65,10]" + far), output);
    assertTrue(
        output.contains(FIXTURES + "accepted-far-z" + but + "[10,65,-30000001]" + far), output);

    assertTrue(
        output.contains(
            FIXTURES
                + "refused-edge/response.json:0: every cell of the request is valid, so it is not answered `invalid_cells` (`R-SYNC-39`)"),
        output);
  }

  private static void assertCellContentErrors(String output) {
    String but = "/response.json:0: the request is accepted, but its cell ";
    assertTrue(
        output.contains(
            FIXTURES
                + "accepted-block"
                + but
                + "[10,64,10] has a `write` that names a block the registry does not have"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "accepted-properties"
                + but
                + "[10,64,10] has a `expect` that does not name exactly its block's properties"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "accepted-value"
                + but
                + "[10,64,10] has a `expect` that gives `snowy` a value the registry does not list"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "accepted-payload"
                + but
                + "[10,65,10] has a `write` that has a payload where its block has no block entity"),
        output);
  }

  @Test
  void everyBreakOfTheUnitChunkLimitIsReported() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);
    String post = "POST /v1/transactions";
    // A refusal that names the unit of one chunk instead of the unit of 1,025.
    addCase("wide-other-unit", "transaction-too-many-chunks", post, "422");
    replace(FIXTURES + "wide-other-unit/response.json", "\"/units/1\"", "\"/units/0\"");
    // A refusal that names no unit at all.
    addCase("wide-no-unit", "transaction-too-many-chunks", post, "422");
    replace(FIXTURES + "wide-no-unit/response.json", "[{\"member\":\"/units/1\"}]", "[]");
    // A request of one cell, refused as if it lay in too many chunks.
    addCase("narrow", "transaction-scratch-region", post, "422");
    replace(FIXTURES + "narrow/response.json", "\"scratch_region\"", "\"too_many_chunks\"");
    // The request of 1,025 chunks, accepted.
    addCase("wide-accepted", "transaction-too-many-chunks", post, "202");
    remove(FIXTURES + "wide-accepted/response.json");
    copy(FIXTURES + "transaction-accepted/response.json", FIXTURES + "wide-accepted/response.json");
    // A unit whose cells lie in 1,024 chunks but whose reach holds 1,089, accepted: counting the
    // cells' chunks alone would pass it.
    addCase("reach-accepted", "transaction-too-many-chunks-reach", post, "202");
    remove(FIXTURES + "reach-accepted/response.json");
    copy(
        FIXTURES + "transaction-accepted/response.json", FIXTURES + "reach-accepted/response.json");

    String output = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(
        output.contains(
            FIXTURES
                + "wide-other-unit/response.json:0: /places/0 is not the member of a unit whose reach holds more than 1024 chunks (`R-SYNC-89`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "wide-no-unit/response.json:0: the refusal names 0 units, but the reach of 1 holds more than 1024 chunks (`R-SYNC-89`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "narrow/response.json:0: no unit's reach holds more than 1024 chunks, so the request is not answered `too_many_chunks` (`R-SYNC-89`)"),
        output);
    assertTrue(
        output.contains(FIXTURES + "narrow/response.json:0: /places/0 is not the member of a unit"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "wide-accepted/response.json:0: the request is accepted, but the reach of its unit /units/1 holds more than 1024 chunks (`R-SYNC-89`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "reach-accepted/response.json:0: the request is accepted, but the reach of its unit /units/1 holds more than 1024 chunks (`R-SYNC-89`)"),
        output);
  }

  @Test
  void everyBreakOfAProtectionRuleIsReported() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);
    String put = "PUT /v1/protections";
    // An inverted box refused, but named by the box before it.
    addCase("inverted-named-wrong", "protections-inverted-box", put, "400");
    replace(
        FIXTURES + "inverted-named-wrong/response.json",
        "\"/protections/1\"",
        "\"/protections/0\"");
    // An inverted box held.
    addCase("inverted-held", "protections-inverted-box", put, "200");
    echo("inverted-held");
    // An unknown dimension refused, but named by the other box's dimension.
    addCase("unknown-named-wrong", "protections-unknown-dimension", put, "422");
    replace(
        FIXTURES + "unknown-named-wrong/response.json",
        "/protections/0/dimension",
        "/protections/1/dimension");
    // A box in an unknown dimension held.
    addCase("unknown-held", "protections-unknown-dimension", put, "200");
    echo("unknown-held");
    // The version the server holds, held again.
    addCase("stale-held", "protections-stale-version", put, "200");
    echo("stale-held");
    // A newer version refused as stale.
    addCase("fresh-refused", "protections-accepted", put, "409");
    remove(FIXTURES + "fresh-refused/response.json");
    copy(
        FIXTURES + "protections-stale-version/response.json",
        FIXTURES + "fresh-refused/response.json");
    // A held list answered with another version than the request's.
    addCase("echo-other", "protections-accepted", put, "200");
    replace(FIXTURES + "echo-other/response.json", "\"version\":4", "\"version\":5");
    // A site that holds no list, refused as stale at a version below the one another site holds.
    addCase("other-site-refused", "protections-other-site", put, "409");
    remove(FIXTURES + "other-site-refused/response.json");
    copy(
        FIXTURES + "protections-stale-version/response.json",
        FIXTURES + "other-site-refused/response.json");

    String output = build.fails("syncProtocolFixtures").getOutput();
    assertProtectionBoxErrors(output);
    assertProtectionVersionErrors(output);
  }

  private static void assertProtectionBoxErrors(String output) {
    assertTrue(
        output.contains(
            FIXTURES
                + "inverted-named-wrong/response.json:0: the places must name the inverted boxes, /protections/1, and nothing else (`R-SYNC-110`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "inverted-held:0: the request is invalid, so the answer is 400 `invalid_members` (`R-SYNC-7`): the box /protections/1 has a `min` above its `max`"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "unknown-named-wrong/response.json:0: the places must name the members of each unknown dimension, /protections/0/dimension, and nothing else (`R-SYNC-111`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "unknown-held/response.json:0: a box is in a dimension the `info` case does not list, so the answer is 422 `unknown_dimension` (`R-SYNC-111`)"),
        output);
  }

  private static void assertProtectionVersionErrors(String output) {
    String holds =
        "the version its site holds, which is the `info` case's `protection_version` for `harbor` and 0 for any other site, so the answer is ";
    assertTrue(
        output.contains(
            FIXTURES
                + "stale-held/response.json:0: the version is not greater than "
                + holds
                + "409 `stale_version` (`R-SYNC-113`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "fresh-refused/response.json:0: the version is greater than "
                + holds
                + "not 409 `stale_version` (`R-SYNC-113`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "other-site-refused/response.json:0: the version is greater than "
                + holds
                + "not 409 `stale_version` (`R-SYNC-113`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "echo-other/response.json:0: a held list is answered with the list and version of the request (`R-SYNC-107`)"),
        output);
  }

  @Test
  void everyBreakOfAScratchBoxRuleIsReported() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);
    String post = "POST /v1/transactions";
    String purpose = "\"purpose\":\"fidelity\",";
    // A plan transaction answered `no_scratch_box`, and a fidelity run's answer naming another
    // member.
    addCase("plan-no-box", "transaction-no-scratch-box", post, "422");
    replace(FIXTURES + "plan-no-box/request.json", purpose, "");
    addCase("no-box-key", "transaction-no-scratch-box", post, "422");
    replace(
        FIXTURES + "no-box-key/response.json",
        "{\"member\":\"/purpose\"}",
        "{\"member\":\"/key\"}");
    // A plan transaction answered `outside_scratch_box`, and a fidelity run answered
    // `scratch_region`.
    addCase("plan-outside", "transaction-outside-scratch-box", post, "422");
    replace(FIXTURES + "plan-outside/request.json", purpose, "");
    addCase("fidelity-region", "transaction-scratch-region", post, "422");
    replace(FIXTURES + "fidelity-region/request.json", "\"units\":", purpose + "\"units\":");
    // A fidelity run refused for a cell inside the box, and one refused with every cell inside.
    addCase("outside-named-inside", "transaction-outside-scratch-box", post, "422");
    replace(FIXTURES + "outside-named-inside/response.json", "[10,64,10]", "[-29500,64,-29500]");
    addCase("outside-all-inside", "transaction-outside-scratch-box", post, "422");
    replace(FIXTURES + "outside-all-inside/request.json", "[10,64,10]", "[-29001,64,-29001]");
    replace(FIXTURES + "outside-all-inside/response.json", "[10,64,10]", "[-29001,64,-29001]");
    // A fidelity run accepted with a cell just outside the box, and a plan transaction accepted in
    // it.
    addCase("fidelity-outside-accepted", "transaction-fidelity-accepted", post, "202");
    replace(
        FIXTURES + "fidelity-outside-accepted/request.json",
        "[-29500,64,-29500]",
        "[-29000,64,-29500]");
    addCase("plan-inside-accepted", "transaction-accepted", post, "202");
    replace(FIXTURES + "plan-inside-accepted/request.json", "[11,64,10]", "[-30000,-64,-30000]");
    // An accepted fidelity run whose answer drops its purpose.
    replace(FIXTURES + "transaction-fidelity-accepted/response.json", purpose, "");

    String output = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(
        output.contains(
            FIXTURES
                + "plan-no-box/response.json:0: only a fidelity run is answered `no_scratch_box` (`R-SYNC-118`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "no-box-key/response.json:0: `no_scratch_box` names the member `/purpose` and nothing else (`R-SYNC-118`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "plan-outside/response.json:0: only a fidelity run is answered `outside_scratch_box`"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "fidelity-region/response.json:0: only a plan transaction is answered `scratch_region`"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "outside-named-inside/response.json:0: `outside_scratch_box` names each cell outside the scratch box and nothing else (`R-SYNC-119`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "outside-all-inside/response.json:0: no cell lies outside the scratch box, so the request is not answered `outside_scratch_box` (`R-SYNC-119`)"),
        output);

    assertTrue(
        output.contains(
            FIXTURES
                + "fidelity-outside-accepted/response.json:0: the request is accepted, but its cell [-29000,64,-29500] lies outside the scratch box (`R-SYNC-119`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "plan-inside-accepted/response.json:0: the request is accepted, but its cell [-30000,-64,-30000] lies in the scratch box (`R-SYNC-133`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "transaction-fidelity-accepted/response.json:0: an accepted transaction holds `purpose` exactly when the request does (`R-SYNC-121`)"),
        output);
  }

  @Test
  void everyBreakOfACleanupRuleIsReported() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    replace(
        FIXTURES + "restore-accepted/response.json",
        "\"state\":\"restoring\"",
        "\"state\":\"awaiting\"");
    replace(
        FIXTURES + "state-cleanup-restored/response.json",
        "[[-29500,64,-29500],[-29500,65,-29500]]",
        "[[-29500,65,-29500],[-29500,64,-29500]]");
    replace(
        FIXTURES + "restore-not-fidelity/response.json",
        "{\"parameter\":\"id\"}",
        "{\"member\":\"/id\"}");
    // A restore answered with the state of another transaction than the one it names.
    addCase(
        "restore-other",
        "restore-accepted",
        "POST /v1/transactions/tx-311fe645fd89784739b3a14b51bf97b7f0c06f363a6679146f5bce18ab1417f6/restore",
        "202");
    // A cleanup on a plan transaction, which the schema refuses.
    replace(
        FIXTURES + "state-done/response.json",
        "\"finished_tick\"",
        "\"cleanup\":{\"state\":\"awaiting\"},\"finished_tick\"");

    String output = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(
        output.contains(
            FIXTURES
                + "restore-accepted/response.json:0: a restored transaction is a fidelity run that is `done` with cleanup `restoring` (`R-SYNC-125`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "state-cleanup-restored/response.json:0: /cleanup/differing/1 is not after the one before it by y, z and x (`R-SYNC-124`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "restore-not-fidelity/response.json:0: /places/0 names a member the request does not have"),
        output);
    assertTrue(
        output.contains(
            FIXTURES + "restore-other/response.json:0: the id is not the one the request names"),
        output);
    assertTrue(output.contains(FIXTURES + "state-done/response.json:0: /cleanup: "), output);
  }

  // Makes a case's answer its own request body, as a held list would be answered.
  private void echo(String name) {
    write(FIXTURES + name + "/response.json", read(FIXTURES + name + "/request.json"));
  }

  @Test
  void theRefusalOfAUnitForItsReachAloneMustHaveACase() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);
    // `transaction-too-many-chunks` still answers `too_many_chunks`, but its unit's cells alone lie
    // in 1,025 chunks, so it does not show that the reach is counted.
    remove(FIXTURES + "transaction-too-many-chunks-reach");
    replace(
        FIXTURES + "README.md",
        "| `transaction-too-many-chunks-reach` | `POST /v1/transactions` | 422 | `R-SYNC-89`, `R-SYNC-65` | A second unit whose cells lie in 1,024 chunks but whose reach holds 1,089 |\n",
        "");

    String output = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(
        output.contains(
            "fixtures/sync-protocol:0: no case answers `too_many_chunks` for a unit whose cells lie in at most 1024 chunks but whose reach holds more (`R-SYNC-89`)"),
        output);
  }

  @Test
  void aUnitWhoseReachHoldsExactly1024ChunksMayBeAccepted() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);
    // 31 by 31 cells, each in the middle of its own chunk, reach 32 by 32 chunks.
    var cells = new StringJoiner(",");
    for (int j = 0; j < 31; j++) {
      for (int i = 0; i < 31; i++) {
        cells.add(
            "{\"at\":["
                + (16 * i + 8)
                + ",64,"
                + (16 * j + 8)
                + "],\"expect\":{\"block\":\"minecraft:air\",\"properties\":{}},\"write\":{\"block\":\"minecraft:stone\",\"properties\":{}}}");
      }
    }

    addCase("reach-at-limit", "transaction-accepted", "POST /v1/transactions", "202");
    String request = read(FIXTURES + "transaction-accepted/request.json");
    String body =
        request.substring(0, request.indexOf("\"units\":")) + "\"units\":[[" + cells + "]]}";
    write(FIXTURES + "reach-at-limit/request.json", body);
    replace(FIXTURES + "reach-at-limit/response.json", "\"cells\":3", "\"cells\":961");
    replace(
        FIXTURES + "reach-at-limit/response.json",
        "sha256:78e0e05956d7e649cac12d9da080de8f6942d03937ab62d95d2b662d9d15c2e2",
        ReferenceJson.fingerprint(body.getBytes(StandardCharsets.UTF_8)));

    BuildResult result = build.succeeds("syncProtocolFixtures");

    assertEquals(TaskOutcome.SUCCESS, result.task(":syncProtocolFixtures").getOutcome());
  }

  @Test
  void everyBreakOfTheNeighborOrderIsReported() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);
    String state =
        "GET /v1/transactions/tx-026386221d674fa46ba58f6e0d75f4638c04fdd2a44da385873ebc9bea69420a";
    String places = "\"places\":[{\"chunk\":[1,0]}]";
    // The higher cx first, in the same cz.
    addCase("neighbors-by-x", "state-neighbor-unavailable", state, "200");
    replace(
        FIXTURES + "neighbors-by-x/response.json",
        places,
        "\"places\":[{\"chunk\":[1,0]},{\"chunk\":[0,0]}]");
    // The higher cz first, though its cx is lower.
    addCase("neighbors-by-z", "state-neighbor-unavailable", state, "200");
    replace(
        FIXTURES + "neighbors-by-z/response.json",
        places,
        "\"places\":[{\"chunk\":[0,1]},{\"chunk\":[1,0]}]");
    // A chunk named twice.
    addCase("neighbors-twice", "state-neighbor-unavailable", state, "200");
    replace(
        FIXTURES + "neighbors-twice/response.json",
        places,
        "\"places\":[{\"chunk\":[1,0]},{\"chunk\":[1,0]}]");
    // A cell, which a neighbor chunk is not.
    addCase("neighbors-cell", "state-neighbor-unavailable", state, "200");
    replace(FIXTURES + "neighbors-cell/response.json", places, "\"places\":[{\"cell\":[16,64,0]}]");

    String output = build.fails("syncProtocolFixtures").getOutput();

    String after =
        "/response.json:0: /failure/places/1 is not after the chunk before it by cz and then cx (`R-SYNC-90`)";
    assertTrue(output.contains(FIXTURES + "neighbors-by-x" + after), output);
    assertTrue(output.contains(FIXTURES + "neighbors-by-z" + after), output);
    assertTrue(output.contains(FIXTURES + "neighbors-twice" + after), output);
    assertTrue(
        output.contains(
            FIXTURES
                + "neighbors-cell/response.json:0: /failure/places/0 is not a chunk, which a `neighbor_unavailable` failure names (`R-SYNC-90`)"),
        output);
  }

  @Test
  void everyBreakOfTheSupportOrderIsReported() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);
    String state =
        "GET /v1/transactions/tx-30415655168f44df21df8069de31da944c849a188a417a5091bb43d876d1decd";
    String places = "\"places\":[{\"cell\":[16,64,0]}]";
    // The higher y first, though its z is lower.
    addCase("support-by-y", "state-support-removed", state, "200");
    replace(
        FIXTURES + "support-by-y/response.json",
        places,
        "\"places\":[{\"cell\":[16,65,0]},{\"cell\":[16,64,3]}]");
    // The higher z first, in the same y, though its x is lower.
    addCase("support-by-z", "state-support-removed", state, "200");
    replace(
        FIXTURES + "support-by-z/response.json",
        places,
        "\"places\":[{\"cell\":[16,64,3]},{\"cell\":[20,64,0]}]");
    // The higher x first, in the same y and z.
    addCase("support-by-x", "state-support-removed", state, "200");
    replace(
        FIXTURES + "support-by-x/response.json",
        places,
        "\"places\":[{\"cell\":[17,64,0]},{\"cell\":[16,64,0]}]");
    // A cell named twice.
    addCase("support-twice", "state-support-removed", state, "200");
    replace(
        FIXTURES + "support-twice/response.json",
        places,
        "\"places\":[{\"cell\":[16,64,0]},{\"cell\":[16,64,0]}]");
    // A chunk, which a side neighbor is not.
    addCase("support-chunk", "state-support-removed", state, "200");
    replace(FIXTURES + "support-chunk/response.json", places, "\"places\":[{\"chunk\":[1,0]}]");

    String output = build.fails("syncProtocolFixtures").getOutput();

    String after =
        "/response.json:0: /failure/places/1 is not after the cell before it by y, z and x (`R-SYNC-181`)";
    assertTrue(output.contains(FIXTURES + "support-by-y" + after), output);
    assertTrue(output.contains(FIXTURES + "support-by-z" + after), output);
    assertTrue(output.contains(FIXTURES + "support-by-x" + after), output);
    assertTrue(output.contains(FIXTURES + "support-twice" + after), output);
    assertTrue(
        output.contains(
            FIXTURES
                + "support-chunk/response.json:0: /failure/places/0 is not a cell, which a `support_removed` failure names (`R-SYNC-181`)"),
        output);
  }

  @Test
  void everyClaimOfTheIndexAboutRefusalsIsChecked() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);
    // A 400 `invalid_members` answer names members of the request in its order, like any refusal.
    replace(
        FIXTURES + "transaction-invalid-key/response.json",
        "{\"member\":\"/key\"}",
        "{\"member\":\"/nope\"}");
    addCase("invalid-order", "transaction-invalid-key", "POST /v1/transactions", "400");
    replace(
        FIXTURES + "invalid-order/response.json",
        "[{\"member\":\"/key\"}]",
        "[{\"member\":\"/key\"},{\"member\":\"/dimension\"}]");
    // A request without a body holds no member, not even the root, and a 401 names only what its
    // request holds.
    replace(
        FIXTURES + "snapshot-invalid-count/response.json",
        "{\"parameter\":\"count_x\"}",
        "{\"member\":\"/count_x\"}");
    replace(
        FIXTURES + "info-unknown-parameter/response.json",
        "{\"parameter\":\"x\"}",
        "{\"member\":\"\"}");
    replace(
        FIXTURES + "transaction-unauthorized/response.json",
        "\"places\":[]",
        "\"places\":[{\"member\":\"/nope\"}]");
    // A missing member is named by the object that lacks it, never by the pointer it would have or
    // another member.
    replace(
        FIXTURES + "transaction-missing-member/response.json",
        "{\"member\":\"/units/0/0\"}",
        "{\"member\":\"/units/0/0/expect\"}");
    for (String[] wrong :
        new String[][] {
          {"missing-by-unit", "/units/0"}, {"missing-by-root", ""}, {"missing-by-key", "/key"}
        }) {
      addCase(wrong[0], "transaction-missing-member", "POST /v1/transactions", "400");
      replace(
          FIXTURES + wrong[0] + "/response.json",
          "{\"member\":\"/units/0/0\"}",
          "{\"member\":\"" + wrong[1] + "\"}");
    }
    // A box over the limit is answered `too_many_chunks`, in a dimension the server lacks as well.
    String big = SNAPSHOT.replace("count_x=4&count_z=1", "count_x=48&count_z=45");
    addCase("snapshot-big-wrong-code", "snapshot-too-many-chunks", big, "422");
    replace(
        FIXTURES + "snapshot-big-wrong-code/response.json",
        "\"too_many_chunks\"",
        "\"unknown_dimension\"");
    addCase(
        "snapshot-big-moon",
        "snapshot-unknown-dimension",
        big.replace("minecraft:overworld", "example:moon"),
        "422");
    // A message holds no run of numbers, however the numbers are separated.
    replace(FIXTURES + "transaction-expired/response.json", "is past", "is past [5,6,7] and");
    replace(FIXTURES + "transaction-key-used/response.json", "accepted.", "accepted at (5);(6).");

    String output = build.fails("syncProtocolFixtures").getOutput();
    assertRefusalMemberErrors(output);
    assertRefusalCodeAndMessageErrors(output);
  }

  private static void assertRefusalMemberErrors(String output) {
    assertTrue(
        output.contains(
            FIXTURES
                + "transaction-invalid-key/response.json:0: /places/0 names a member the request does not have"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "invalid-order/response.json:0: /places/1 comes before a place the request names after it (`R-SYNC-11`)"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-invalid-count/response.json:0: /places/0 names a member the request does not have"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "info-unknown-parameter/response.json:0: /places/0 names a member the request does not have"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "transaction-unauthorized/response.json:0: /places/0 names a member the request does not have"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "transaction-missing-member/response.json:0: /places/0 names a member the request does not have"),
        output);
    String unnamed =
        "/response.json:0: `/units/0/0` lacks a member, so the refusal names it by that pointer (`R-SYNC-74`)";
    for (String name :
        new String[] {
          "transaction-missing-member", "missing-by-unit", "missing-by-root", "missing-by-key"
        }) {
      assertTrue(output.contains(FIXTURES + name + unnamed), output);
    }
  }

  private static void assertRefusalCodeAndMessageErrors(String output) {
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-big-wrong-code/response.json:0: the box has 2160 chunks, so it is answered `too_many_chunks` exactly when"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "snapshot-big-moon/response.json:0: the box has 2160 chunks, so it is answered `too_many_chunks` exactly when"),
        output);
    assertTrue(
        output.contains(
            FIXTURES + "transaction-expired/response.json:0: /message holds a run of numbers"),
        output);
    assertTrue(
        output.contains(
            FIXTURES + "transaction-key-used/response.json:0: /message holds a run of numbers"),
        output);
  }

  @Test
  void aBrokenContractIsReportedBeforeTheFixtures() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    replace(CONTRACT, "[R-SYNC-49]", "[R-SYNC-48]");
    replace(CONTRACT, "[R-SYNC-1]", "[R-SYNC-01]");
    replace(CONTRACT, "By `R-SYNC-72`", "By `R-SYNC-998`");
    replace(
        CONTRACT,
        "$ref: '#/components/schemas/ChunkCount'",
        "$ref: '#/components/schemas/ChunkCounts'");
    replace(CONTRACT, "openapi: 3.1.1", "openapi: 3.0.3");

    String output = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(output.contains(CONTRACT + ":0: the document must declare `openapi` 3.1"), output);
    assertTrue(output.contains("`R-SYNC-48` is defined twice"), output);
    assertTrue(output.contains("`R-SYNC-01` is not a requirement id of the form R-SYNC-n"), output);
    assertTrue(output.contains("`R-SYNC-998` is cited but not defined"), output);
    assertTrue(
        output.contains(
            "the reference `#/components/schemas/ChunkCounts` at /paths/~1v1~1snapshot/get/parameters/3/schema/$ref"),
        output);
  }

  @Test
  void aMisspelledSchemaKeywordIsReported() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);
    copy(FIXTURES);

    replace(
        CONTRACT,
        "          multipleOf: 16\n    Settings:",
        "          multipleof: 16\n    Settings:");

    String output = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(
        output.contains(
            CONTRACT
                + ":0: a schema uses `multipleof`, which is not a JSON Schema 2020-12 or OpenAPI 3.1 keyword"),
        output);
  }

  @Test
  void aContractThatIsMissingUnreadableOrWithoutRequirementsFails() {
    var build = new NestedBuild(temp);
    copy(FIXTURES);

    String missing = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(missing.contains(CONTRACT + ":0: the contract is missing"), missing);

    build.write(temp.resolve(CONTRACT), "openapi: [\n");

    String unreadable = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(
        unreadable.contains(CONTRACT + ":") && unreadable.contains(": is not YAML: "), unreadable);

    build.write(
        temp.resolve(CONTRACT),
        "openapi: 3.1.1\ninfo:\n  title: Empty\n  version: 0.1.0\npaths: {}\n");

    String empty = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(empty.contains(CONTRACT + ":0: the document defines no requirement ids"), empty);
  }

  @Test
  void missingFixturesFail() {
    var build = new NestedBuild(temp);
    copy(CONTRACT);

    String absent = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(
        absent.contains(
            "fixtures/sync-protocol:0: there are no fixtures: the directory has no README.md"),
        absent);

    build.write(temp.resolve(FIXTURES + "README.md"), "# Fixtures\n\n## Cases\n\nNone yet.\n");

    String untabled = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(
        untabled.contains(
            "README.md:0: needs a table with Case, Request, Status, Requirements columns under `## Cases`"),
        untabled);

    build.write(
        temp.resolve(FIXTURES + "README.md"),
        "# Fixtures\n\n## Cases\n\n| Case | Request | Status | Requirements | What it shows |\n|---|---|---|---|---|\n");

    String empty = build.fails("syncProtocolFixtures").getOutput();

    assertTrue(empty.contains("fixtures/sync-protocol:0: there are no cases"), empty);
    assertTrue(empty.contains("no case answers GET /v1/info with 200"), empty);
  }

  // Copies a file or a directory tree of the repository into the throwaway one.
  private void copy(String relative) {
    copy(relative, relative);
  }

  // Copies a file or a directory tree of the repository to another place in the throwaway one.
  private void copy(String from, String to) {
    fixtureFiles.copy(from, to);
  }

  // Adds a case that starts as a copy of a repository case, with an index row of its own.
  private void addCase(String name, String from, String request, String status) {
    copy(FIXTURES + from, FIXTURES + name);
    append(
        FIXTURES + "README.md",
        "| `"
            + name
            + "` | `"
            + request
            + "` | "
            + status
            + " | `R-SYNC-7` | A broken copy of `"
            + from
            + "` |\n");
  }

  // Replaces text in a copied file, failing when the text is not there, so a break never silently
  // misses.
  private void replace(String relative, String from, String to) {
    fixtureFiles.replace(relative, from, to);
  }

  private void append(String relative, String text) {
    fixtureFiles.append(relative, text);
  }

  private String read(String relative) {
    return fixtureFiles.read(relative);
  }

  private void write(String relative, String text) {
    fixtureFiles.write(relative, text);
  }

  private void remove(String relative) {
    fixtureFiles.remove(relative);
  }

  private static void assertFindingsInOrder(String output, String file, String... findings) {
    int previous = -1;
    for (String finding : findings) {
      int position = output.indexOf(file + ":0: " + finding);
      assertTrue(position > previous, () -> "Missing or out of order: " + finding + "\n" + output);
      previous = position;
    }
  }
}
