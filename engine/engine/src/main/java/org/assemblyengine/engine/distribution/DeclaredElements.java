package org.assemblyengine.engine.distribution;

import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Parsed;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.SourceReader;
import org.assemblyengine.engine.language.syntax.Syntax;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;

/// The names of the elements that the design files of a directory declare, read as far as the
/// grammar. What an element's kind means needs its component, which may be gone or broken.
final class DeclaredElements {
  private DeclaredElements() {}

  /// The full names, or nothing when a design file cannot be read, since any name may be in it. A
  /// header's block counts as an element of its name, which no caller can mistake for a built one.
  ///
  /// @param directory the assembly's directory or a library's, relative to the world
  static Optional<Set<String>> in(WorldView layout, String directory) {
    return names(layout, directory)
        .map(names -> {
          var full = new TreeSet<String>();
          for (String name : names) {
            full.add(name.indexOf('.') < 0 ? layout.scope().qualify(name) : name);
          }
          return Set.copyOf(full);
        });
  }

  /// A library's local declaration applies to each assembly that built the element. An explicit
  /// qualifier limits the match to its own assembly, including when that assembly is absent.
  static SortedSet<String> library(WorldView layout, String directory, SortedSet<String> elements) {
    var declared = new TreeSet<>(elements);
    if (!layout.features().contains(WorldFormat.SHARED_CLAIMS)) {
      declared.retainAll(in(layout, directory).orElse(Set.of()));
      return declared;
    }
    var names = names(layout, directory).orElse(Set.of());
    declared.removeIf(element ->
        !names.contains(element) && !names.contains(element.substring(element.indexOf('.') + 1)));
    return declared;
  }

  /// Preserve the spelling in the design until the caller knows which scopes to match.
  private static Optional<Set<String>> names(WorldView layout, String directory) {
    var names = new TreeSet<String>();
    try {
      for (String file : SiteDirectory.list(layout.root().resolve(directory))) {
        String path = directory + "/" + file;
        if (!(SourceReader.readDesign(path, SiteDirectory.read(layout.root(), path))
            instanceof Outcome.Done<Parsed>(Parsed design))) {
          return Optional.empty();
        }
        for (Syntax.Block block : design.blocks()) {
          names.add(block.name().text());
        }
      }
    } catch (EngineIoException _) {
      return Optional.empty();
    }
    return Optional.of(Set.copyOf(names));
  }
}
