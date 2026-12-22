package org.assemblyengine.engine.plan.element;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.read.Read;
import org.junit.jupiter.api.Test;

/// Pins the digest of an element over the engine's reader: what the bytes of a digest are, what the
/// text of a member leaves out, which files the digest of a named element covers, and the
/// exceptions of the reads. The conformance run shows the same cases from the fixtures.
class DigestsTest {
  private static final String COMPONENT = "fixture.routes";
  private static final Name WIDTH = new Name("width");
  private static final Name POINTS = new Name("points");
  private static final Name AFTER = new Name("after");
  private static final Name ARMS = new Name("arms");
  private static final Name SOLVED = new Name("solved");
  private static final Name NOBODY = new Name("nobody");
  private static final Name LEVEL = new Name("level");
  private static final RoleName FRAME = new RoleName("shapes:frame");
  private static final String SITE =
      "site test { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = [\""
          + COMPONENT
          + "\"] }\n";
  private static final String LIBRARY =
      ".ae/libraries/f6b7574e773b0a7a5df496c2a69e3404dbc4146093061b206d77573e0f40df82";

  private static final List<Member> MEMBERS =
      List.of(
          Member.required(WIDTH, Member.Type.INTEGER),
          Member.optional(POINTS, Member.Type.POSITIONS),
          Member.optional(AFTER, Member.Type.ELEMENT),
          Member.optional(ARMS, Member.Type.ELEMENTS),
          Member.optional(SOLVED, Member.Type.DATA_FILE));
  private static final List<Read> READS =
      List.of(new Read.OfDigest(AFTER), new Read.OfDigest(ARMS));

  private static Kinds kinds(Map<String, List<String>> libraries) {
    var members = new TreeMap<String, Kinds.Declared>();
    members.put("width", Kinds.Declared.required(Kinds.Type.INTEGER));
    members.put(
        "points", new Kinds.Declared(Kinds.Type.POSITIONS, true, List.of(), List.of(), false));
    members.put("after", new Kinds.Declared(Kinds.Type.ELEMENT, true, List.of(), List.of(), false));
    members.put("arms", new Kinds.Declared(Kinds.Type.ELEMENTS, true, List.of(), List.of(), false));
    members.put(
        "solved", new Kinds.Declared(Kinds.Type.DATA_FILE, true, List.of(), List.of(), false));
    return new Kinds(
        Map.of(COMPONENT, Map.of("route", members, "lane", members)), Map.of(), libraries);
  }

  /// A site of the design, whose data files are the given ones by path relative to the site.
  private static Site site(String design, Map<String, String> data) {
    var files = new HashMap<String, byte[]>();
    files.put("site.ae", SITE.getBytes(StandardCharsets.UTF_8));
    files.put("design.ae", design.getBytes(StandardCharsets.UTF_8));
    data.forEach((path, content) -> files.put(path, content.getBytes(StandardCharsets.UTF_8)));

    Outcome<Site> compiled = TestSites.compile(files, kinds(Map.of()));
    return (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
  }

  private static Site site(String design) {
    return site(design, Map.of());
  }

  private static Map<String, byte[]> bytes(Map<String, String> data) {
    var bytes = new TreeMap<String, byte[]>();
    data.forEach((path, content) -> bytes.put(path, content.getBytes(StandardCharsets.UTF_8)));
    return bytes;
  }

  private static Digests digests(Site site, Map<String, String> data) {
    return new Digests(site.extensions(), bytes(data));
  }

  private static Site.Extension element(Site site, String name) {
    return site.extensions().stream()
        .filter(extension -> extension.name().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static ElementBlock block(Site site, String name, Map<String, String> data) {
    return ElementBlock.ofRule(
        element(site, name), MEMBERS, READS, digests(site, data), bytes(data));
  }

  private static byte[] sha256(String json) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(json.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  private static byte[] read(ByteBuffer buffer) {
    byte[] out = new byte[buffer.remaining()];
    buffer.get(out);
    return out;
  }

  @Test
  void theOwnDigestIsTheSha256OfTheCanonicalJsonOfTheTextsOfTheMembers() {
    Site site = site("route a {\n  width = 4\n  points = [[1, 2, 3], [4, 5, 6]]\n}\n");

    byte[] expected =
        sha256(
            "{\"members\":{\"points\":\"  points = [[1, 2, 3], [4, 5, 6]]\\n\","
                + "\"width\":\"  width = 4\\n\"}}");

    assertArrayEquals(expected, read(block(site, "a", Map.of()).digest()));
  }

  @Test
  void theNamedDigestHoldsTheFingerprintOfEachDataFileAndIsNotTheOwnDigest() {
    Map<String, String> data = Map.of("data/route.bin", "solved bytes");
    Site site = site("route a {\n  width = 4\n  solved = \"route.bin\"\n}\n", data);
    String fingerprint = Fingerprint.of("solved bytes".getBytes(StandardCharsets.UTF_8)).text();

    byte[] named = new Digests(site.extensions(), bytes(data)).named("a");

    assertArrayEquals(
        sha256(
            "{\"data_files\":{\"solved\":\""
                + fingerprint
                + "\"},\"members\":{\"width\":\"  width = 4\\n\"}}"),
        named);
    // The own digest leaves the file out, name, path and bytes.
    assertArrayEquals(
        sha256("{\"members\":{\"width\":\"  width = 4\\n\"}}"),
        new Digests(site.extensions(), bytes(data)).own("a"));
  }

  @Test
  void theNamedDigestIsWorkedOutAgainFromTheMemberTextsAndOtherFileBytes() {
    Map<String, String> data = Map.of("data/route.bin", "solved bytes");
    Site site = site("route a {\n  width = 4\n  solved = \"route.bin\"\n}\n", data);
    var digests = new Digests(site.extensions(), bytes(data));

    byte[] texts = digests.memberTexts("a");
    byte[] same = Digests.named(texts, Map.of("solved", bytes(data).get("data/route.bin")));
    byte[] other = Digests.named(texts, Map.of("solved", new byte[] {1}));

    assertArrayEquals(digests.named("a"), same);
    assertFalse(Arrays.equals(same, other));
  }

  @Test
  void aNamedDigestWithNoDataFilesHoldsAnEmptyObjectForThem() {
    Site site = site("route a {\n  width = 4\n}\n");

    assertArrayEquals(
        sha256("{\"data_files\":{},\"members\":{\"width\":\"  width = 4\\n\"}}"),
        digests(site, Map.of()).named("a"));
  }

  @Test
  void aDigestIgnoresCommentsLayoutTheOrderOfMembersTheNameAndTheKind() {
    Site site =
        site(
            """
            # a comment before
            route a {
              width = 4
              # a comment between
              points = [[1, 2, 3], [4, 5, 6]]
            }

            lane b {
              points = [ [1, 2, 3],
                         [4, 5, 6] ]
              width   =   4
            }
            """);
    Digests digests = digests(site, Map.of());

    assertArrayEquals(digests.own("a"), digests.own("b"));
    assertArrayEquals(digests.named("a"), digests.named("b"));
  }

  @Test
  void aLongListOfPositionsIsOneLineWhateverItsLength() {
    String items = "[-1021, 64, -3130], [-940, 71, -2900], [-873, 74, -2744], [-801, 70, -2655]";
    Site site =
        site(
            "route a {\n  width = 4\n  points = ["
                + items
                + ", [-724, 66, -2590], [-650, 63, -2512]]\n}\n");

    assertEquals(
        "  points = [" + items + ", [-724, 66, -2590], [-650, 63, -2512]]\n",
        element(site, "a").texts().get("points"));
  }

  @Test
  void aChangedAddedOrRemovedMemberChangesTheDigestAndAnElementNamedInAMemberIsCoveredAsText() {
    Site site =
        site(
            """
            route a { width = 4 }
            route b { width = 5 }
            route c { width = 4 points = [[1, 2, 3]] }
            route d { width = 4 after = a }
            route e { width = 4 after = b }
            """);
    Digests digests = digests(site, Map.of());

    for (String other : List.of("b", "c", "d")) {
      assertFalse(Arrays.equals(digests.own("a"), digests.own(other)), other);
    }
    // The text names another element, so the digest changes with the name.
    assertFalse(Arrays.equals(digests.own("d"), digests.own("e")));
  }

  @Test
  void aLocalNameIsCoveredAsTextByItsOwnElementsDigest() {
    var members = new TreeMap<String, Kinds.Declared>();
    members.put("main", new Kinds.Declared(Kinds.Type.NAME, false, List.of(), List.of(), false));
    var kinds = new Kinds(Map.of(COMPONENT, Map.of("route", members)), Map.of(), Map.of());
    // Each name is spelled as the other element is, which would be a cycle of references.
    String design = "route a { main = b }\nroute b { main = a }\nroute c { main = a }\n";

    Outcome<Site> compiled =
        TestSites.compile(
            Map.of(
                "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
                "design.ae", design.getBytes(StandardCharsets.UTF_8)),
            kinds);
    Site site = (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
    Digests digests = digests(site, Map.of());

    assertFalse(Arrays.equals(digests.own("a"), digests.own("b")));
    assertArrayEquals(digests.own("b"), digests.own("c"));
  }

  @Test
  void theDigestOfANamedElementChangesWithTheBytesOfAFileAndNotWithItsPath() {
    String design = "route a {\n  width = 4\n  solved = \"%s\"\n}\n";
    Map<String, String> first = Map.of("data/one.bin", "same bytes");
    Map<String, String> moved = Map.of("data/two.bin", "same bytes");
    Map<String, String> changed = Map.of("data/one.bin", "other bytes");

    byte[] before = digests(site(design.formatted("one.bin"), first), first).named("a");
    byte[] afterMove = digests(site(design.formatted("two.bin"), moved), moved).named("a");
    byte[] afterChange = digests(site(design.formatted("one.bin"), changed), changed).named("a");

    assertArrayEquals(before, afterMove);
    assertFalse(Arrays.equals(before, afterChange));
  }

  @Test
  void aFileThatChangesAfterThePlanReadItChangesNoDigest() {
    Map<String, String> data = Map.of("data/one.bin", "bytes");
    Site site = site("route a {\n  width = 4\n  solved = \"one.bin\"\n}\n", data);
    var held = new TreeMap<>(bytes(data));
    Digests digests = new Digests(site.extensions(), held);

    byte[] first = digests.named("a");
    held.put("data/one.bin", "changed".getBytes(StandardCharsets.UTF_8));

    assertArrayEquals(first, digests.named("a"));
  }

  @Test
  void aLibraryElementsDataFileIsTheOneUnderTheLibrarysData() {
    String path = LIBRARY + "/data/route.bin";
    var files = new HashMap<String, byte[]>();
    files.put("site.ae", SITE.getBytes(StandardCharsets.UTF_8));
    files.put("design.ae", "route a {\n  width = 4\n}\n".getBytes(StandardCharsets.UTF_8));
    files.put(
        LIBRARY + "/lib.ae",
        "route b {\n  width = 4\n  solved = \"route.bin\"\n}\n".getBytes(StandardCharsets.UTF_8));
    files.put(path, "library bytes".getBytes(StandardCharsets.UTF_8));
    files.put("data/route.bin", "the site's own file".getBytes(StandardCharsets.UTF_8));

    Outcome<Site> compiled = TestSites.compile(files, kinds(Map.of(LIBRARY, List.of(COMPONENT))));
    Site site = (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
    String fingerprint = Fingerprint.of("library bytes".getBytes(StandardCharsets.UTF_8)).text();

    byte[] named =
        new Digests(
                site.extensions(), Map.of(path, "library bytes".getBytes(StandardCharsets.UTF_8)))
            .named("b");

    assertArrayEquals(
        sha256(
            "{\"data_files\":{\"solved\":\""
                + fingerprint
                + "\"},\"members\":{\"width\":\"  width = 4\\n\"}}"),
        named);
  }

  /// The named digest of a site's element that names `route.bin` of the library `fixture.halls`,
  /// with the library locked at a directory and its file holding the given bytes.
  private static byte[] namedFromLibrary(String directory, String content) {
    var files = new HashMap<String, byte[]>();
    files.put("site.ae", SITE.getBytes(StandardCharsets.UTF_8));
    files.put(
        "design.ae",
        "route a {\n  width = 4\n  solved = \"fixture.halls:route.bin\"\n}\n"
            .getBytes(StandardCharsets.UTF_8));
    Map<String, String> data = Map.of(directory + "/data/route.bin", content);
    files.putAll(bytes(data));
    Kinds site = kinds(Map.of());
    var locked =
        new Kinds(
            site.components(),
            site.roles(),
            Map.of(directory, List.of()),
            site.groups(),
            Map.of("fixture.halls", directory));

    Outcome<Site> compiled = TestSites.compile(files, locked);
    Site bound = (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
    return digests(bound, data).named("a");
  }

  @Test
  void aLibrarysFileIsCoveredByItsBytesAndNotByItsLibrarysVersion() {
    String upgraded = ".ae/libraries/" + "0".repeat(64);
    Map<String, String> own = Map.of("data/route.bin", "library bytes");
    Site siteOwn = site("route a {\n  width = 4\n  solved = \"route.bin\"\n}\n", own);

    byte[] before = namedFromLibrary(LIBRARY, "library bytes");

    assertArrayEquals(before, namedFromLibrary(upgraded, "library bytes"));
    assertArrayEquals(before, digests(siteOwn, own).named("a"));
    assertFalse(Arrays.equals(before, namedFromLibrary(upgraded, "other bytes")));
  }

  @Test
  void aDigestIsA32ByteReadOnlyBufferAtPositionZeroAndEachCallGivesANewOne() {
    Site site = site("route a { width = 4 after = b }\nroute b { width = 5 }\n");
    ElementBlock a = block(site, "a", Map.of());

    for (ByteBuffer buffer : List.of(a.digest(), a.digestOf(AFTER))) {
      assertTrue(buffer.isReadOnly());
      assertEquals(0, buffer.position());
      assertEquals(32, buffer.remaining());
    }

    ByteBuffer first = a.digest();
    first.get();
    first.get();
    assertEquals(32, a.digest().remaining());
    assertEquals(32, a.digestOf(AFTER).remaining());
    ByteBuffer named = a.digestOf(AFTER);
    named.get();
    assertEquals(32, a.digestOf(AFTER).remaining());
    assertThrows(java.nio.ReadOnlyBufferException.class, () -> a.digest().put((byte) 1));
  }

  @Test
  void theDigestOfANamedElementIsTheNamedDigestOfThatElement() {
    Site site = site("route a { width = 4 after = b }\nroute b { width = 5 }\n");
    Digests digests = digests(site, Map.of());

    assertArrayEquals(digests.named("b"), read(block(site, "a", Map.of()).digestOf(AFTER)));
    assertFalse(Arrays.equals(digests.own("b"), read(block(site, "a", Map.of()).digestOf(AFTER))));
  }

  @Test
  void aDigestReadThrowsTheExceptionsOfItsContractInOrder() {
    Site site =
        site("route a { width = 4 after = b }\nroute b { width = 5 }\nroute c { width = 6 }\n");
    ElementBlock a = block(site, "a", Map.of());
    ElementBlock b = block(site, "b", Map.of());

    assertThrows(NullPointerException.class, () -> a.digestOf(null));
    assertThrows(NullPointerException.class, () -> a.digestOf(null, 0));
    // No digest read is declared through these members.
    assertThrows(IllegalArgumentException.class, () -> a.digestOf(WIDTH));
    assertThrows(IllegalArgumentException.class, () -> a.digestOf(NOBODY));
    // A member that holds one name takes no index, whether the block holds it or not.
    assertThrows(IllegalArgumentException.class, () -> a.digestOf(AFTER, 0));
    assertThrows(IllegalArgumentException.class, () -> b.digestOf(AFTER, 0));
    // The block leaves an optional member out.
    assertThrows(IllegalStateException.class, () -> b.digestOf(AFTER));
  }

  @Test
  void aReadOfAnotherKindThroughAMemberIsNoDigestReadThroughIt() {
    Site site = site("route a { width = 4 after = b arms = [b] }\nroute b { width = 5 }\n");
    var reads =
        new ElementBlock.Reads(
            List.of(new Read.OfFeature(AFTER, LEVEL), new Read.OfFeature(ARMS, LEVEL)),
            Map.of(),
            Map.of(),
            Map.of(),
            new ReadLog());
    var a = new ElementBlock(element(site, "a"), MEMBERS, reads, Map.of(), digests(site, Map.of()));

    // The kind reads a feature through each member and a digest through neither.
    assertThrows(IllegalArgumentException.class, () -> a.digestOf(AFTER));
    assertThrows(IllegalArgumentException.class, () -> a.digestOf(ARMS, 0));
    assertFalse(a.reads().log().refused());
  }

  @Test
  void aRuleThatReadsAFeatureOrAFacetThroughADeclaredReadStillGetsAnArgumentError() {
    Site site = site("route a { width = 4 after = b arms = [b] }\nroute b { width = 5 }\n");
    Digests digests = digests(site, Map.of());
    // The kind declares reads of every sort through both members, as a lowerer may read them.
    var declared =
        List.<Read>of(
            new Read.OfDigest(AFTER),
            new Read.OfDigest(ARMS),
            new Read.OfFeature(AFTER, LEVEL),
            new Read.OfFeature(ARMS, LEVEL),
            new Read.OfFacet(AFTER, FRAME),
            new Read.OfFacet(ARMS, FRAME),
            new Read.OfComposedFacet(AFTER, FRAME),
            new Read.OfComposedFacet(ARMS, FRAME));
    ElementBlock a = ElementBlock.ofRule(element(site, "a"), MEMBERS, declared, digests, Map.of());

    // Only a lowerer is served these, since an element a rule sees waits for no other.
    assertThrows(IllegalArgumentException.class, () -> a.feature(AFTER, LEVEL));
    assertThrows(IllegalArgumentException.class, () -> a.feature(ARMS, 0, LEVEL));
    assertThrows(IllegalArgumentException.class, () -> a.facet(AFTER, FRAME));
    assertThrows(IllegalArgumentException.class, () -> a.facet(ARMS, 0, FRAME));
    assertThrows(IllegalArgumentException.class, () -> a.composedFacet(AFTER, FRAME));
    assertThrows(IllegalArgumentException.class, () -> a.composedFacet(ARMS, 0, FRAME));
    assertArrayEquals(digests.named("b"), read(a.digestOf(AFTER)));
    assertArrayEquals(digests.named("b"), read(a.digestOf(ARMS, 0)));
  }

  private static final String LISTS =
      """
      route a { width = 4 arms = [b, c, d, b] }
      route b { width = 5 }
      route c { width = 6 }
      route d { width = 7 }
      route e { width = 8 arms = [] }
      """;

  @Test
  void aListIsReadAtAnIndexAndEachIndexGivesTheDigestOfItsOwnName() {
    Site site = site(LISTS);
    Digests digests = digests(site, Map.of());
    ElementBlock a = block(site, "a", Map.of());

    // The names differ, so a read of the wrong index, of the first name only or of the last name
    // only gives another digest; a name the list holds twice gives one digest at both indexes.
    assertArrayEquals(digests.named("b"), read(a.digestOf(ARMS, 0)));
    assertArrayEquals(digests.named("c"), read(a.digestOf(ARMS, 1)));
    assertArrayEquals(digests.named("d"), read(a.digestOf(ARMS, 2)));
    assertArrayEquals(digests.named("b"), read(a.digestOf(ARMS, 3)));
    assertFalse(Arrays.equals(digests.named("c"), digests.named("d")));
    assertFalse(Arrays.equals(digests.named("b"), digests.named("c")));
  }

  @Test
  void aListReadThrowsTheExceptionsOfItsContractInOrder() {
    Site site = site(LISTS);
    ElementBlock a = block(site, "a", Map.of());
    ElementBlock b = block(site, "b", Map.of());
    ElementBlock e = block(site, "e", Map.of());

    // A list takes an index, and an index below the count.
    assertThrows(IllegalArgumentException.class, () -> a.digestOf(ARMS));
    assertThrows(IllegalArgumentException.class, () -> a.digestOf(ARMS, -1));
    assertThrows(IllegalArgumentException.class, () -> a.digestOf(ARMS, 4));
    assertThrows(IllegalArgumentException.class, () -> e.digestOf(ARMS, 0));
    // The block leaves the list out: the state comes before the index, however far it is.
    assertThrows(IllegalStateException.class, () -> b.digestOf(ARMS, 0));
    assertThrows(IllegalStateException.class, () -> b.digestOf(ARMS, 99));
    assertThrows(IllegalStateException.class, () -> b.digestOf(ARMS, -1));
    // A call that is wrong in another way refuses nothing, since it comes first.
    assertThrows(IllegalArgumentException.class, () -> b.digestOf(ARMS));
    assertThrows(IllegalArgumentException.class, () -> b.digestOf(AFTER, 0));
  }

  @Test
  void aReadThroughAMemberTheBlockLeavesOutRefusesTheElement() {
    Site site = site(LISTS);
    var calls = new LinkedHashMap<String, Function<ElementBlock, ByteBuffer>>();
    calls.put("an element", block -> block.digestOf(AFTER));
    calls.put("a list at 0", block -> block.digestOf(ARMS, 0));
    calls.put("a list at 99", block -> block.digestOf(ARMS, 99));

    calls.forEach((name, call) -> {
      ElementBlock b = block(site, "b", Map.of());

      assertFalse(b.reads().log().refused(), name);
      assertThrows(IllegalStateException.class, () -> call.apply(b), name);
      assertTrue(b.reads().log().refused(), name);
    });
  }

  @Test
  void aCallThatIsWrongInAnotherWayRefusesNothing() {
    Site site = site(LISTS);
    var calls = new LinkedHashMap<String, Function<ElementBlock, ByteBuffer>>();
    calls.put("a list without an index", block -> block.digestOf(ARMS));
    calls.put("an element with an index", block -> block.digestOf(AFTER, 0));
    calls.put("a member no read goes through", block -> block.digestOf(WIDTH));
    calls.put("a member the kind does not declare", block -> block.digestOf(NOBODY));
    calls.put("a null name", block -> block.digestOf(null));

    calls.forEach((name, call) -> {
      ElementBlock b = block(site, "b", Map.of());

      assertThrows(RuntimeException.class, () -> call.apply(b), name);
      assertFalse(b.reads().log().refused(), name);
    });
  }
}
