package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.Baseline;
import org.assemblyengine.engine.conversion.evidence.SiteInventory;
import org.assemblyengine.engine.conversion.evidence.UndoArchive;

/// Stage the production projection in a separate test directory, keeping the original evidence.
public final class ConversionFixture {
  private ConversionFixture() {}

  /// Older tests build a minimal projected history without the original archive.
  public static void recordWithoutArchive(WorldLayout layout) throws IOException {
    var entries = new ArrayList<>(SiteInventory.converted(layout).entries());
    String archive = layout.legacyHistory().orElseThrow().archive();
    entries.add(new ArchiveEntry(UndoArchive.ARCHIVE, 0, Optional.of(new Fingerprint(archive))));
    Files.write(
        layout.root().resolve(Baseline.PATH),
        CanonicalJson.write(Baseline.json(layout.world(), entries)));
  }

  /// Use the actual archive and baseline so history readers can verify the original bytes.
  public static WorldLayout project(Path original, Path world, String assembly) throws IOException {
    var proposal = Conversion.prepare(original, assembly);
    var target = proposal.target();
    for (String path : target.directories()) Files.createDirectories(world.resolve(path));
    for (var entry : proposal.inputs().entries()) {
      if (entry.fingerprint().isPresent() && target.moves().containsKey(entry.path())) {
        Files.copy(original.resolve(entry.path()), world.resolve(target.moves().get(entry.path())));
      }
    }
    for (var file : target.generated().entrySet()) {
      Files.write(world.resolve(file.getKey()), file.getValue());
    }
    try (var out = Files.newOutputStream(world.resolve(UndoArchive.ARCHIVE))) {
      UndoArchive.write(original, proposal.inputs().entries(), out);
    }
    return WorldLayout.open(world);
  }
}
