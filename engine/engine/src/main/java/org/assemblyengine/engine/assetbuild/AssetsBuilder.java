package org.assemblyengine.engine.assetbuild;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.AssetsBuilt;
import org.assemblyengine.engine.command.AssetsRequest;
import org.assemblyengine.engine.command.Progress;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;

/// Builds the asset archive: merges the client jar, the mods of a folder with the jars nested in
/// them, and the resource packs into one zip file. It reads only the files it is given, runs no
/// code of them and opens no connection, and it writes the archive last, so a run that refuses or
/// fails leaves every file as it was.
public final class AssetsBuilder {
  private static final String NESTED = "!/";

  private final Path site;
  private final Path scratchFolder;

  /// A builder whose relative paths are relative to the site directory, and whose scratch files lie
  /// in the system's temporary folder.
  public AssetsBuilder(Path site) {
    this(site, Path.of(System.getProperty("java.io.tmpdir")));
  }

  /// A builder whose scratch files lie in the given folder.
  AssetsBuilder(Path site, Path scratchFolder) {
    this.site = site;
    this.scratchFolder = scratchFolder;
  }

  /// Builds the archive. An `--out` that is an input is refused before anything is read. Otherwise
  /// every source is read before the run refuses, with one finding for each source it cannot use; a
  /// source the system refuses to read or a folder it refuses to list ends the run with an I/O
  /// failure instead.
  ///
  /// @param progress told after each source of the command line has been read
  public Outcome<AssetsBuilt> build(AssetsRequest request, Progress progress)
      throws EngineIoException {
    // The exit hook is registered before any long work, so an interrupt finds it there.
    ScratchGuard.arm();

    if (OutputGuard.collides(site, request)) {
      return new Outcome.Refused<>(List.of(Findings.of(Cause.OUTPUT_IS_INPUT, request.out())));
    }

    ModsFolder mods = ModsFolder.list(site, request);
    List<Input> inputs = inputs(request, mods);

    SourceReader survey = SourceReader.survey(request.game(), scratchFolder);
    for (int i = 0; i < inputs.size(); i++) {
      Input input = inputs.get(i);
      survey.read(input.kind(), input.path(), input.label(), input.file());
      // A folder of mods that is missing is found right after the client jar, before any mod.
      if (i == 0 && !mods.exists()) {
        survey.refuse(Cause.MISSING, mods.folder().orElseThrow());
      }
      progress.reached(i + 1, inputs.size());
    }
    return finish(survey, inputs, request);
  }

  /// A file the command line asks to be read as a source.
  private record Input(Kind kind, String path, String label, Path file) {}

  /// The files to read in the order of reading: the client jar, the mods and the packs.
  private List<Input> inputs(AssetsRequest request, ModsFolder mods) {
    var inputs = new ArrayList<Input>();
    inputs.add(input(Kind.CLIENT, request.client()));
    for (String jar : mods.jars()) {
      Path file = site.resolve(mods.folder().orElseThrow()).resolve(jar);
      inputs.add(new Input(Kind.MOD, mods.nameOf(jar), jar, file));
    }
    for (String pack : request.packs()) {
      inputs.add(input(Kind.PACK, pack));
    }
    return inputs;
  }

  private Input input(Kind kind, String path) {
    Path name = Path.of(path).getFileName();
    return new Input(kind, path, name == null ? path : name.toString(), site.resolve(path));
  }

  /// Merges the sources the survey kept, and writes the archive unless a source or a bound refuses
  /// the run.
  private Outcome<AssetsBuilt> finish(
      SourceReader survey, List<Input> inputs, AssetsRequest request) throws EngineIoException {
    survey.refuseDamagedReplaced();
    Merged merged = Merged.of(survey.sources());

    // The bounds are judged only when every source was usable.
    List<Finding> findings = survey.findings();
    if (findings.isEmpty()) {
      findings = bounds(survey.sources(), merged, request.out());
    }
    if (!findings.isEmpty()) {
      return new Outcome.Refused<>(findings);
    }

    return new Outcome.Done<>(write(survey.sources(), merged, inputs, request));
  }

  /// The findings of the bounds. The entries too large come in the order of the sources that
  /// supplied them and by name within a source, and the total is judged only when no entry is too
  /// large on its own.
  private static List<Finding> bounds(List<ReadSource> sources, Merged merged, String out) {
    var findings = new ArrayList<Finding>();
    long total = 0;

    for (ReadSource source : sources) {
      for (Map.Entry<String, Held> entry : source.entries().entrySet()) {
        if (!merged.keeps(source, entry.getKey())) {
          continue;
        }
        switch (entry.getValue()) {
          case Held.TooLarge _ ->
              findings.add(
                  Findings.of(Cause.ENTRY_TOO_LARGE, source.name() + NESTED + entry.getKey()));
          case Held.Sized sized -> total += sized.length();
          case Held.Bytes bytes -> total += bytes.length();
        }
      }
    }

    if (findings.isEmpty() && total > Bounds.TOTAL) {
      findings.add(Findings.of(Cause.ENTRIES_TOO_LARGE, out));
    }
    return findings;
  }

  /// Copies the bytes of the entries of the merge, which are within the bounds, out of the sources
  /// again, and writes them and the manifest in the order of their names.
  private AssetsBuilt write(
      List<ReadSource> surveyed, Merged merged, List<Input> inputs, AssetsRequest request)
      throws EngineIoException {
    try (Scratch kept = Scratch.create(scratchFolder)) {
      SourceReader copy = SourceReader.copy(scratchFolder, surveyed, merged, kept);
      for (Input input : inputs) {
        copy.read(input.kind(), input.path(), input.label(), input.file());
      }

      Merged copied = Merged.of(copy.sources());
      var items = new ArrayList<ZipLayout.Item>();
      items.add(manifest(Manifest.of(request.game(), copy.sources(), copied)));
      for (Map.Entry<String, Merged.Winner> entry : copied.winners().entrySet()) {
        items.add(item(entry.getKey(), entry.getValue().held(), kept));
      }

      items.sort(Comparator.comparing(ZipLayout.Item::name, CodePointOrder.INSTANCE));
      return ArchivePublisher.publish(site, request.out(), items);
    }
  }

  /// The manifest as an entry of the archive.
  private static ZipLayout.Item manifest(byte[] bytes) {
    var crc = new CRC32();
    crc.update(bytes);
    return new ZipLayout.Item(
        Manifest.NAME, bytes.length, (int) crc.getValue(), out -> out.write(bytes));
  }

  /// An entry of a source as an entry of the archive, whose bytes are copied from the scratch file.
  private static ZipLayout.Item item(String name, Held held, Scratch scratch) {
    if (held instanceof Held.Bytes bytes) {
      return new ZipLayout.Item(
          name,
          bytes.length(),
          bytes.crc(),
          out -> scratch.copy(bytes.offset(), bytes.length(), out));
    }
    throw new EngineFault("kept-entries-fit-the-bound", name + " is past the bound on an entry");
  }
}
