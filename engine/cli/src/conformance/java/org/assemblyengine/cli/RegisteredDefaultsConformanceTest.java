package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks the solution bytes and freshness using the actual solve worker and plan command.
class RegisteredDefaultsConformanceTest {
  private static final String SNAPSHOT = "bda5";
  private static final String REGISTRY = "0fd2";
  private static final String COMPONENT = "fixture.transport";
  private static final String ANSWER = "answer";
  private static final String TARGET = "rail";
  private static final String TRACK = "transport rail { peer = bridge }\ntransport bridge {}\n";
  private static final String ABSENT = "[\"absent\"]";
  private static final String OMITTED_SETTINGS = settings(ABSENT, ABSENT, ABSENT);
  private static final String NO_SETTING_READS = ",\"settingDefaults\":[]";
  private static final List<String> WORLD = List.of("--snapshot", SNAPSHOT, "--registry", REGISTRY);
  private static final EditorInputs INPUTS =
      new EditorInputs(
          Optional.of(new DigestPrefix(SNAPSHOT)), Optional.of(new DigestPrefix(REGISTRY)));
  @TempDir Path site;

  @BeforeEach
  void installStoredInputs() throws IOException {
    // The command resolves the site before publishing file URIs, including on symlinked temp roots.
    site = site.toRealPath();
    var fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    install(
        fixtures.resolve("plan-directory/one-box/.ae"),
        "snapshots",
        "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    install(
        fixtures.resolve("plan-directory/one-box/.ae"),
        "registry",
        "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
  }

  @Test
  void observedOmissionsFollowTheRegisteredDefaultAfterAcceptance() throws Exception {
    var original = original();
    var checkpoint = WorkerListFixtures.checkpoint(site, INPUTS);
    var accepted = solve("route");
    byte[] first = expected(OMITTED_SETTINGS, "", observed(3), 3, 3, 2, 1);

    assertArrayEquals(first, accepted.accept());
    assertFreshness(SolveState.CURRENT);
    reviseDefault();
    assertFreshness(SolveState.STALE);
    assertArrayEquals(first, replay(original, checkpoint, "route"));

    byte[] revised = expected(OMITTED_SETTINGS, "", observed(5), 5, 3, 2, 1);
    assertArrayEquals(revised, solve("route").accept());
    assertFreshness(SolveState.CURRENT);
  }

  @Test
  void writtenSettingsKeepTheirOriginalBytesAcrossReplayAndRegistrationChanges() throws Exception {
    var original = original();
    Files.writeString(
        site.resolve("bay/settings.ae"),
        "settings transport_settings { grade = -7/3 limit = 7 mode = slow }\n");
    var checkpoint = WorkerListFixtures.checkpoint(site, INPUTS);
    String groups = settings("[\"present\",[-7,3]]", "[\"present\",7]", "[\"present\",0]");
    byte[] expected = expected(groups, "", "", 7, -7, 3, 0);

    assertArrayEquals(expected, solve("route").accept());
    assertFreshness(SolveState.CURRENT);
    reviseDefault();
    assertFreshness(SolveState.CURRENT);
    assertArrayEquals(expected, replay(original, checkpoint, "route"));
    assertArrayEquals(expected, solve("route").accept());
  }

  @Test
  void aSolveThatSkipsUnwrittenScalarsRecordsAnEmptyLookupSet() throws Exception {
    original();
    byte[] expected = expected(OMITTED_SETTINGS, "", NO_SETTING_READS, 0, 0, 0, 0);

    assertArrayEquals(expected, solve("skip").accept());
    reviseDefault();
    assertFreshness(SolveState.CURRENT);
  }

  @Test
  void anAcceptedSolveFollowsAnObservedElementDefaultAcrossRegistrationChanges() throws Exception {
    var original = original();
    original.writeTrackSite("transport rail { peer = bridge }\ntransport bridge { width = 9 }\n");
    var checkpoint = WorkerListFixtures.checkpoint(site, INPUTS);
    byte[] first = expectedMembers("[[[\"rail\",\"width\"],\"INTEGER\",3]]", 3, 9, 9, 3);
    byte[] next = expectedMembers("[[[\"rail\",\"width\"],\"INTEGER\",5]]", 5, 9, 9, 5);

    assertArrayEquals(first, solve("width").accept());
    assertFreshness(SolveState.CURRENT);
    assertNotEquals(
        original.components().get(COMPONENT), reviseDefault().components().get(COMPONENT));
    var revised = solve("width");
    assertArrayEquals(next, Files.readAllBytes(revised.source()));
    assertFreshness(SolveState.STALE);
    assertArrayEquals(first, replay(original, checkpoint, "width"));
    revised.accept();
    assertFreshness(SolveState.CURRENT);
  }

  @Test
  void writtenElementMembersKeepTheSolveCurrentAcrossRegistrationChanges() throws Exception {
    var original = original();
    original.writeTrackSite(
        "transport rail { peer = bridge width = 7 }\ntransport bridge { width = 9 }\n");

    byte[] accepted = solve("width").accept();
    assertArrayEquals(expected(OMITTED_SETTINGS, "", NO_SETTING_READS, 7, 9, 9, 7), accepted);
    reviseDefault();
    assertFreshness(SolveState.CURRENT);
    assertArrayEquals(accepted, solve("width").accept());
  }

  @Test
  void aNamedPeersOmittedRecordFieldMakesItsSolveStale() throws Exception {
    writeProfile("mode = fast");
    var first =
        expectedMembers("[[[\"bridge\",\"profile\",\"grade\"],\"NUMBER\",[3,2]]]", 3, 2, 1, 0);
    var next =
        expectedMembers("[[[\"bridge\",\"profile\",\"grade\"],\"NUMBER\",[5,2]]]", 5, 2, 1, 0);
    assertProfileRevision(first, next);
  }

  @Test
  void aCaughtMissingRecordDefaultMakesItsSolveStaleWhenItBecomesAvailable() throws Exception {
    writeProfile("grade = 7");
    var first =
        expectedMembers("[[[\"bridge\",\"profile\",\"mode\"],\"CHOICE\",null]]", 7, 1, -1, 0);
    var next = expectedMembers("[[[\"bridge\",\"profile\",\"mode\"],\"CHOICE\",1]]", 7, 1, 1, 0);
    assertProfileRevision(first, next);
  }

  @Test
  void recordFieldLookupsAreSortedByPathRegardlessOfReadOrder() throws Exception {
    writeProfile("");
    byte[] expected =
        expectedMembers(
            "[[[\"bridge\",\"profile\",\"grade\"],\"NUMBER\",[3,2]],[[\"bridge\",\"profile\",\"mode\"],\"CHOICE\",null]]",
            3,
            2,
            -1,
            0);
    assertArrayEquals(expected, solve("profile").accept());
    assertFreshness(SolveState.CURRENT);
  }

  @Test
  void writtenRecordFieldsKeepTheirOriginalBytesAcrossRegistrationChanges() throws Exception {
    writeProfile("grade = 7 mode = fast");
    byte[] expected = expected(OMITTED_SETTINGS, "", NO_SETTING_READS, 7, 1, 1, 0);
    assertArrayEquals(expected, solve("profile").accept());
    reviseDefault();
    assertFreshness(SolveState.CURRENT);
    assertArrayEquals(expected, solve("profile").accept());
  }

  private void writeProfile(String written) throws IOException {
    original()
        .writeTrackSite(
            "transport rail { peer = bridge }\ntransport bridge { profile = [{ "
                + written
                + " }, { grade = 9 mode = slow }] }\n");
  }

  private void assertProfileRevision(byte[] first, byte[] next) throws Exception {
    assertArrayEquals(first, solve("profile").accept());
    assertFreshness(SolveState.CURRENT);
    reviseDefault();
    assertFreshness(SolveState.STALE);
    assertArrayEquals(next, solve("profile").accept());
    assertFreshness(SolveState.CURRENT);
  }

  private static byte[] expectedMembers(String rows, long... values) {
    return expected(OMITTED_SETTINGS, ",\"memberDefaults\":" + rows, NO_SETTING_READS, values);
  }

  private TransportJobSite original() throws IOException {
    return TransportJobSite.installWorld(site, WorkerListFixtures.Variant.FALLBACK_ORIGINAL, TRACK);
  }

  private TransportJobSite reviseDefault() throws IOException {
    return TransportJobSite.installWorld(
        site,
        WorkerListFixtures.Variant.FALLBACK_REVISED,
        Files.readString(site.resolve("bay/track.ae")));
  }

  private Offer solve(String solver) {
    var args =
        new ArrayList<>(
            List.of(
                "--json",
                "solve",
                "--assembly",
                "bay",
                TARGET,
                "--component",
                COMPONENT,
                "--solver",
                solver));
    args.addAll(WORLD);
    var run = CaseFiles.run(args, site);
    assertEquals(0, run.status(), run::printed);
    var result = (JsonObject) terminal(run).members().get("result");
    assertEquals(new JsonString("done"), result.members().get("outcome"), run::printed);
    String job = ((JsonString) result.members().get("job")).value();
    return offer(job, result);
  }

  private Offer offer(String job, JsonObject result) {
    var edit = (JsonObject) result.members().get("edit");
    var changes = ((JsonArray) edit.members().get("documentChanges")).elements();
    assertEquals(3, changes.size());
    var file = ((JsonObject) changes.getFirst()).members();
    assertEquals(new JsonString("solvedFile"), file.get("kind"));
    Path source = Path.of(URI.create(((JsonString) file.get("oldUri")).value()));
    Path destination = Path.of(URI.create(((JsonString) file.get("newUri")).value()));
    assertEquals(site.resolve(".ae-world/jobs").resolve(job).resolve("solution"), source);
    assertEquals(site.resolve("bay/data/solved/rail.answer"), destination);
    return new Offer(
        source,
        destination,
        (JsonString) file.get("solutionFingerprint"),
        file.get("previousFingerprint"),
        site,
        new tools.jackson.databind.ObjectMapper().readTree(CanonicalJson.write(result)));
  }

  /// The review installs the exact offered file before releasing the completed job.
  private record Offer(
      Path source,
      Path destination,
      JsonString offered,
      JsonValue previous,
      Path site,
      tools.jackson.databind.JsonNode result) {
    byte[] accept() throws IOException {
      assertEquals(offered, fingerprint(source));
      assertEquals(previous, Files.exists(destination) ? fingerprint(destination) : JsonNull.NULL);
      WorldSolverFixture.accept(site, result);
      CaseFiles.delete(source.getParent());
      return Files.readAllBytes(destination);
    }

    private static JsonString fingerprint(Path path) throws IOException {
      return new JsonString(Fingerprint.of(Files.readAllBytes(path)).text());
    }
  }

  private byte[] replay(TransportJobSite original, JsonObject checkpoint, String solver)
      throws Exception {
    try (var job =
        original.worker(
            original.retained(TransportJobSite.transfer(checkpoint)), solver, "bay." + TARGET)) {
      job.start(1);
      job.awaitIdle();
      assertEquals(List.of(job.id()), job.registered(), job.message(1)::toString);
      job.request(2, "result");
      var result = job.response(2);
      assertEquals(new JsonString("done"), result.members().get("outcome"), result::toString);
      byte[] bytes =
          Files.readAllBytes(site.resolve(".ae-world/jobs").resolve(job.id()).resolve("solution"));
      job.request(3, "discard");
      return bytes;
    }
  }

  private void assertFreshness(SolveState expected) throws Exception {
    var args = new ArrayList<>(List.of("--json", "plan", "--assembly", "bay"));
    args.addAll(WORLD);
    var plan = CaseFiles.run(args, site);
    assertEquals(expected == SolveState.CURRENT ? 0 : 1, plan.status(), plan::printed);
    var findings = ((JsonArray) terminal(plan).members().get("findings")).elements();
    List<String> causes =
        findings.stream()
            .map(finding -> ((JsonObject) finding).members())
            .filter(finding -> new JsonString("AE3005").equals(finding.get("code")))
            .map(finding -> ((JsonString) finding.get("cause")).value())
            .toList();
    assertEquals(
        expected == SolveState.CURRENT ? List.of() : List.of("stale"), causes, plan::printed);

    var checkpoint = WorkerListFixtures.checkpoint(site, INPUTS);
    var binding = WorkerSolve.validate(checkpoint).orElseThrow().binding();
    var rail =
        binding.facts().elements().stream()
            .filter(element -> element.name().equals("bay." + TARGET))
            .findFirst()
            .orElseThrow();
    assertEquals(Map.of(ANSWER, expected), rail.solved());
  }

  private static JsonObject terminal(CaseFiles.Run run) {
    String last = run.out().lines().toList().getLast();
    return (JsonObject)
        ((ReadResult.Accepted) CanonicalJson.readValue(last.getBytes(StandardCharsets.UTF_8)))
            .value();
  }

  /// States the wire bytes independently of the captured declarations and reads.
  private static byte[] expected(
      String groups, String memberDefaults, String settingDefaults, long... values) {
    String json =
        "{\"bounds\":[[0,0,0],[9,9,9]],\"groups\":"
            + groups
            + ",\"member\":\"answer\""
            + memberDefaults
            + settingDefaults
            + "}";
    var payload = ByteBuffer.allocate(values.length * Long.BYTES);
    for (long value : values) payload.putLong(value);
    return Engine.solvedEnvelope(json.getBytes(StandardCharsets.UTF_8), payload.array());
  }

  private static String settings(String grade, String limit, String mode) {
    return "[[\"fixture.transport\",\"transport_settings\",true,[[\"grade\",\"NUMBER\",\"OPTIONAL\",[],[],"
        + grade
        + "],[\"limit\",\"INTEGER\",\"OPTIONAL\",[],[],"
        + limit
        + "],[\"mode\",\"CHOICE\",\"OPTIONAL\",[\"slow\",\"fast\"],[],"
        + mode
        + "]]]]";
  }

  private static String observed(long limit) {
    return ",\"settingDefaults\":[[\"fixture.transport\",\"grade\",\"3/2\"],[\"fixture.transport\",\"limit\","
        + limit
        + "],[\"fixture.transport\",\"mode\",\"fast\"]]";
  }

  private void install(Path stored, String directory, String name) throws IOException {
    Path destination = Files.createDirectories(site.resolve(".ae-world").resolve(directory));
    Files.copy(stored.resolve(directory).resolve(name), destination.resolve(name));
  }
}
