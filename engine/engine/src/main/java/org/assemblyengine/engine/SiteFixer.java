package org.assemblyengine.engine;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.Fixed;
import org.assemblyengine.engine.command.Progress;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.SiteFixes;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.jspecify.annotations.Nullable;

/// Applies tested syntax repairs and mechanical fixes across a site's own files and writes each
/// file whose canonical form differs from what it holds. It loads the locked components as a plan
/// does, reads the files, and leaves the fixing to [SiteFixes]. Nothing is written until the fixes
/// are done, so a refusal leaves the site as it was.
final class SiteFixer {
  private final Path site;
  private final @Nullable WorldLayout layout;

  SiteFixer(Path site) {
    this.site = site;
    this.layout = null;
  }

  SiteFixer(WorldLayout layout) {
    this.site = layout.root();
    this.layout = layout;
  }

  /// Fixes the site, or refuses with the syntax findings of its files or the findings of loading
  /// its lock and components.
  Outcome<Fixed> fix(Progress progress, Consumer<EditorResult> capture) throws EngineIoException {
    List<String> paths =
        layout == null ? SiteDirectory.list(site) : SiteDirectory.list(layout, List.of());
    var original = new LinkedHashMap<String, byte[]>();
    for (int i = 0; i < paths.size(); i++) {
      original.put(paths.get(i), SiteDirectory.read(site, paths.get(i)));
      progress.reached(i + 1, paths.size());
    }

    List<Finding> syntax = layout == null ? SiteFixes.syntax(original) : List.of();
    if (!syntax.isEmpty()) {
      capture.accept(FindingContext.sources(original));
      return new Outcome.Refused<>(syntax);
    }

    Outcome<Loaded> loaded =
        layout == null ? ComponentRegistry.load(site) : ComponentRegistry.load(layout);
    if (loaded instanceof Outcome.Refused<Loaded> refused) {
      capture.accept(FindingContext.sources(original));
      return new Outcome.Refused<>(refused.findings());
    }
    Kinds kinds = ((Outcome.Done<Loaded>) loaded).value().kinds();
    List<String> libraries = List.copyOf(kinds.libraries().keySet());

    var designs = new LinkedHashMap<String, byte[]>(original);
    var all =
        layout == null
            ? SiteDirectory.list(site, libraries)
            : SiteDirectory.list(layout, libraries);
    for (String path : all) {
      if (!designs.containsKey(path)) {
        designs.put(path, SiteDirectory.read(site, path));
      }
    }
    SiteDirectory.Data data =
        layout == null
            ? SiteDirectory.captureData(site, libraries)
            : SiteDirectory.captureData(layout, libraries);
    if (layout != null) checkOriginals(designs, libraries);
    Outcome<SiteFixes.Result> fixed =
        SiteFixes.fix(designs, kinds, files -> inspect(files, kinds, data), layout);
    return switch (fixed) {
      case Outcome.Refused<SiteFixes.Result> refused -> {
        capture.accept(FindingContext.sources(designs));
        yield new Outcome.Refused<>(refused.findings());
      }
      case Outcome.Done<SiteFixes.Result>(var result) -> {
        checkOriginals(designs, libraries);
        yield new Outcome.Done<>(write(original, result));
      }
    };
  }

  /// A later file can invalidate an earlier edit. Check the entire capture before the first write.
  private void checkOriginals(Map<String, byte[]> designs, List<String> libraries)
      throws EngineIoException {
    var paths =
        layout == null
            ? SiteDirectory.list(site, libraries)
            : SiteDirectory.list(layout, libraries);
    if (!designs.keySet().equals(new LinkedHashSet<>(paths))) {
      throw new EngineIoException(".", "checking the captured files", new IOException());
    }
    for (var file : designs.entrySet()) {
      if (!Arrays.equals(file.getValue(), SiteDirectory.read(site, file.getKey()))) {
        throw new EngineIoException(
            file.getKey(), "checking the captured bytes", new IOException());
      }
    }
  }

  /// Bind each pass using exactly the paths and grammar of the selected root.
  private SiteCheck.Inspection inspect(
      Map<String, byte[]> files, Kinds kinds, SiteDirectory.Data data) {
    return layout == null
        ? SiteCheck.inspect(files, kinds, data.bytes()::containsKey, data.solved())
        : SiteCheck.inspect(layout, files, kinds, data.bytes()::containsKey, data.solved());
  }

  /// Writes each file whose canonical form differs from its bytes before the run.
  private Fixed write(Map<String, byte[]> original, SiteFixes.Result result)
      throws EngineIoException {
    var rewritten = new ArrayList<String>();
    for (Map.Entry<String, byte[]> file : result.files().entrySet()) {
      if (!Arrays.equals(original.get(file.getKey()), file.getValue())) {
        SiteDirectory.write(site, file.getKey(), file.getValue());
        rewritten.add(file.getKey());
      }
    }
    rewritten.sort(CodePointOrder.INSTANCE);
    return new Fixed(original.size(), rewritten, result.fixed());
  }
}
