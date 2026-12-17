package org.assemblyengine.engine;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.Fixed;
import org.assemblyengine.engine.command.Progress;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.SiteFixes;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;

/// Applies the fixes the finding catalog marks mechanical across a site's own files and writes each
/// file whose canonical form differs from what it holds. It loads the locked components as a plan
/// does, reads the files, and leaves the fixing to [SiteFixes]. Nothing is written until the fixes
/// are done, so a refusal leaves the site as it was.
final class SiteFixer {
  private final Path site;

  SiteFixer(Path site) {
    this.site = site;
  }

  /// Fixes the site, or refuses with the syntax findings of its files or the findings of loading
  /// its lock and components.
  Outcome<Fixed> fix(Progress progress) throws EngineIoException {
    List<String> paths = SiteDirectory.list(site);
    var original = new LinkedHashMap<String, byte[]>();
    for (int i = 0; i < paths.size(); i++) {
      original.put(paths.get(i), SiteDirectory.read(site, paths.get(i)));
      progress.reached(i + 1, paths.size());
    }

    List<Finding> syntax = SiteFixes.syntax(original);
    if (!syntax.isEmpty()) {
      return new Outcome.Refused<>(syntax);
    }

    Outcome<Loaded> loaded = ComponentRegistry.load(site);
    if (loaded instanceof Outcome.Refused<Loaded> refused) {
      return new Outcome.Refused<>(refused.findings());
    }
    Kinds kinds = ((Outcome.Done<Loaded>) loaded).value().kinds();
    List<String> libraries = List.copyOf(kinds.libraries().keySet());

    var designs = new LinkedHashMap<String, byte[]>(original);
    for (String path : SiteDirectory.list(site, libraries)) {
      designs.putIfAbsent(path, SiteDirectory.read(site, path));
    }
    SiteDirectory.Data data = SiteDirectory.captureData(site, libraries);
    Outcome<SiteFixes.Result> fixed =
        SiteFixes.fix(
            designs,
            kinds,
            files ->
                SiteCheck.inspect(
                    files, kinds, path -> data.bytes().containsKey(path), data.solved()));
    return switch (fixed) {
      case Outcome.Refused<SiteFixes.Result> refused -> new Outcome.Refused<>(refused.findings());
      case Outcome.Done<SiteFixes.Result>(var result) ->
          new Outcome.Done<>(write(original, result));
    };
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
