package org.assemblyengine.engine.distribution;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.SolvedFiles;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.SolutionBindings;
import org.assemblyengine.engine.plan.element.SolvedData;

/// The solved data and the private stores of removed components, which stay in the assembly. A
/// person deletes files by this list, so a solved file is on it only when everything that could
/// still use the file was read.
final class LeftInPlace {
  private LeftInPlace() {}

  /// The paths relative to the world, in code point order, a directory's with `/` at its end.
  static List<String> of(WorldView layout, Set<String> components) {
    var left = new ArrayList<String>();
    for (String file : solved(layout, components)) left.add(layout.assembly() + "/" + file);
    for (String id : components) {
      String store = "data/stores/" + id;
      if (Files.isDirectory(layout.assemblyRoot().resolve(store), LinkOption.NOFOLLOW_LINKS)) {
        left.add(layout.assembly() + "/" + store + "/");
      }
    }
    left.sort(CodePointOrder.INSTANCE);
    return Collections.unmodifiableList(left);
  }

  /// The solved files of the components that no declared element uses. The header of a file can
  /// name a component only because the world used it during the solve, so it does not decide alone.
  private static List<String> solved(WorldView layout, Set<String> components) {
    Optional<Set<String>> declared = DeclaredElements.in(layout, layout.assembly());
    if (declared.isEmpty()) return List.of();
    try {
      SolvedFiles.Inventory inventory = SolvedFiles.observe(layout, List.of());
      List<String> named =
          inventory.entries().stream()
              .filter(SolvedFiles.Entry::regular)
              .map(SolvedFiles.Entry::path)
              .filter(path ->
                  inventory
                      .read(path)
                      .flatMap(SolvedData::read)
                      .filter(envelope -> names(envelope.constraints(), components))
                      .isPresent())
              .toList();
      Map<String, Set<String>> bound = SolutionBindings.elements(layout, named);
      List<String> designs = designs(layout);
      return named.stream()
          .filter(bound::containsKey)
          .filter(path -> Collections.disjoint(bound.get(path), declared.get()))
          .filter(path -> {
            // A design writes the path of a data file without `data/`.
            String written = path.substring("data/".length());
            return designs.stream().noneMatch(text -> text.contains(written));
          })
          .toList();
    } catch (EngineIoException _) {
      return List.of();
    }
  }

  /// The texts of the assembly's designs. The table of bindings knows only the members that were
  /// solved, and any other member can read the same file by its path, which has one spelling.
  private static List<String> designs(WorldView layout) throws EngineIoException {
    var texts = new ArrayList<String>();
    for (String file : SiteDirectory.list(layout.assemblyRoot())) {
      texts.add(
          new String(SiteDirectory.read(layout.assemblyRoot(), file), StandardCharsets.UTF_8));
    }
    return texts;
  }

  /// Whether a group of a checked header is of one of the components. A group starts with its
  /// component.
  private static boolean names(JsonObject constraints, Set<String> components) {
    return constraints.members().get("groups") instanceof JsonArray(var groups)
        && groups.stream()
            .anyMatch(group ->
                group instanceof JsonArray(var parts)
                    && parts.getFirst() instanceof JsonString(var component)
                    && components.contains(component));
  }
}
