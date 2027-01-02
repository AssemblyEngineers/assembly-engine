package org.assemblyengine.engine.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.apply.JsonPaths;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the reader of `servers.json` on cases the conformance fixtures do not cover: what it keeps,
/// that it hides the key, and the ranges and patterns of the schema.
class ServersTest {
  private static final String SITES = "\"sites\":[\"/home/maintainer/sites/harbor\"]";

  /// A server member whose value fails its schema rule.
  private record InvalidMember(String name, String value, String rule) {}

  @TempDir Path site;

  @Test
  void keepsThePortKeySandboxFlagAndSitesOfEachServerAndNeverPrintsTheKey() {
    byte[] file =
        bytes(
            "{ \"main\" : {\"port\": 25575,\n \"key\": \"abc+/=\", \"sandbox\": true, "
                + "\"sites\":[\"/srv/b\", \"/srv/a\"]} }\n");

    Servers.Accepted accepted = accepted(file);

    assertEquals(
        Map.of("main", new Servers.Server(25575, "abc+/=", true, List.of("/srv/b", "/srv/a"))),
        accepted.servers());
    assertFalse(accepted.servers().get("main").toString().contains("abc"));
  }

  @Test
  void keepsTheServersInCodePointOrderOfTheirNamesThroughTheLookup() throws IOException {
    List<String> inFile =
        List.of("zeta", "hazel", "alder", "elm", "yew", "birch", "gum", "cedar", "fir");
    List<String> inCodePointOrder =
        List.of("alder", "birch", "cedar", "elm", "fir", "gum", "hazel", "yew", "zeta");
    var file = new StringBuilder("{");
    for (int i = 0; i < inFile.size(); i++) {
      String name = inFile.get(i);
      file.append(file.length() > 1 ? "," : "").append('"').append(name).append("\":");
      file.append("{\"key\":\"k\",\"port\":")
          .append(i + 1)
          .append(",\"sandbox\":false,")
          .append(listing(JsonPaths.inString(site.toString())))
          .append('}');
    }
    write("machine-servers.json", file.append('}').toString());

    var selected =
        assertInstanceOf(Outcome.Done.class, ServersFile.find(site, "machine-servers.json", "elm"));
    ServersFile.Selected found = (ServersFile.Selected) selected.value();

    // A hash-ordered copy would let "the first server" of a sandbox apply depend on the run. The
    // file lists the names out of order, so file order and code point order are told apart.
    assertEquals(new Servers.Server(4, "k", false, List.of(site.toString())), found.server());
    assertEquals(inCodePointOrder, List.copyOf(found.servers().keySet()));
    assertThrows(
        UnsupportedOperationException.class, () -> found.servers().put("new", found.server()));
  }

  @Test
  void selectedCopiesTheServerMapBeforeMakingItUnmodifiable() {
    var main = new Servers.Server(1, "k", false, List.of("/home/maintainer/sites/harbor"));
    var servers = new LinkedHashMap<String, Servers.Server>();
    servers.put("main", main);

    var selected = new ServersFile.Selected(main, servers);
    servers.put("later", main);

    assertEquals(List.of("main"), List.copyOf(selected.servers().keySet()));
    assertThrows(UnsupportedOperationException.class, () -> selected.servers().put("new", main));
  }

  @Test
  void twoServersShareASiteWhenTheirListedPathsAreEqualOnceNormalized() {
    var harbor = new Servers.Server(1, "k", true, List.of("/srv/harbor", "/srv/dock"));
    var dock = new Servers.Server(2, "k", false, List.of("/srv/dock"));
    var spelled = new Servers.Server(3, "k", false, List.of("/srv/./x/../harbor/"));

    assertEquals(true, harbor.sharesSiteWith(dock));
    assertEquals(true, dock.sharesSiteWith(harbor));
    assertEquals(true, harbor.sharesSiteWith(spelled));
    assertEquals(true, spelled.sharesSiteWith(harbor));
  }

  @Test
  void twoServersDoNotShareASiteWhenOneListsAParentOrChildOfTheOther() {
    var harbor = new Servers.Server(1, "k", true, List.of("/srv/harbor"));
    var parent = new Servers.Server(2, "k", false, List.of("/srv"));
    var child = new Servers.Server(3, "k", false, List.of("/srv/harbor/sub"));

    assertFalse(harbor.sharesSiteWith(parent));
    assertFalse(parent.sharesSiteWith(harbor));
    assertFalse(harbor.sharesSiteWith(child));
    assertFalse(child.sharesSiteWith(harbor));
  }

  @Test
  void acceptsTheFirstAndLastPortAndRefusesOneBeyondEither() {
    accepted(bytes(server("1", "k")));
    accepted(bytes(server("65535", "k")));
    assertSchema(server("0", "k"));
    assertSchema(server("65536", "k"));
  }

  @Test
  void refusesAKeyWithACharacterOutsideItsPattern() {
    assertSchema(server("25575", "a b"));
    assertSchema(server("25575", ""));
    assertSchema(server("25575", "=a"));
  }

  @Test
  void refusesASiteThatIsNotAnAbsolutePathAndAServerWithNoSite() {
    assertSchema("{\"main\":{\"key\":\"k\",\"port\":1,\"sandbox\":false,\"sites\":[\"harbor\"]}}");
    assertSchema("{\"main\":{\"key\":\"k\",\"port\":1,\"sandbox\":false,\"sites\":[]}}");
    accepted(
        bytes(
            "{\"main\":{\"key\":\"k\",\"port\":1,\"sandbox\":false,\"sites\":[\"C:\\\\sites\\\\harbor\"]}}"));
  }

  @Test
  void refusesAServerNameOutsideItsPatternAndAFileThatIsNotAnObject() {
    assertSchema("{\"Main\":{\"key\":\"k\",\"port\":1,\"sandbox\":false," + SITES + "}}");
    assertSchema("[]");
    assertSchema("{\"main\":{\"key\":\"k\",\"port\":1,\"sandbox\":\"no\"," + SITES + "}}");
  }

  @Test
  void refusesAPortWrittenAsAFractionAtTheValueStage() {
    assertEquals(Cause.NOT_A_VALUE, refused(bytes(server("25575.0", "k"))).refusal().cause());
  }

  @Test
  void aKeyInTheWrongPlaceIsNotQuoted() {
    String rest = "\"port\":1,\"sandbox\":true,\"sites\":[\"/srv/hall\"]";
    for (String file :
        List.of(
            "{\"main\":{\"key\":98765SECRET," + rest + "}}",
            "{\"main\":{\"key\":98765432109876543210123," + rest + "}}",
            "{\"main\":{\"key\":\"98765 SECRET\"," + rest + "}}",
            "{\"main\":{\"key\":\"k\",\"98765SECRET\":\"\"," + rest + "}}",
            "{\"98765SECRET\":{\"key\":\"k\"," + rest + "}}",
            "{\"98765SECRET\":1}")) {
      String reason = refused(bytes(file)).refusal().reason();

      assertFalse(reason.contains("98765"), reason);
    }
  }

  @Test
  void onlyARefusedConnectionShowsThatNoServerIsThere() {
    assertEquals(
        Optional.of(EngineIoException.Setup.SYNC_SERVER),
        SyncClient.unanswered("address", new ConnectException()).missing());
    assertEquals(
        Optional.empty(),
        SyncClient.unanswered("address", new HttpTimeoutException("no answer")).missing());
  }

  @Test
  void aServerNameIsALowercaseLetterThenAtMost63LettersDigitsUnderscoresAndHyphens() {
    accepted(bytes(named("a".repeat(64))));
    accepted(bytes(named("a_b-9")));
    assertSchema(named("a".repeat(65)));
    assertSchema(named("1main"));
    assertSchema(named("_main"));
    assertSchema(named("ma.in"));
    assertSchema(named(""));
  }

  @Test
  void aSiteIsAnAbsolutePathOnEitherSystem() {
    accepted(bytes(sited("/a")));
    accepted(bytes(sited("C:/a")));
    accepted(bytes(sited("c:\\\\a")));
    assertSchema(sited("C:relative"));
    assertSchema(sited("sites/a"));
    assertSchema(sited("./a"));
    assertSchema(sited("~/a"));
    assertSchema(sited(""));
  }

  @Test
  void aServerNeedsEachOfItsMembersAndAllowsNoOther() {
    String key = "\"key\":\"k\"";
    String port = "\"port\":1";
    String sandbox = "\"sandbox\":false";

    assertSchema("{\"main\":{" + port + "," + sandbox + "," + SITES + "}}");
    assertSchema("{\"main\":{" + key + "," + sandbox + "," + SITES + "}}");
    assertSchema("{\"main\":{" + key + "," + port + "," + SITES + "}}");
    assertSchema("{\"main\":{" + key + "," + port + "," + sandbox + "}}");
    assertSchema("{\"main\":{" + key + "," + port + "," + sandbox + "," + SITES + ",\"zzz\":1}}");
    assertSchema("{\"main\":{" + key + ",\"port\":\"1\"," + sandbox + "," + SITES + "}}");
    assertSchema("{\"main\":{" + key + "," + port + "," + sandbox + ",\"sites\":\"/a\"}}");
  }

  @Test
  void refusesInvalidMembersInTheirDeclaredOrderRegardlessOfFileOrder() {
    List<InvalidMember> members =
        List.of(
            new InvalidMember("key", "\"a b\"", "must be a key of letters, digits and . _ ~ + / -"),
            new InvalidMember("port", "0", "must be from 1 to 65535"),
            new InvalidMember("sandbox", "\"no\"", "must be a boolean"),
            new InvalidMember("sites", "\"not-an-array\"", "must be an array"));

    for (int first = 0; first < members.size(); first++) {
      for (int second = first + 1; second < members.size(); second++) {
        assertFirstInvalidMember(members.get(first), members.get(second));
      }
    }
  }

  @Test
  void reportsTheFirstMissingMemberBeforeAnUnexpectedMember() {
    var refusal = refused(bytes("{\"main\":{\"zzz\":1}}"));

    assertEquals(Cause.INVALID_MEMBERS, refusal.refusal().cause());
    assertEquals("servers.json /main must have the member key", refusal.refusal().reason());
  }

  @Test
  void lookupKeepsItsFindingCodeCauseAndNamedFilePlace() throws IOException {
    Files.writeString(site.resolve("machine-servers.json"), "{\"main\":{\"zzz\":1}}");

    var refused =
        assertInstanceOf(
            Outcome.Refused.class, ServersFile.find(site, "machine-servers.json", "main"));

    assertEquals(
        List.of(
            new Finding.Plain(
                Code.SERVERS_FILE,
                Cause.INVALID_MEMBERS,
                new Place.WholeFile("machine-servers.json"),
                "",
                "machine-servers.json /main must have the member key")),
        refused.findings());
  }

  @Test
  void lookupReportsAnUnknownServerAtTheCommandLinePath() throws IOException {
    Files.writeString(site.resolve("machine-servers.json"), named("main"));

    var refused =
        assertInstanceOf(
            Outcome.Refused.class, ServersFile.find(site, "machine-servers.json", "missing"));

    assertEquals(
        List.of(
            new Finding.Named(
                Code.UNKNOWN_SERVER,
                Cause.UNKNOWN,
                new Place.WholeFile("machine-servers.json"),
                "missing")),
        refused.findings());
  }

  @Test
  void lookupRefusesAServerWhoseSitesDoNotListTheSiteDirectory() throws IOException {
    Path other = site.resolveSibling("other-" + site.getFileName());
    write(
        "machine-servers.json",
        listed(
            "main",
            JsonPaths.inString(other.toString()),
            JsonPaths.inString(site.getParent().toString()),
            JsonPaths.inString(site.resolve("sub").toString())));

    var refused =
        assertInstanceOf(
            Outcome.Refused.class, ServersFile.find(site, "machine-servers.json", "main"));

    assertEquals(
        List.of(
            new Finding.Named(
                Code.UNKNOWN_SERVER,
                Cause.SITE_NOT_LISTED,
                new Place.WholeFile("machine-servers.json"),
                "main")),
        refused.findings());
  }

  @Test
  void lookupComparesTheListedSiteAsAnAbsoluteNormalizedPath() throws IOException {
    String spelled = site.getParent() + "/./" + site.getFileName() + "/sub/..//";
    write("machine-servers.json", listed("main", "/nowhere", JsonPaths.inString(spelled)));

    String servers = site.resolve("machine-servers.json").toString();

    assertInstanceOf(Outcome.Done.class, ServersFile.find(site, servers, "main"));
    assertInstanceOf(
        Outcome.Done.class, ServersFile.find(site.resolve("sub").resolve(".."), servers, "main"));
  }

  @Test
  void lookupTakesARelativeSiteDirectoryAsTheAbsolutePathItNames() throws IOException {
    Path here = Path.of("").toAbsolutePath();
    write("machine-servers.json", listed("main", JsonPaths.inString(here.toString())));
    String servers = site.resolve("machine-servers.json").toString();

    assertInstanceOf(Outcome.Done.class, ServersFile.find(Path.of(""), servers, "main"));
  }

  @Test
  void lookupDoesNotResolveASymbolicLinkInTheListedSite() throws IOException {
    Path real = Files.createDirectory(site.resolve("real"));
    Path link = Files.createSymbolicLink(site.resolve("link"), real);
    write("machine-servers.json", listed("main", JsonPaths.inString(link.toString())));

    String servers = site.resolve("machine-servers.json").toString();

    assertInstanceOf(Outcome.Refused.class, ServersFile.find(real, servers, "main"));
    assertInstanceOf(Outcome.Done.class, ServersFile.find(link, servers, "main"));
  }

  @Test
  void aListedSiteOfAnotherSystemNeverNamesTheSiteDirectory() throws IOException {
    write("machine-servers.json", listed("main", "C:\\\\sites\\\\harbor"));

    assertInstanceOf(Outcome.Refused.class, ServersFile.find(site, "machine-servers.json", "main"));
  }

  @Test
  void aListedSiteThatNoPathCanNameServesNothingAndDoesNotStopTheOthers() throws IOException {
    write("machine-servers.json", listed("main", "/a\\u0000b"));
    assertInstanceOf(Outcome.Refused.class, ServersFile.find(site, "machine-servers.json", "main"));

    write(
        "machine-servers.json", listed("main", "/a\\u0000b", JsonPaths.inString(site.toString())));
    assertInstanceOf(Outcome.Done.class, ServersFile.find(site, "machine-servers.json", "main"));
  }

  @Test
  void lookupPreservesTheCommandLinePathOnIoFailure() {
    var failure =
        assertThrows(
            EngineIoException.class,
            () -> ServersFile.find(site, "config/missing-servers.json", "main"));

    assertEquals("config/missing-servers.json", failure.path());
    assertEquals("reading the file failed: NoSuchFileException", failure.getMessage());
    assertInstanceOf(IOException.class, failure.getCause());
    assertEquals(Optional.of(EngineIoException.Setup.SERVERS_FILE), failure.missing());
  }

  @Test
  void aFileThatIsThereButCannotBeReadIsNotReportedAsMissing() throws IOException {
    Files.createDirectory(site.resolve("servers.json"));

    var failure =
        assertThrows(EngineIoException.class, () -> ServersFile.find(site, "servers.json", "main"));

    assertEquals(Optional.empty(), failure.missing());
  }

  private static String named(String name) {
    return "{\"" + name + "\":{\"key\":\"k\",\"port\":1,\"sandbox\":false," + SITES + "}}";
  }

  private static String listing(String... sites) {
    var quoted = new ArrayList<String>();
    for (String listed : sites) {
      quoted.add('"' + listed + '"');
    }

    return "\"sites\":[" + String.join(",", quoted) + "]";
  }

  private static String listed(String name, String... sites) {
    return "{\"" + name + "\":{\"key\":\"k\",\"port\":1,\"sandbox\":false," + listing(sites) + "}}";
  }

  private static String sited(String site) {
    return "{\"main\":{\"key\":\"k\",\"port\":1,\"sandbox\":false,\"sites\":[\"" + site + "\"]}}";
  }

  private static void assertSchema(String file) {
    assertEquals(Cause.INVALID_MEMBERS, refused(bytes(file)).refusal().cause(), file);
  }

  /// Checks that the earlier declared member refuses before the later member, whatever their order
  /// in the file.
  private static void assertFirstInvalidMember(InvalidMember first, InvalidMember second) {
    var server = new StringBuilder("{\"main\":{");
    server.append(member(second)).append(',').append(member(first));
    for (String name : List.of("key", "port", "sandbox", "sites")) {
      if (!name.equals(first.name()) && !name.equals(second.name())) {
        server.append(',').append('\"').append(name).append("\":").append(validValue(name));
      }
    }
    server.append("}}");

    var refusal = refused(bytes(server.toString())).refusal();

    assertEquals(Cause.INVALID_MEMBERS, refusal.cause());
    assertEquals("servers.json /main/" + first.name() + " " + first.rule(), refusal.reason());
  }

  private static String member(InvalidMember member) {
    return "\"" + member.name() + "\":" + member.value();
  }

  private static String validValue(String name) {
    return switch (name) {
      case "key" -> "\"k\"";
      case "port" -> "1";
      case "sandbox" -> "false";
      case "sites" -> "[\"/home/maintainer/sites/harbor\"]";
      default -> throw new AssertionError(name);
    };
  }

  private static Servers.Accepted accepted(byte[] file) {
    var result = Servers.read(file);

    return switch (result) {
      case org.assemblyengine.engine.reader.Reading.Accepted<Servers.Accepted> accepted ->
          accepted.value();
      case org.assemblyengine.engine.reader.Reading.Refused<Servers.Accepted> refused ->
          throw new AssertionError(refused.refusal().reason());
    };
  }

  private static org.assemblyengine.engine.reader.Reading.Refused<Servers.Accepted> refused(
      byte[] file) {
    var result = Servers.read(file);

    return switch (result) {
      case org.assemblyengine.engine.reader.Reading.Refused<Servers.Accepted> refused -> refused;
      case org.assemblyengine.engine.reader.Reading.Accepted<Servers.Accepted> accepted ->
          throw new AssertionError(accepted.value());
    };
  }

  private static String server(String port, String key) {
    return "{\"main\":{\"key\":\""
        + key
        + "\",\"port\":"
        + port
        + ",\"sandbox\":false,"
        + SITES
        + "}}";
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private void write(String path, String contents) {
    try {
      Files.writeString(site.resolve(path), contents);
    } catch (IOException e) {
      throw new AssertionError(e);
    }
  }
}
