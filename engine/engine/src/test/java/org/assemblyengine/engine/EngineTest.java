package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.FormatMode;
import org.assemblyengine.engine.command.Formatted;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what the command line sees of the engine: an operation that is refused gives findings and
/// writes nothing, a file that cannot be read ends it with an [EngineIoException] that names the
/// path, and a digest prefix is refused when it is no prefix.
class EngineTest {
  @TempDir Path site;

  @Test
  void aFormatRefusedForASyntaxFindingGivesItsFindingAndLeavesTheFileAsItWas() throws IOException {
    Path file = site.resolve("site.ae");
    Files.writeString(file, "@@@", StandardCharsets.UTF_8);
    var reached = new ArrayList<List<Integer>>();

    var outcome =
        new Engine(site)
            .format(
                FormatMode.REWRITE,
                List.of(),
                (done, total) -> {
                  reached.add(List.of(done, total));
                });

    var refused = assertInstanceOf(Outcome.Refused.class, outcome);
    assertEquals("AE1001", ((Finding) refused.findings().getFirst()).code().text());
    assertEquals(List.of(List.of(1, 1)), reached);
    assertEquals("@@@", Files.readString(file, StandardCharsets.UTF_8));
  }

  @Test
  void formatReadsEveryFileBeforeRefusingAndWritesNone() throws IOException {
    Path first = site.resolve("a.ae");
    Path last = site.resolve("z.ae");
    Files.writeString(first, "a b {m=1}", StandardCharsets.UTF_8);
    Files.writeString(last, "@@@", StandardCharsets.UTF_8);
    var reached = new ArrayList<List<Integer>>();

    var outcome =
        new Engine(site)
            .format(
                FormatMode.REWRITE, List.of(), (done, total) -> reached.add(List.of(done, total)));

    assertInstanceOf(Outcome.Refused.class, outcome);
    assertEquals(List.of(List.of(1, 2), List.of(2, 2)), reached);
    assertEquals("a b {m=1}", Files.readString(first, StandardCharsets.UTF_8));
    assertEquals("@@@", Files.readString(last, StandardCharsets.UTF_8));
  }

  @Test
  void checkReportsEveryNoncanonicalFileInPathOrder() throws IOException {
    Files.writeString(site.resolve("z.ae"), "z b {m=1}", StandardCharsets.UTF_8);
    Files.writeString(site.resolve("a.ae"), "a b {m=1}", StandardCharsets.UTF_8);

    var refused =
        assertInstanceOf(
            Outcome.Refused.class,
            new Engine(site).format(FormatMode.CHECK, List.of(), (done, total) -> {}));

    assertEquals(
        List.of(
            new Finding.Plain(Code.NOT_CANONICAL, Cause.NOT_CANONICAL, new Place.WholeFile("a.ae")),
            new Finding.Plain(
                Code.NOT_CANONICAL, Cause.NOT_CANONICAL, new Place.WholeFile("z.ae"))),
        refused.findings());
  }

  @Test
  void aSiteWithNoFileGivesAFormattingOfNoFile() throws IOException {
    var outcome = new Engine(site).format(FormatMode.CHECK, List.of(), (done, total) -> {});

    assertEquals(new Outcome.Done<>(new Formatted(0, List.of())), outcome);
  }

  @Test
  void formattingFollowsNoLinkToAKit() throws IOException {
    Path drafts = Files.createDirectories(site.resolve("drafts"));
    Path outside = Files.writeString(drafts.resolve("wall.aekit"), "a b {m=1}");
    Path data = Files.createDirectories(site.resolve("data"));
    Files.createSymbolicLink(data.resolve("file.aekit"), outside);
    Files.createSymbolicLink(data.resolve("directory"), drafts);
    Files.writeString(data.resolve("own.aekit"), "a b {m=1}");

    var outcome = new Engine(site).format(FormatMode.REWRITE, List.of(), (done, total) -> {});

    assertEquals(new Outcome.Done<>(new Formatted(1, List.of("data/own.aekit"))), outcome);
    assertEquals("a b {m=1}", Files.readString(outside));
  }

  @Test
  void aNamedFileThatFormattingTheSiteWouldNotReadIsPassedOver() throws IOException {
    Path drafts = Files.createDirectories(site.resolve("drafts"));
    Path outside = Files.writeString(drafts.resolve("wall.aekit"), "a b {m=1}");
    Files.writeString(site.resolve("a.ae"), "a b {m=1}");
    var engine = new Engine(site);
    List<String> named = List.of("drafts/wall.aekit", "a.ae");

    assertFalse(engine.formats(named));
    assertTrue(engine.formats(List.of("a.ae", "a.ae")));
    var outcome = engine.format(FormatMode.REWRITE, named, (done, total) -> {});

    assertEquals(new Outcome.Done<>(new Formatted(1, List.of("a.ae"))), outcome);
    assertEquals("a b {m=1}", Files.readString(outside));
  }

  @Test
  void namingDesignFilesAloneNeedsNothingUnderData() throws IOException {
    Files.writeString(site.resolve("a.ae"), "a b {m=1}");
    Path sealed = Files.createDirectories(site.resolve("data/sealed"));
    assumeTrue(Files.getFileAttributeView(sealed, PosixFileAttributeView.class) != null);
    var originalPermissions = Files.getPosixFilePermissions(sealed);
    Files.setPosixFilePermissions(sealed, Set.of());

    try {
      // A user that can read it anyway, such as root, cannot show the failure.
      assumeFalse(Files.isReadable(sealed));
      var engine = new Engine(site);
      List<String> design = List.of("a.ae");

      assertTrue(engine.formats(design));
      assertEquals(
          new Outcome.Done<>(new Formatted(1, design)),
          engine.format(FormatMode.REWRITE, design, (done, total) -> {}));
      // A run that names a kit, or no file, has to know every kit.
      assertThrows(EngineIoException.class, () -> engine.formats(List.of("a.ae", "data/b.aekit")));
      assertThrows(
          EngineIoException.class,
          () -> engine.format(FormatMode.CHECK, List.of(), (done, total) -> {}));
    } finally {
      Files.setPosixFilePermissions(sealed, originalPermissions);
    }
  }

  @Test
  void aServersFileThatIsNotThereEndsTheFetchWithAnIoExceptionNamingIt() {
    var failure =
        assertThrows(
            EngineIoException.class,
            () -> new Engine(site).fetchRegistry("servers.json", "sandbox"));

    assertEquals("servers.json", failure.path());
  }

  @Test
  void aDigestPrefixIsOneToSixtyFourLowercaseHexadecimalDigitsWithOrWithoutSha256() {
    assertEquals(Optional.of(new DigestPrefix("e47")), DigestPrefix.parse("e47"));
    assertEquals(Optional.of(new DigestPrefix("e47")), DigestPrefix.parse("sha256:e47"));
    assertEquals(Optional.empty(), DigestPrefix.parse("E47"));
    assertEquals(Optional.empty(), DigestPrefix.parse(""));
    assertThrows(RuntimeException.class, () -> new DigestPrefix("zz"));
  }

  @Test
  void aNoteNameIsALowercaseWordAndARenderIsAPathOfThePlan() {
    assertTrue(Engine.isNoteName("maintainer"));
    assertFalse(Engine.isNoteName("Maintainer"));
    assertFalse(Engine.isNoteRender("p-e4747f74a8ae269a", "iso.change.png"));
  }
}
