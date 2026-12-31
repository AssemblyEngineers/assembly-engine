package org.assemblyengine.engine.language.explain;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation.Category;
import org.assemblyengine.engine.language.LibraryPath;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.Explainer.Located;

/// Explains `AE2344`: a default element or data file that the site does not have. The design says
/// nothing about it, so the explanation names the members that stand for it and the library that
/// gives it.
final class DefaultExplanations {
  private DefaultExplanations() {}

  /// The default one element uses through members it leaves out, and the library that gives it.
  private record Use(
      Block block, String declared, List<String> members, String library, boolean file) {
    private Use {
      members = List.copyOf(members);
    }

    /// The members in the order their kind declares them, as a sentence lists them.
    String listed() {
      List<String> marked = members.stream().map(member -> "`" + member + "`").toList();
      int last = marked.size() - 1;
      return last == 0
          ? marked.getFirst()
          : String.join(", ", marked.subList(0, last)) + " and " + marked.get(last);
    }

    /// What every summary starts with: who stands for what.
    String opening() {
      return Explainer.label(block)
          + " leaves out "
          + listed()
          + (members.size() == 1 ? ", which stands for " : ", which stand for ")
          + (file
              ? "the file `\"" + declared + "\"` of the library `" + library + "`"
              : "the element `" + declared + "`")
          + ", and ";
    }

    /// What an author can do without the default.
    String instead() {
      return "write " + listed() + " on the element";
    }
  }

  /// Explains the finding by its cause, naming the members and the library.
  static void memberDefault(Explainer explainer, Draft draft, Located at) {
    draft.category(Category.ENVIRONMENT);
    Optional<Use> used = use(explainer, draft, at);
    if (used.isEmpty()) return;

    Use use = used.orElseThrow();
    draft
        .fact("default", use.declared())
        .fact("members", String.join(", ", use.members()))
        .fact("library", use.library());
    Cause cause = draft.finding().cause();
    if (cause == Cause.UNKNOWN_ELEMENT) {
      unknownElement(explainer, draft, use);
    } else if (cause == Cause.UNLOCKED_LIBRARY) {
      draft
          .summary(use.opening() + "`world.lock` does not lock that library.")
          .step(
              "Add `"
                  + use.library()
                  + "` under `libraries` in `world.lock`, or "
                  + use.instead()
                  + ".")
          .stepIfLocked("Add `" + use.library() + "` under `libraries` in `world.lock`.");
    } else if (cause == Cause.MISSING) {
      draft
          .summary(use.opening() + "the locked library has no such file.")
          .step(
              "Lock a version of `"
                  + use.library()
                  + "` that has the file, or "
                  + use.instead()
                  + ".")
          .stepIfLocked("Lock a version of `" + use.library() + "` that has the file.");
    } else if (cause == Cause.UNREADABLE_KIT) {
      draft
          .summary(use.opening() + "that kit has findings, which are reported in the kit.")
          .step(
              "Lock a version of `"
                  + use.library()
                  + "` whose kit has no findings, or "
                  + use.instead()
                  + ".")
          .stepIfLocked("Lock a version of `" + use.library() + "` whose kit has no findings.");
    }
  }

  /// A component carries its library under its own id, which is where its elements are.
  private static void unknownElement(Explainer explainer, Draft draft, Use use) {
    boolean locked =
        explainer
            .result()
            .metadata()
            .filter(metadata -> metadata.libraryIds().containsKey(use.library()))
            .isPresent();
    String change =
        locked
            ? "Lock a version of `"
                + use.library()
                + "` whose library declares `"
                + use.declared()
                + "`"
            : "Add the library `"
                + use.library()
                + "` under `libraries` in `world.lock`, for `"
                + use.declared()
                + "` to come from it";
    draft
        .summary(use.opening() + "no design file declares an element of that name.")
        .step(change + ", or " + use.instead() + ".")
        .stepIfLocked(change + ".");
  }

  /// The members of the finding's element that stand for the default it names.
  private static Optional<Use> use(Explainer explainer, Draft draft, Located at) {
    String declared = ((Finding.Named) draft.finding()).name();
    Optional<Block> block = at.block();
    Optional<EditorResult.Kind> registered =
        block.flatMap(found -> explainer.kind(at.path(), found));
    if (registered.isEmpty()) return Optional.empty();

    EditorResult.Kind kind = registered.orElseThrow();
    Block element = block.orElseThrow();
    List<String> members =
        kind.members().keySet().stream()
            .filter(member ->
                element.members().stream()
                    .noneMatch(written -> written.name().spelling().equals(member)))
            .filter(member -> kind.namedDefault(member).filter(declared::equals).isPresent())
            .toList();
    if (members.isEmpty()) return Optional.empty();

    Optional<String> named = LibraryPath.read(declared).map(LibraryPath::library);
    return Optional.of(
        new Use(element, declared, members, named.orElse(kind.component()), named.isPresent()));
  }
}
