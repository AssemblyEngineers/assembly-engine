package org.assemblyengine.engine.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.command.RenderCamera;
import org.assemblyengine.engine.command.RenderOutcome;
import org.assemblyengine.engine.command.RenderRequest;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what a run with a moved camera leaves in `renders/`: its own slot beside the default
/// images, no change to any default image or to a default run, and a refusal where a default run
/// would render over a broken `renders/`.
class RenderCameraTest {
  private static final String PLAN = RenderFixtures.ONE_BOX_PLAN;
  private static final String RENDERS = ".ae/plans/" + PLAN + "/renders";
  private static final RenderCamera MOVED = new RenderCamera(90, 15, 60, 1, 0, -2);

  @TempDir Path site;

  private RenderOutcome render(String view, ImageKind image, RenderCamera camera)
      throws IOException {
    return new Renderer(site).render(new RenderRequest(PLAN, "assets.zip", view, image, camera));
  }

  private static Map<String, String> filesUnder(Path root) throws IOException {
    var files = new TreeMap<String, String>();
    try (Stream<Path> walk = Files.walk(root)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        files.put(
            root.relativize(file).toString().replace('\\', '/'),
            Fingerprint.of(Files.readAllBytes(file)).text());
      }
    }
    return files;
  }

  private List<String> slots() throws IOException {
    return RenderFixtures.manifest(site.resolve(RENDERS)).entries().stream()
        .map(entry -> entry.imageName())
        .toList();
  }

  @Test
  void aCameraRunAddsItsEntryAndImageAndKeepsTheDefaultOnes() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    render("iso", ImageKind.AFTER, RenderCamera.DEFAULT);
    Map<String, String> before = filesUnder(site.resolve(RENDERS));

    var rendered =
        assertInstanceOf(RenderOutcome.Rendered.class, render("iso", ImageKind.AFTER, MOVED));

    assertEquals(RENDERS + "/iso.after.camera.png", rendered.path());
    assertEquals(List.of("iso.after.png", "iso.after.camera.png"), slots());
    Map<String, String> after = filesUnder(site.resolve(RENDERS));
    assertEquals(before.get("iso.after.png"), after.get("iso.after.png"));
    assertTrue(after.containsKey("iso.after.camera.png"));
    assertNotEquals(after.get("iso.after.png"), after.get("iso.after.camera.png"));

    var entry =
        assertInstanceOf(
            RendersFile.Entry.Rendered.class,
            RenderFixtures.manifest(site.resolve(RENDERS)).entries().get(1));
    assertEquals(Optional.of(MOVED), entry.camera());
  }

  @Test
  void aSecondCameraRunReplacesOnlyTheCameraEntry() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    render("iso", ImageKind.AFTER, RenderCamera.DEFAULT);
    render("iso", ImageKind.AFTER, MOVED);
    Map<String, String> first = filesUnder(site.resolve(RENDERS));

    render("iso", ImageKind.AFTER, new RenderCamera(180, 0, 100, 0, 0, 0));

    Map<String, String> second = filesUnder(site.resolve(RENDERS));
    assertEquals(List.of("iso.after.png", "iso.after.camera.png"), slots());
    assertEquals(first.get("iso.after.png"), second.get("iso.after.png"));
    assertNotEquals(first.get("iso.after.camera.png"), second.get("iso.after.camera.png"));
  }

  @Test
  void aCameraRunOnAFolderWithNoRecordWritesOnlyItsOwnSlot() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);

    render("top", ImageKind.CHANGE, MOVED);

    assertEquals(List.of("top.change.camera.png"), slots());
  }

  @Test
  void aCameraRunOnARendersFolderThatBreaksARuleIsRefusedAndChangesNoFile() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    // `wrong-assets` holds the record of an earlier run with another asset archive.
    RenderFixtures.copyTree(
        RenderFixtures.RENDERS.resolve("directories/wrong-assets/renders"), site.resolve(RENDERS));
    Map<String, String> before = filesUnder(site);

    var refused =
        assertInstanceOf(RenderOutcome.Refused.class, render("iso", ImageKind.AFTER, MOVED));

    var finding = assertInstanceOf(Finding.Named.class, refused.findings().getFirst());
    assertEquals(1, refused.findings().size());
    assertEquals(Code.RENDER_PLAN, finding.code());
    assertEquals(Cause.RENDERS_BROKEN, finding.cause());
    assertEquals(PLAN, finding.name());
    assertEquals(before, filesUnder(site));
  }

  @Test
  void aDefaultRunOnTheSameFolderRendersOverIt() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    RenderFixtures.copyTree(
        RenderFixtures.RENDERS.resolve("directories/wrong-assets/renders"), site.resolve(RENDERS));

    assertInstanceOf(
        RenderOutcome.Rendered.class, render("iso", ImageKind.AFTER, RenderCamera.DEFAULT));

    assertEquals(List.of("iso.after.png"), slots());
    assertEquals(
        List.of("iso.after.png", "renders.json"),
        filesUnder(site.resolve(RENDERS)).keySet().stream().toList());
  }

  @Test
  void aCameraThatSpellsTheDefaultIsTheRunWithNoCamera() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    Path other = Files.createDirectory(site.resolve("other"));
    RenderFixtures.lay(RenderFixtures.ONE_BOX, other);

    new Renderer(site).render(new RenderRequest(PLAN, "assets.zip", "iso", ImageKind.AFTER));
    new Renderer(other)
        .render(
            new RenderRequest(
                PLAN, "assets.zip", "iso", ImageKind.AFTER, new RenderCamera(0, 0, 100, 0, 0, 0)));

    assertEquals(filesUnder(site.resolve(RENDERS)), filesUnder(other.resolve(RENDERS)));
    assertEquals(List.of("iso.after.png"), slots());
  }

  @Test
  void aCameraImageIsTheSameBytesInAnyLocale() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    Locale original = Locale.getDefault();
    try {
      Locale.setDefault(Locale.ROOT);
      render("iso", ImageKind.AFTER, MOVED);
      byte[] first = Files.readAllBytes(site.resolve(RENDERS).resolve("iso.after.camera.png"));

      Locale.setDefault(Locale.forLanguageTag("tr-TR"));
      Files.delete(site.resolve(RENDERS).resolve("iso.after.camera.png"));
      Files.delete(site.resolve(RENDERS).resolve("renders.json"));
      render("iso", ImageKind.AFTER, MOVED);
      byte[] second = Files.readAllBytes(site.resolve(RENDERS).resolve("iso.after.camera.png"));

      assertArrayEquals(first, second);
    } finally {
      Locale.setDefault(original);
    }
  }
}
