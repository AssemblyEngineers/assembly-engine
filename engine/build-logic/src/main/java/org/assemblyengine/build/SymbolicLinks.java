package org.assemblyengine.build;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.file.Directory;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Provider;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;

/// Which entries of the repository's gate trees are symbolic links, found once per build.
///
/// Gradle follows a link and fingerprints the target, so replacing a file or a directory with a
/// link to an identical copy leaves every declared input unchanged. A check that tells a link from
/// a file (the fixture layout checks refuse one) then gives a different answer on the same
/// fingerprint. The relative paths of the links are an input of their own, so such a swap reruns
/// the gate. Every gate asks this one service, which walks the trees on the first request, instead
/// of walking them again for each gate.
public abstract class SymbolicLinks implements BuildService<SymbolicLinks.Parameters> {
  /// Where to look.
  public interface Parameters extends BuildServiceParameters {
    /// The repository root, which the reported paths are relative to.
    DirectoryProperty getRepository();

    /// The trees to walk, relative to the repository root. A gate's roots lie inside them.
    ListProperty<String> getTrees();
  }

  private List<String> links;

  /// Registers the service for a repository and the trees its gates may declare roots in.
  static Provider<SymbolicLinks> register(
      Project project, Directory repository, List<String> trees) {
    return project
        .getGradle()
        .getSharedServices()
        .registerIfAbsent(
            "symbolicLinks",
            SymbolicLinks.class,
            spec -> {
              spec.getParameters().getRepository().set(repository);
              spec.getParameters().getTrees().set(trees);
            });
  }

  /// Declares the links at or under `roots` (paths relative to the repository root, each inside a
  /// walked tree) as the task input `symbolicLinks`, as paths relative to the repository root.
  ///
  /// The links are read when Gradle fingerprints the task, so a link created since the last run is
  /// seen.
  static void declare(Task task, Provider<SymbolicLinks> service, List<String> roots) {
    task.usesService(service);
    task.getInputs().property("symbolicLinks", service.map(links -> links.under(roots)));
  }

  /// The sorted relative paths of the links at or under `roots`. A root outside every walked tree
  /// fails, because the walk never looked there and an empty answer would read as no links.
  List<String> under(List<String> roots) {
    return select(links(), getParameters().getTrees().get(), roots);
  }

  /// The paths of `links` at or under one of `roots`, each of which lies at or under one of
  /// `trees`.
  static List<String> select(List<String> links, List<String> trees, List<String> roots) {
    for (String root : roots) {
      if (trees.stream().noneMatch(tree -> isAtOrUnder(root, tree))) {
        throw new IllegalArgumentException(
            "the root " + root + " lies in none of the walked trees " + trees);
      }
    }

    return links.stream()
        .filter(link -> roots.stream().anyMatch(root -> isAtOrUnder(link, root)))
        .toList();
  }

  private static boolean isAtOrUnder(String path, String ancestor) {
    return path.equals(ancestor) || path.startsWith(ancestor + "/");
  }

  private synchronized List<String> links() {
    if (links == null) {
      links =
          find(
              getParameters().getRepository().get().getAsFile().toPath(),
              getParameters().getTrees().get());
    }
    return links;
  }

  /// The sorted relative paths of the links under `trees`, none of them followed.
  static List<String> find(Path base, List<String> trees) {
    Path anchor = base.toAbsolutePath().normalize();
    var links = new ArrayList<String>();

    for (String tree : trees) {
      Path start = anchor.resolve(tree).normalize();
      if (!Files.exists(start, LinkOption.NOFOLLOW_LINKS)) {
        continue;
      }

      try {
        Files.walkFileTree(
            start,
            new SimpleFileVisitor<>() {
              @Override
              public FileVisitResult preVisitDirectory(
                  Path directory, BasicFileAttributes attributes) {
                return note(directory, attributes);
              }

              @Override
              public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                return note(file, attributes);
              }

              // A tree the walk cannot read is the check's to report, not a reason to fail
              // fingerprinting.
              @Override
              public FileVisitResult visitFileFailed(Path file, IOException failure) {
                return FileVisitResult.CONTINUE;
              }

              private FileVisitResult note(Path path, BasicFileAttributes attributes) {
                if (attributes.isSymbolicLink()) {
                  links.add(anchor.relativize(path).toString().replace('\\', '/'));
                }
                return FileVisitResult.CONTINUE;
              }
            });
      } catch (IOException e) {
        throw new UncheckedIOException("cannot walk " + start, e);
      }
    }

    return links.stream().distinct().sorted().toList();
  }
}
