package org.assemblyengine.engine.render;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.render.asset.AssetArchive;
import org.assemblyengine.engine.render.asset.CellDrawings;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.SnapshotStore;

/// Where the renders fixtures are and how a test lays them out as a site.
final class RenderFixtures {
  /// The fixtures of the renders contract.
  static final Path RENDERS = Path.of(System.getProperty("assembly.fixtureRoot"), "renders");

  /// The site of the plan directory fixtures that has the one-box plan.
  static final Path ONE_BOX =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");

  /// The site of the plan directory fixtures whose plan adopts four cells of stone in place, so
  /// every cell of it is a `confirm` cell.
  static final Path ADOPT_ALL =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "adopt-all-in-place");

  /// The id of the plan that adopts every cell.
  static final String ADOPT_ALL_PLAN = "p-fc7110c982cd8fce";

  /// The site whose plan has no cells.
  static final Path UNCHANGED = RENDERS.resolve("inputs").resolve("unchanged");

  /// The asset archive of every case.
  static final Path ASSETS = RENDERS.resolve("inputs").resolve("assets.zip");

  /// The id of the one-box plan.
  static final String ONE_BOX_PLAN = "p-fa33de085ac59a25";

  /// The id of the plan without cells.
  static final String UNCHANGED_PLAN = "p-134c9191082767f0";

  private RenderFixtures() {}

  /// Copies every file of a fixture site into a directory, with the asset archive as `assets.zip`.
  static void lay(Path fixtureSite, Path site) throws IOException {
    copyTree(fixtureSite, site);
    Files.copy(ASSETS, site.resolve("assets.zip"), StandardCopyOption.REPLACE_EXISTING);
  }

  /// Copies every file under a directory to another place, keeping the layout.
  static void copyTree(Path from, Path to) throws IOException {
    List<Path> files;
    try (Stream<Path> walk = Files.walk(from)) {
      files = walk.filter(Files::isRegularFile).toList();
    }

    for (Path file : files) {
      Path target = to.resolve(from.relativize(file).toString());
      Files.createDirectories(target.getParent());
      Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  /// What a run reads before it checks the plan's `renders/`: the plan, the stored snapshot it was
  /// compiled against and the site's `assets.zip`.
  static RenderInputs inputs(Path site, String planId) throws IOException {
    var plan = ((Reading.Accepted<PlanReading.Accepted>) PlanReader.read(site, planId)).value();
    String digest = plan.origin().snapshot().substring("sha256:".length());

    var snapshot =
        ((Outcome.Done<SnapshotLoad>)
                new SnapshotStore(site).loadSnapshot(new DigestPrefix(digest)))
            .value();
    var archive =
        ((Outcome.Done<AssetArchive>) AssetArchive.open("assets.zip", site.resolve("assets.zip")))
            .value();

    return new RenderInputs(
        plan, snapshot.snapshot(), archive.fingerprint(), new CellDrawings(archive.entries()));
  }

  /// A zip file with no entry, an asset archive that holds no assets for any block.
  static byte[] emptyZip() throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      zip.setComment("");
    }

    return bytes.toByteArray();
  }

  /// The entries of a `renders.json`.
  static RendersFile.Manifest manifest(Path renders) throws IOException {
    byte[] bytes = Files.readAllBytes(renders.resolve(RendersFile.NAME));

    var read = assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(bytes));

    var result = RendersFile.read(read.value());
    return ((Reading.Accepted<RendersFile.Manifest>) result).value();
  }
}
