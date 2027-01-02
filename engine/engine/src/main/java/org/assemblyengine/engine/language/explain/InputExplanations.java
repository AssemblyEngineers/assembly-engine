package org.assemblyengine.engine.language.explain;

import java.util.Map;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation.Category;

/// Explains findings that no edit to a design file resolves: a stored snapshot or registry dump
/// that cannot be used, a lock or jar that cannot be read, and a component that cannot register.
/// Each names the input, what the engine could not do with it, and where the fix belongs.
final class InputExplanations {
  private InputExplanations() {}

  /// `AE8003` and `AE5380`: a stored file that cannot be used for this site.
  static void stored(Explainer explainer, Draft draft) {
    draft.category(Category.INPUT);
    String name = ((Finding.Named) draft.finding()).name();
    if (draft.finding().code() == Code.PLAN_MERGE) {
      draft
          .summary(
              "The selected registry dump does not fit the block pack family `"
                  + name
                  + "`: its merge rule needs "
                  + mergeNeed(draft.finding().cause())
                  + ". The registry comes from a server whose blocks differ from what the block"
                  + " pack was written for.")
          .fact("family", name)
          .step(
              "Select a registry dump fetched from the server and game version the block pack"
                  + " targets, or lock a version of the block pack written for this server.")
          .detail(unrun(explainer.result().status()));
      return;
    }

    String input = input(explainer, draft, name);
    draft.fact("input", input).fact("selector", name);
    Cause cause = draft.finding().cause();
    if (cause == Cause.UNKNOWN) {
      draft
          .summary("No stored " + input + " has a digest that starts with `" + name + "`.")
          .step(
              "Select a stored "
                  + input
                  + " the world has, or fetch one with `ae fetch "
                  + (input.equals("snapshot") ? "snapshot" : "registry")
                  + "` (see `ae fetch --help`).");
    } else if (cause == Cause.AMBIGUOUS) {
      draft
          .summary(
              "More than one stored "
                  + input
                  + " has a digest that starts with `"
                  + name
                  + "`, so the selector does not say which one to use.")
          .step(
              "Give more digits of the digest, or the whole digest, so exactly one file matches.");
    } else if (cause == Cause.OTHER_DIMENSION) {
      draft
          .summary(
              "The selected snapshot `"
                  + name
                  + "` was taken in another dimension than the"
                  + " assembly's, so it holds none of the assembly's cells and nothing can be planned"
                  + " against it.")
          .step(
              "Select a snapshot of the assembly's dimension, or fetch one with `ae fetch snapshot` and"
                  + " the assembly's `dimension`.");
    } else {
      draft
          .summary(
              "The stored "
                  + input
                  + " `"
                  + name
                  + "` cannot be read ("
                  + Prose.words(cause)
                  + "): it is damaged, or was not written by `ae fetch`.")
          .step("Fetch it again with `ae fetch`, or select another stored " + input + ".");
    }
    draft.detail(unrun(explainer.result().status()));
  }

  /// Report only the checks that this operation reached. An editor can continue without a stored
  /// file, whereas a plan stops before it loads components.
  private static String unrun(EditorResult.Status status) {
    String skipped = "Lowering, composition, physical checks and planning did not run.";
    for (var check : status.checks()) {
      if (check.name() == EditorResult.CheckName.SOURCE) {
        return switch (check.state()) {
          case PASSED -> skipped + " The design files were read, bound and checked.";
          case PROBLEMS -> skipped + " The source checks found problems.";
          case UNAVAILABLE, BLOCKED -> skipped + " The design files were not bound.";
        };
      }
    }
    return skipped + " The operation stopped before checking the design files.";
  }

  /// Prefer the original selection. A placed incompatibility or a standalone finding can still be
  /// identified by the status when it did not originate in a refused read.
  private static String input(Explainer explainer, Draft draft, String selector) {
    var selection = draft.diagnostic().selection();
    if (selection.isPresent()) {
      return selection.orElseThrow() == EditorResult.StoredName.SNAPSHOT
          ? "snapshot"
          : "registry dump";
    }
    var status = explainer.result().status();
    boolean snapshot =
        switch (status.snapshot()) {
          case EditorResult.Stored.Unusable unusable -> unusable.selector().equals(selector);
          case EditorResult.Stored.Incompatible incompatible ->
              incompatible.selector().equals(selector);
          case EditorResult.Stored.Loaded _, EditorResult.Stored.Unselected _ -> false;
        };
    return snapshot ? "snapshot" : "registry dump";
  }

  /// What a merge needs of a block, by the cause it was refused for.
  private static String mergeNeed(Cause cause) {
    if (cause == Cause.BLOCK_ENTITY) {
      return "a block that is no block entity, but the registry says it is one";
    }
    if (cause == Cause.NOT_BOOLEAN) {
      return "properties that are `true` or `false`, but the registry gives others";
    }
    return "a property the registry does not list for the block";
  }

  /// `AE8005` to `AE8007`: the lock, a locked jar or a library cannot be used.
  static void lock(Explainer explainer, Draft draft) {
    String name = draft.finding() instanceof Finding.Named named ? named.name() : "world.lock";
    Cause cause = draft.finding().cause();
    Code code = draft.finding().code();
    boolean hasClassScanReason =
        draft.finding() instanceof Finding.Named named && named.hasClassScanReason();

    boolean componentManifest = code == Code.LOCK_COMPONENT && cause == Cause.INVALID_MEMBERS;
    if (draft.finding() instanceof Finding.Named named && named.batchAdvice()) {
      draft.category(Category.COMPONENT).reference("contracts/component-versions.md");
      draft.summary(named.reason());
      return;
    }
    // The finding's message already carries the class scan reason or the missing prerequisite.
    if (!hasClassScanReason) {
      if (componentManifest) {
        draft.category(Category.COMPONENT).reference("contracts/schemas/component.schema.json");
      } else {
        draft.category(Category.ENVIRONMENT).reference("contracts/schemas/lock.schema.json");
      }
      lockSummary(draft, name);
    }

    if (componentManifest) {
      descriptor(draft);
    } else {
      lockStep(draft, name, cause);
    }
  }

  /// Give the next action for the failed lock, descriptor or archive check.
  private static void lockStep(Draft draft, String name, Cause cause) {
    if (draft.finding().code() == Code.LOCK_LIBRARY) {
      library(draft, name, cause);
    } else if (cause == Cause.MISSING) {
      draft.step(
          "Put the file `world.lock` names into `.ae-world/components/` (or `.ae-world/libraries/` for a"
              + " library), or remove it from the lock and from `uses`.");
    } else if (cause == Cause.FINGERPRINT_MISMATCH) {
      draft.step(
          "The file no longer has the digest `world.lock` names. Put back the exact file the lock was"
              + " written for, or, if you meant to upgrade it, change its digest in `world.lock`.");
    } else if (cause == Cause.INVALID_MEMBERS || cause == Cause.NOT_A_VALUE) {
      draft.step("Fix `world.lock` so it is a JSON object of `components` and `libraries`.");
    } else if (cause == Cause.UNSUPPORTED_API) {
      draft
          .category(Category.COMPONENT)
          .step(
              "Update ae to a version that supports the API level in component.json, "
                  + "or install a version of the component built for this ae.");
    } else if (cause == Cause.UNKNOWN_REQUIREMENT) {
      draft
          .category(Category.COMPONENT)
          .step(
              "Add each component that this one requires and the world does not lock, with `ae"
                  + " component add`, then this one. A component that requires itself needs a"
                  + " fixed build from its author.");
    } else {
      draft
          .category(Category.COMPONENT)
          .step(
              "The jar itself is malformed. Get a fresh build from its author and lock that one.");
    }
  }

  /// A newer Engine may recognize an extra member, while an invalid value needs a corrected jar.
  private static void descriptor(Draft draft) {
    if (draft.finding() instanceof Finding.Named named && !named.reason().isEmpty()) {
      draft.summary(named.reason());
      if (named.reason().contains("This component may need a newer ae.")) {
        draft.step(
            "This component may need a newer `ae`. Update `ae` first or fix `component.json`.");
        return;
      }
    }
    draft.step(
        "Fix `component.json` at the indicated member and rebuild the component. "
            + "The optional members are `minimumVersions`, `compatibleSince`, `authoring` and `studio`.");
  }

  /// The default summary already identifies the missing dependency, when the loader knows it.
  private static void lockSummary(Draft draft, String name) {
    var finding = draft.finding();
    if (finding.cause() == Cause.UNKNOWN_REQUIREMENT
        && finding instanceof Finding.Named named
        && !named.reason().isEmpty()) return;
    String what =
        finding.code() == Code.LOCK_FILE
            ? "`world.lock`"
            : finding.code() == Code.LOCK_COMPONENT
                ? "the component `" + name + "`"
                : "the library `" + name + "`";
    draft.summary(
        what
            + " cannot be loaded ("
            + Prose.words(finding.cause())
            + "), so no kind it would register is available and no design file can be bound.");
  }

  /// The next step for a library that cannot be used. A component's library is locked under the
  /// component's id, so putting it back names that component. Edits are kept only under another id,
  /// since `ae component add` refuses another library under the component's, and their elements
  /// need names the component's library does not hold, or a plan refuses both.
  private static void library(Draft draft, String id, Cause cause) {
    String again =
        "`ae component add "
            + id
            + " --distribution <file> --version <version>` with the locked version, or `ae"
            + " component add --file` with the locked jar";
    if (cause == Cause.MISSING) {
      draft.step(
          "First remove any file, link or other entry that is at the library's place in"
              + " `.ae-world/libraries/`. Then put the library's directory there, or remove it from the"
              + " lock. For a library that a component carries, restore it with "
              + again
              + ".");
      return;
    }
    if (cause == Cause.FINGERPRINT_MISMATCH) {
      draft.step(
          "The files of the library no longer have the digest `world.lock` names. Put back the exact"
              + " files the lock was written for. For a library that a component carries, remove its"
              + " directory and run "
              + again
              + ".");
      draft.step(
          "To keep edits of a library that a component carries, lock a copy under another id and"
              + " give its elements other names. If the component is no longer to supply them,"
              + " remove its own entry in `libraries` instead; adding the component again locks it"
              + " again.");
      return;
    }
    if (cause == Cause.NOT_A_FILE) {
      draft.step(
          "Remove the symbolic link, or other entry that is neither a file nor a directory, from"
              + " the library's directory, and put back the file it stands for if the library had"
              + " one.");
      return;
    }

    if (cause == Cause.NOT_A_VALUE || cause == Cause.INVALID_MEMBERS) {
      draft.reference("contracts/schemas/library.schema.json");
    }
    String fix =
        cause == Cause.NOT_LOCKED
            ? "Lock each component its `library.json` lists in `uses`, or remove the id from `uses`."
            : "Give the library a `library.json` at its top: a JSON object whose `uses` lists"
                + " component ids.";
    draft.step(fix);
    draft.step(
        "A change to the library's files changes its digest: move its directory to"
            + " `.ae-world/libraries/<digest>/` with the new digest and write that digest in `world.lock`. For"
            + " a library that a component carries, put back the component's files instead, or tell"
            + " the component's author.");
  }

  /// `AE8021`: a component's jar holds a nested part its `component.json` does not declare, or
  /// declares one the jar does not hold.
  static void part(Draft draft) {
    String name = draft.finding() instanceof Finding.Named named ? named.name() : "";
    boolean missing = draft.finding().cause() == Cause.MISSING_PART;
    draft
        .category(Category.COMPONENT)
        .summary(
            "The jar of the component `"
                + name
                + "` "
                + (missing
                    ? "lacks a part its `component.json` declares"
                    : "holds a part it does not declare")
                + " ("
                + Prose.words(draft.finding().cause())
                + "), so nothing is loaded: a load with any finding registers no component.")
        .step(
            missing
                ? "Put the part at `META-INF/assembly/authoring.jar` or `META-INF/assembly/studio.jar`,"
                    + " or remove the `authoring` or `studio` member that declares it."
                : "Declare the part with an `authoring` or a `studio` member in `component.json`, or"
                    + " remove the file from the jar; nothing else may sit under"
                    + " `META-INF/assembly/` but the files of a library under"
                    + " `META-INF/assembly/library/`, with paths of at most 200 characters made of"
                    + " lowercase letters, digits, `_`, `-` and single dots.")
        .step(
            "Either change makes a new jar, so lock it: `world.lock` still names the digest of the"
                + " jar as it was.");
  }

  /// The worker refuses an authoring part and loads none of the site's authoring parts.
  static void authoringPart(Draft draft) {
    String name = "";
    String reason = "";
    if (draft.finding() instanceof Finding.Named named) {
      name = named.name();
      reason = named.reason();
    }
    // Text for a terminal shows the summary and the first step, so the reason is part of the
    // summary.
    String consequence =
        reason.isEmpty()
            ? ", so it loads no authoring part of the world and no tool or solver runs."
            : ". "
                + reason
                + " The worker loads no authoring part of the world, so no tool or solver runs.";
    draft
        .category(Category.COMPONENT)
        .summary(
            "The worker cannot load the authoring part of the component `"
                + name
                + "` ("
                + Prose.words(draft.finding().cause())
                + ")"
                + consequence
                + " Plans are not affected.");
    // Whoever meets these two most often holds another author's jar and cannot rebuild it.
    if (draft.finding().cause() == Cause.UNSUPPORTED_API) {
      draft.step(
          "Update `ae`, or lock a release of the component built for an authoring API level this"
              + " `ae` loads.");
      return;
    }
    if (draft.finding().cause() == Cause.SOCKET_MISMATCH) {
      draft
          .reference("contracts/authoring-sockets.md")
          .step("Correct the two registrations and lock the updated jar of `" + name + "`.");
      return;
    }
    if (!reason.isEmpty()) {
      draft.step(
          "Lock a release of the component that loads, or report this finding to its author. No"
              + " change to a design file fixes it.");
      return;
    }
    draft
        .step(
            "Rebuild the authoring part as the cause says, against the authoring API level the"
                + " worker accepts, with its entry and exports named in the `authoring` member of"
                + " `component.json`.")
        .step(
            "The fix makes a new jar, so lock it: `world.lock` still names the digest of the jar as it"
                + " was.");
  }

  /// `AE8008`, `AE8010` to `AE8012`, `AE8014` and `AE8015`: a component or block pack that cannot
  /// register.
  static void component(Explainer explainer, Draft draft) {
    String name = draft.finding() instanceof Finding.Named named ? named.name() : "";
    if (draft.finding() instanceof Finding.Named named
        && named.code() == Code.REGISTRATION
        && !named.reason().isEmpty()) {
      String action = SOCKET_STEPS.getOrDefault(named.cause(), "");
      if (!action.isEmpty()) {
        draft.category(Category.COMPONENT).reference("contracts/sockets.md").step(action);
        return;
      }
      draft
          .category(Category.COMPONENT)
          .reference("contracts/aspects.md")
          .step(
              "Check the aspect declaration, claim or field requirement, then rebuild and lock "
                  + "the corrected jar.");
      return;
    }
    draft
        .category(Category.COMPONENT)
        .summary(
            "A locked component or block pack cannot register `"
                + name
                + "` ("
                + Prose.words(draft.finding().cause())
                + "). This is a problem in the component, not in the designs; until it loads, none"
                + " of its kinds can be bound.")
        .fact("registration", name)
        .step(
            "Report it to the component's author with this finding, and lock a version that"
                + " registers cleanly. No change to a design file fixes it.");
  }

  private static final Map<Cause, String> SOCKET_STEPS =
      Map.of(
          Cause.SOCKET_OWNER, "Open the socket in the component that owns it.",
          Cause.SOCKET_REQUIREMENT, "Add the owner to requires or remove the offer.",
          Cause.SOCKET_MISSING, "Check the socket name and the installed version of its owner.",
          Cause.SOCKET_DUPLICATE, "Keep one socket declaration.",
          Cause.SOCKET_TYPE,
              "Export the public interface from the owner and implement it in each offer.",
          Cause.SOCKET_WORD, "Rename or remove offers until each word occurs once in this socket.",
          Cause.SOCKET_EARLY, "Read the offers when lowering an element.");
}
