package org.assemblyengine.engine.render;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.ToLongFunction;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.directory.DirectoryTree;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Reading.Accepted;
import org.assemblyengine.engine.reader.Reading.Refused;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.render.raster.Frame;
import org.assemblyengine.engine.render.raster.Scene;

/// Reads a plan's `renders/` and says whether it keeps every rule a `renders/` keeps, checking the
/// rules the files at rest allow against the plan, the stored snapshot and the asset archive of the
/// run. A directory that breaks one is refused with the first rule it finds broken, taking the
/// rules in the order of the checks below: the record and its files, then each entry's view, image
/// and the image's fingerprint, then the counts, which come last because only they depend on how a
/// cell is drawn. A directory with no file is not broken, and has no entries.
final class RendersDirectory {
  /// A rule applied to one entry.
  @FunctionalInterface
  private interface Rule {
    /// The rule the entry breaks, if it breaks one.
    Optional<Refusal> check(RendersFile.Entry entry) throws EngineIoException;
  }

  private final Path directory;
  private final String shown;
  private final RenderInputs inputs;
  // The scene of an image depends on its view only through the view's frame, so the counts are
  // kept by frame and image kind.
  private final Map<Frame, Map<ImageKind, Scene.Counts>> counts = new LinkedHashMap<>();

  private RendersDirectory(Path directory, String shown, RenderInputs inputs) {
    this.directory = directory;
    this.shown = shown;
    this.inputs = inputs;
  }

  /// Reads the directory. `shown` is its path relative to the site, for an I/O failure.
  static Reading<RendersFile.Manifest> read(Path directory, String shown, RenderInputs inputs)
      throws EngineIoException {
    try {
      return new Accepted<>(new RendersDirectory(directory, shown, inputs).read());
    } catch (Abort e) {
      return new Refused<>(e.refusal());
    }
  }

  /// Reads the record and checks the directory against it.
  private RendersFile.Manifest read() throws EngineIoException {
    List<String> files = files();

    if (files.isEmpty()) {
      return new RendersFile.Manifest(inputs.plan().planId(), List.of());
    }

    if (!files.contains(RendersFile.NAME)) {
      throw abort(RendersFile.NAME + " is missing");
    }

    return switch (CanonicalJson.read(bytes(RendersFile.NAME))) {
      case ReadResult.Refused refused -> throw abort(refused.reason());
      case ReadResult.Accepted accepted -> record(accepted.value(), files);
    };
  }

  /// Checks the record's schema, then the rules of the files it lists.
  private RendersFile.Manifest record(JsonValue value, List<String> files)
      throws EngineIoException {
    var result = RendersFile.read(value);
    if (result instanceof Refused<RendersFile.Manifest> refused) {
      throw abort(refused.refusal().reason());
    }

    var manifest = ((Accepted<RendersFile.Manifest>) result).value();
    structure(files, manifest)
        .ifPresent(refusal -> {
          throw new Abort(refusal);
        });

    entries(manifest.entries())
        .ifPresent(refusal -> {
          throw new Abort(refusal);
        });

    return manifest;
  }

  /// The plan id is the directory's, the entries are in strictly ascending order, and the files are
  /// the record and the image of each rendered entry.
  private Optional<Refusal> structure(List<String> files, RendersFile.Manifest manifest) {
    String planId = inputs.plan().planId();
    if (!manifest.planId().equals(planId)) {
      return broken("plan_id is not " + planId);
    }

    List<RendersFile.Entry> entries = manifest.entries();
    for (int i = 1; i < entries.size(); i++) {
      if (RendersFile.Entry.ORDER.compare(entries.get(i - 1), entries.get(i)) >= 0) {
        return broken("the entries are not in strictly ascending order");
      }
    }

    var expected = new TreeSet<String>(CodePointOrder.INSTANCE);
    expected.add(RendersFile.NAME);

    for (RendersFile.Entry entry : entries) {
      if (entry instanceof RendersFile.Entry.Rendered rendered) {
        expected.add(rendered.imageName());
      }
    }

    var present = new TreeSet<String>(CodePointOrder.INSTANCE);
    present.addAll(files);

    if (!expected.equals(present)) {
      return broken("the files are " + present + ", not " + expected);
    }
    return Optional.empty();
  }

  /// Applies each rule to every entry before the next rule, so the rule reported is the first of
  /// this order that any entry breaks.
  private Optional<Refusal> entries(List<RendersFile.Entry> entries) throws EngineIoException {
    List<Rule> fileRules =
        List.of(
            this::view,
            this::cells,
            this::finding,
            this::assets,
            this::frame,
            this::picture,
            this::sha256);
    List<Rule> countRules =
        List.of(this::unknown, this::unknownMargin, this::fallbacks, this::planFallbacks);

    Optional<Refusal> broken = first(fileRules, entries);
    if (broken.isPresent()) {
      return broken;
    }

    return first(countRules, entries);
  }

  /// The first rule of the list, in its order, that any entry breaks.
  private static Optional<Refusal> first(List<Rule> rules, List<RendersFile.Entry> entries)
      throws EngineIoException {
    for (Rule rule : rules) {
      for (RendersFile.Entry entry : entries) {
        Optional<Refusal> broken = rule.check(entry);
        if (broken.isPresent()) {
          return broken;
        }
      }
    }

    return Optional.empty();
  }

  /// Each entry's view is a view of the plan. The rules after this one take each entry's frame from
  /// its view, so it comes first.
  private Optional<Refusal> view(RendersFile.Entry entry) {
    if (!inputs.views().contains(entry.view())) {
      return broken(entry.imageName() + " is of no view of the plan");
    }
    return Optional.empty();
  }

  /// A view fails exactly when it is `top` or `iso` and the plan has no cells, which is when it has
  /// no frame.
  private Optional<Refusal> cells(RendersFile.Entry entry) {
    boolean has = inputs.frame(entry.view()).isPresent();
    return switch (entry) {
      case RendersFile.Entry.Failed failed when has ->
          broken(failed.imageName() + " failed though its view has a frame");
      case RendersFile.Entry.Rendered rendered when !has ->
          broken(rendered.imageName() + " was rendered though the plan has no cells");
      case RendersFile.Entry.Failed _, RendersFile.Entry.Rendered _ -> Optional.empty();
    };
  }

  /// The finding of a failed entry is the one for a plan with no cells.
  private Optional<Refusal> finding(RendersFile.Entry entry) {
    if (entry instanceof RendersFile.Entry.Failed failed
        && !failed.failed().equals(RenderInputs.noCellsEntry(failed.view()))) {
      return broken(failed.imageName() + " fails with another finding");
    }
    return Optional.empty();
  }

  /// The archive each entry's run read is taken to be this run's.
  private Optional<Refusal> assets(RendersFile.Entry entry) {
    if (entry instanceof RendersFile.Entry.Rendered rendered
        && !rendered.assets().equals(inputs.assets())) {
      return broken(rendered.imageName() + " names another asset archive");
    }
    return Optional.empty();
  }

  /// The frame of a rendered entry is its view's.
  private Optional<Refusal> frame(RendersFile.Entry entry) {
    if (entry instanceof RendersFile.Entry.Rendered rendered
        && !inputs.frame(rendered.view()).orElseThrow().equals(rendered.frame())) {
      return broken(rendered.imageName() + " has another frame than its view's");
    }
    return Optional.empty();
  }

  /// The image file is the PNG that `Png` writes. The decoded picture takes about 4 MB, so it is
  /// dropped as soon as it is judged.
  private Optional<Refusal> picture(RendersFile.Entry entry) throws EngineIoException {
    if (entry instanceof RendersFile.Entry.Rendered rendered
        && PngFile.read(bytes(rendered.imageName())) instanceof Refused<byte[]> broken) {
      return broken(rendered.imageName() + ": " + broken.refusal().reason());
    }
    return Optional.empty();
  }

  /// The record names the bytes of the image file, so an image another run moved in beside this
  /// record is no image of it.
  private Optional<Refusal> sha256(RendersFile.Entry entry) throws EngineIoException {
    if (entry instanceof RendersFile.Entry.Rendered rendered
        && !Fingerprint.of(bytes(rendered.imageName())).text().equals(rendered.sha256())) {
      return broken(rendered.imageName() + " is not the image its entry names");
    }
    return Optional.empty();
  }

  private Optional<Refusal> unknown(RendersFile.Entry entry) {
    return count(entry, "unknown", Scene.Counts::unknown);
  }

  private Optional<Refusal> unknownMargin(RendersFile.Entry entry) {
    return count(entry, "unknown_margin", Scene.Counts::unknownMargin);
  }

  private Optional<Refusal> fallbacks(RendersFile.Entry entry) {
    return count(entry, "fallbacks", Scene.Counts::fallbacks);
  }

  private Optional<Refusal> planFallbacks(RendersFile.Entry entry) {
    return count(entry, "plan_fallbacks", Scene.Counts::planFallbacks);
  }

  /// A count of a rendered entry is its image's scene's own.
  private Optional<Refusal> count(
      RendersFile.Entry entry, String member, ToLongFunction<Scene.Counts> count) {
    if (entry instanceof RendersFile.Entry.Rendered rendered
        && count.applyAsLong(rendered.counts()) != count.applyAsLong(counts(rendered))) {
      return broken(rendered.imageName() + " has another " + member);
    }
    return Optional.empty();
  }

  /// The counts of the scene of a rendered entry's view and image kind, worked out once for each
  /// frame and image kind.
  private Scene.Counts counts(RendersFile.Entry.Rendered entry) {
    Frame frame = inputs.frame(entry.view()).orElseThrow();
    Map<ImageKind, Scene.Counts> byImage =
        counts.computeIfAbsent(frame, _ -> new EnumMap<>(ImageKind.class));

    Scene.Counts known = byImage.get(entry.image());
    if (known == null) {
      known = inputs.scene(frame, entry.image()).counts();
      byImage.put(entry.image(), known);
    }
    return known;
  }

  /// The bytes of a file of the directory.
  private byte[] bytes(String name) throws EngineIoException {
    try {
      return Files.readAllBytes(directory.resolve(name));
    } catch (IOException e) {
      throw new EngineIoException(shown + "/" + name, "reading the file", e);
    }
  }

  /// The regular files under the directory, as paths relative to it, in code point order.
  private List<String> files() throws EngineIoException {
    if (!Files.isDirectory(directory)) {
      return List.of();
    }
    try {
      return DirectoryTree.paths(directory).stream()
          .filter(Files::isRegularFile)
          .map(file -> SiteDirectory.relative(directory, file))
          .sorted(CodePointOrder.INSTANCE)
          .toList();
    } catch (IOException e) {
      throw new EngineIoException(shown, "listing the renders", e);
    }
  }

  private static Optional<Refusal> broken(String reason) {
    return Optional.of(refusal(reason));
  }

  private static Abort abort(String reason) {
    return new Abort(refusal(reason));
  }

  private static Refusal refusal(String reason) {
    return new Refusal(Cause.INCONSISTENT, reason);
  }
}
