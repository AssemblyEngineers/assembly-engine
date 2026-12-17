package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.ModelHash;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.store.StoredNames;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the data files: what a lowerer gets from `dataFile`, that a plan reads each named file once
/// and covers the same bytes in its model hash, and the manifest's `data_files`, over the lowering
/// fixtures' component, and the findings of a path that cannot be used. The conformance cases show
/// the same through the jar.
class DataFileTest {
  private static final int FIRST_READER_INDEX = 0;
  private static final int SECOND_READER_INDEX = 1;
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final Path BASE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "lowering", "base", "site");
  private static final String LIBRARY =
      ".ae/libraries/f6b7574e773b0a7a5df496c2a69e3404dbc4146093061b206d77573e0f40df82";
  private static final String LIBRARY_DATA = LIBRARY + "/data/tablet.txt";
  private static final String COMPONENT = "fixture.shapes";
  private static final Role BODY =
      new Role(new RoleName("shapes:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Name DATA = new Name("data");
  private static final String READER =
      """
      reader tablet {
        at = {
          min = [2, 0, 2]
          max = [3, 0, 2]
        }
        data = "tablet.txt"
      }
      """;

  @TempDir Path site;

  // A directory beside the site, which a link in the site leads to.
  @TempDir Path outside;

  private void write(String path, String content) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, content, StandardCharsets.UTF_8);
  }

  private void lay() throws IOException {
    try (Stream<Path> walk = Files.walk(BASE)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        Path target = site.resolve(BASE.relativize(file).toString());
        Files.createDirectories(target.getParent());
        Files.write(target, Files.readAllBytes(file));
      }
    }
  }

  private Outcome<Planned> plan() throws Exception {
    return new Planner(site, BUILD).plan(stored(".ae/snapshots"), stored(".ae/registry"));
  }

  private DigestPrefix stored(String directory) throws IOException {
    return StoredNames.selector(site.resolve(directory));
  }

  private PlanReading.Accepted accepted(String planId) throws Exception {
    return switch (PlanReader.read(site, planId)) {
      case org.assemblyengine.engine.reader.Reading.Accepted(var value) -> value;
      case org.assemblyengine.engine.reader.Reading.Refused(var refusal) ->
          throw new AssertionError(refusal);
    };
  }

  private String planned() throws Exception {
    return ((Outcome.Done<Planned>) plan()).value().planId();
  }

  // A site of the lowering fixtures' base with the reader element and its data files.
  private void readerSite(String tablet) throws IOException {
    lay();

    write("reader.ae", READER);
    write("data/tablet.txt", tablet);
    write("data/spare.txt", "no member names this file\n");
  }

  @Test
  void aPlanListsTheDataFilesAMemberNamesAndItsModelHashCoversThemAsBytes() throws Exception {
    readerSite("a tablet that picks stone\n");

    PlanReading.Accepted plan = accepted(planned());

    assertEquals(List.of("data/tablet.txt"), plan.dataFiles());
    // The hash the check computes from the manifest's list is the plan's `model`,
    // which covers the file and no other file under `data/`.
    assertEquals(plan.origin().model(), ModelHash.read(site, plan.dataFiles()).orElseThrow());
    assertNotEquals(plan.origin().model(), ModelHash.read(site).orElseThrow());
  }

  // An element of a library reads the file under the
  // library's `data/`, the manifest lists that path, and the model hash the check computes from the
  // list is the plan's `model`.
  @Test
  void aLibraryElementReadsItsLibrarysDataFileAndThePlanListsThatPath() throws Exception {
    layLibrary();

    String first = planned();

    assertEquals(List.of(LIBRARY_DATA), accepted(first).dataFiles());
    assertEquals(
        accepted(first).origin().model(),
        ModelHash.read(site, List.of(LIBRARY_DATA)).orElseThrow());

    // The site's own `data/tablet.txt` is not what the element names, so changing it changes
    // nothing. The library's file is covered by the library's locked fingerprint.
    write("data/tablet.txt", "a changed tablet\n");
    assertEquals(first, planned());
  }

  // The library's directory is followed when it is a link, as the library's design
  // files are, so its data file is read, listed and hashed as it is from a plain directory.
  @Test
  void aLibraryReachedThroughALinkHasItsDataFiles() throws Exception {
    layLibrary();
    String plain = planned();

    Path directory = site.resolve(LIBRARY);
    Path real = outside.resolve("library");
    Files.move(directory, real);
    Files.createSymbolicLink(directory, real);

    String linked = planned();

    assertEquals(plain, linked);
    assertEquals(List.of(LIBRARY_DATA), accepted(linked).dataFiles());
    assertEquals(
        accepted(linked).origin().model(),
        ModelHash.read(site, List.of(LIBRARY_DATA)).orElseThrow());
  }

  // A link below the library's directory is refused, whether the library's directory
  // is a link or not, and so is a library data file that is not there.
  @Test
  void aLinkBelowALibrarysDirectoryIsNoDataFile() throws Exception {
    layLibrary();
    Path real = outside.resolve("library");
    Files.move(site.resolve(LIBRARY), real);
    Files.createSymbolicLink(site.resolve(LIBRARY), real);
    Files.writeString(outside.resolve("elsewhere.txt"), "a tablet from elsewhere\n");
    Files.createSymbolicLink(real.resolve("data/linked.txt"), outside.resolve("elsewhere.txt"));
    List<String> libraries = List.of(LIBRARY);

    assertTrue(SiteDirectory.isDataFile(site, libraries, LIBRARY_DATA));
    assertFalse(SiteDirectory.isDataFile(site, libraries, LIBRARY + "/data/linked.txt"));
    assertFalse(SiteDirectory.isDataFile(site, libraries, LIBRARY + "/data/gone.txt"));
    assertFalse(
        SiteDirectory.isDataFile(
            site, List.of(".ae/libraries/absent"), ".ae/libraries/absent/data/x"));
  }

  // The lowering fixtures' base site and the library of `data-file-library`, laid in the site.
  private void layLibrary() throws IOException {
    lay();

    Path library = BASE.resolve("../../data-file-library/site");
    try (Stream<Path> walk = Files.walk(library)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        Path target = site.resolve(library.relativize(file).toString());
        Files.createDirectories(target.getParent());
        Files.write(target, Files.readAllBytes(file));
      }
    }
  }

  @Test
  void aChangeToANamedFileChangesThePlanIdAndAChangeToAnUnnamedFileDoesNot() throws Exception {
    readerSite("a tablet that picks stone\n");
    String first = planned();

    write("data/spare.txt", "changed, and no member names it\n");
    write("data/more.txt", "added, and no member names it\n");
    String unnamed = planned();

    // Only the bytes after the first byte differ, so the lowerer gives the same forms and cells.
    write("data/tablet.txt", "a tablet that picks stone, said another way\n");
    String named = planned();

    assertEquals(first, unnamed);
    assertNotEquals(first, named);
    assertEquals(List.of("data/tablet.txt"), accepted(named).dataFiles());
  }

  @Test
  void aSiteThatNamesNoDataFileHasNoDataFilesAndTheModelHashOfItsDesigns() throws Exception {
    lay();
    write(
        "floor.ae",
        """
        cells floor {
          box = {
            min = [0, 0, 0]
            max = [1, 0, 0]
          }
          block = "minecraft:stone"
        }
        """);
    write("data/spare.txt", "no member names this file\n");

    PlanReading.Accepted plan = accepted(planned());

    assertEquals(List.of(), plan.dataFiles());
    assertEquals(plan.origin().model(), ModelHash.read(site).orElseThrow());
    assertFalse(
        Files.readString(site.resolve(".ae/plans/" + plan.planId() + "/manifest.json"))
            .contains("data_files"));
  }

  @Test
  void aPathThatIsMalformedOrNamesNoRegularFileRefusesThePlanWithAnAE2340Finding()
      throws Exception {
    readerSite("a\n");
    Files.createDirectories(site.resolve("data/dir"));

    String[][] cases = {
      {"../tablet.txt", "malformed_path"},
      {"Tablet.txt", "malformed_path"},
      {"gone.txt", "missing"},
      {"dir", "missing"},
    };

    for (String[] bad : cases) {
      write("reader.ae", READER.replace("tablet.txt", bad[0]));

      var refused = (Outcome.Refused<Planned>) plan();

      assertEquals(1, refused.findings().size(), bad[0]);

      Finding finding = refused.findings().getFirst();

      assertEquals("AE2340", finding.code().text(), bad[0]);
      assertEquals(bad[1], finding.cause().text(), bad[0]);
    }
  }

  @Test
  void aSymbolicLinkIsNoRegularFileWhetherItIsTheFileOrADirectoryOnTheWayToIt() throws Exception {
    // A link in `data/` would let the plan depend on bytes the site does not hold.
    readerSite("a\n");
    Files.writeString(outside.resolve("tablet.txt"), "a, from outside the site\n");
    Files.createSymbolicLink(site.resolve("data/linked.txt"), outside.resolve("tablet.txt"));
    Files.createSymbolicLink(site.resolve("data/linkdir"), outside);

    for (String linked : List.of("linked.txt", "linkdir/tablet.txt", "linkdir")) {
      write("reader.ae", READER.replace("tablet.txt", linked));

      var refused = (Outcome.Refused<Planned>) plan();

      assertEquals(1, refused.findings().size(), linked);
      assertEquals("AE2340", refused.findings().getFirst().code().text(), linked);
      assertEquals("missing", refused.findings().getFirst().cause().text(), linked);
    }

    // The same files are no data files to the check either.
    assertEquals(Optional.empty(), ModelHash.read(site, List.of("data/linked.txt")));
    assertEquals(Optional.empty(), ModelHash.read(site, List.of("data/linkdir/tablet.txt")));

    // A regular file beside them is still one.
    write("reader.ae", READER);
    assertInstanceOf(Outcome.Done.class, plan());
  }

  // An element of the kind `slab` with one member of type `DATA_FILE` named `data`.
  private static Registration reader(Lowerer lowerer) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);

    return new Registration(
        "slab",
        COMPONENT,
        List.of(
            new Member(DATA, Member.Type.DATA_FILE), new Member(new Name("at"), Member.Type.BOX)),
        List.of(),
        List.of(),
        new Lowers.Forms(lowerer),
        roles);
  }

  private static Site siteOfOneReader() {
    var members =
        Map.<String, Site.MemberValue>of(
            "data",
            new Site.MemberValue.DataFileValue("data/tablet.txt"),
            "at",
            new Site.MemberValue.BoxValue(new Box(new Position(0, 0, 0), new Position(0, 0, 0))));
    var element =
        new Site.Extension(
            "slab", new Place.Position("slab.ae", 1, 7), COMPONENT, "slab", members, Map.of());

    return new Site(
        "minecraft:overworld",
        new Box(new Position(0, 0, 0), new Position(7, 7, 7)),
        List.of(),
        List.of(element),
        List.of(),
        List.of());
  }

  @Test
  void aLowererGetsAReadOnlyBufferOfItsOwnOverTheBytesThePlanRead() {
    byte[] bytes = {7, 8, 9};
    var seen = new ArrayList<Object>();
    Lowerer lowerer =
        element -> {
          ByteBuffer first = element.dataFile(DATA);
          ByteBuffer second = element.dataFile(DATA);
          first.get();
          seen.add(first.isReadOnly());
          seen.add(first.remaining());
          // Reading one buffer moves no other.
          seen.add(second.position());
          seen.add(second.remaining());
          // A write is refused, so the bytes the model hash covers stay as they were.
          assertThrows(java.nio.ReadOnlyBufferException.class, () -> second.put((byte) 1));
          assertThrows(java.nio.ReadOnlyBufferException.class, second::array);

          return List.of();
        };

    Lowering.lower(
        List.of(reader(lowerer)),
        new Lowering.Inputs(
            siteOfOneReader(),
            PlanData.airChunk(),
            PlanData.registry(),
            Map.of("data/tablet.txt", bytes),
            Map.of(),
            Map.of()));

    assertEquals(List.of(true, 2, 0, 3), seen);
    // The lowerer cannot change what the model hash covers.
    assertArrayEquals(new byte[] {7, 8, 9}, bytes);
  }

  @Test
  void solvedReadsGiveOnlyPayloadAndRawReadsKeepMagicPrefixedBytes() {
    byte[] context =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"data\",\"protections\":[]}"
            .getBytes(StandardCharsets.UTF_8);
    byte[] file = SolvedData.write(context, new byte[] {7, 8});
    var seen = new ArrayList<ByteBuffer>();
    Lowerer lowerer =
        element -> {
          seen.add(element.dataFile(DATA));
          return List.of();
        };
    var raw = reader(lowerer);
    var solved =
        new Registration(
            "slab",
            COMPONENT,
            List.of(Member.solvedDataFile(DATA), new Member(new Name("at"), Member.Type.BOX)),
            List.of(),
            List.of(),
            new Lowers.Forms(lowerer),
            raw.roles());
    String path = "data/tablet.txt";
    var data =
        new ElementData(
            Map.of(path, file), Map.of(path, SolvedData.read(file).orElseThrow().payload()));
    var inputs =
        new Lowering.Inputs(
            siteOfOneReader(),
            PlanData.airChunk(),
            PlanData.registry(),
            data,
            Map.of(),
            Map.of(),
            GroupSettings.NONE,
            Map.of());
    Lowering.lower(List.of(raw), inputs);
    Lowering.lower(List.of(solved), inputs);
    assertEquals(ByteBuffer.wrap(file), seen.get(FIRST_READER_INDEX));
    assertEquals(ByteBuffer.wrap(new byte[] {7, 8}), seen.get(SECOND_READER_INDEX));
    assertTrue(seen.get(SECOND_READER_INDEX).isReadOnly());
  }

  @Test
  void dataFileRefusesAMemberTheKindDoesNotDeclareOrDeclaresAsAnotherTypeOrANullName() {
    var thrown = new ArrayList<Class<?>>();
    Lowerer lowerer =
        element -> {
          for (Name member : new Name[] {new Name("absent"), new Name("at")}) {
            thrown.add(
                assertThrows(IllegalArgumentException.class, () -> element.dataFile(member))
                    .getClass());
          }

          thrown.add(
              assertThrows(IllegalArgumentException.class, () -> element.box(DATA)).getClass());
          thrown.add(
              assertThrows(NullPointerException.class, () -> element.dataFile(null)).getClass());
          return List.of();
        };

    Lowering.lower(
        List.of(reader(lowerer)),
        new Lowering.Inputs(
            siteOfOneReader(),
            PlanData.airChunk(),
            PlanData.registry(),
            Map.of("data/tablet.txt", new byte[0]),
            Map.of(),
            Map.of()));

    assertEquals(4, thrown.size());
    assertTrue(thrown.contains(NullPointerException.class));
  }

  @Test
  void aLowererWhoseFormsDependOnTheBytesGetsThemAsTheyWereRead() {
    Lowerer lowerer =
        element -> {
          ByteBuffer bytes = element.dataFile(DATA);
          var box = element.box(new Name("at"));

          return List.of(
              new Form.Solid(
                  box,
                  org.assemblyengine.extension.api.lowering.Part.of(
                      BODY,
                      "reader",
                      new org.assemblyengine.extension.api.space.BlockState(
                          bytes.get(0) == 'a' ? "minecraft:stone" : "minecraft:dirt", Map.of()))));
        };

    List<Lowered> stone = lowered(lowerer, "a".getBytes(StandardCharsets.UTF_8));
    List<Lowered> dirt = lowered(lowerer, "b".getBytes(StandardCharsets.UTF_8));

    assertEquals("minecraft:stone", block(stone));
    assertEquals("minecraft:dirt", block(dirt));
  }

  private static List<Lowered> lowered(Lowerer lowerer, byte[] bytes) {
    return Lowering.lower(
        List.of(reader(lowerer)),
        new Lowering.Inputs(
            siteOfOneReader(),
            PlanData.airChunk(),
            PlanData.registry(),
            Map.of("data/tablet.txt", bytes),
            Map.of(),
            Map.of()));
  }

  private static String block(List<Lowered> lowered) {
    var composed = assertInstanceOf(Lowered.Composed.class, lowered.getFirst());

    return composed.cells().get(new Position(0, 0, 0)).block();
  }
}
