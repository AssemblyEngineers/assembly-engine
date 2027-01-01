package org.assemblyengine.engine.language.explain;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.editor.Explanation.Category;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.Explainer.Located;
import org.assemblyengine.engine.language.syntax.Tokens.Token;
import org.jspecify.annotations.Nullable;

/// Explains `AE3003`: an extension element that cannot be lowered, above all because a read it
/// declares names an element that cannot be read.
///
/// What an element reads is the kind's declared reads, and the element it reads is the name its
/// element member holds, or the member's default when the block leaves it out; both come from the
/// compile, so the explanation says exactly which read failed and why. A candidate is offered only
/// when it passes the same test the lowering applies before it calls any lowerer.
final class ReadExplanations {
  private ReadExplanations() {}

  /// The element a finding names, with its declaration and its kind.
  private record Subject(
      String name, EditorQueries.Declaration declaration, EditorResult.Kind kind) {}

  /// `AE3003` by its cause.
  static void lowering(Explainer explainer, Draft draft, Located at) {
    String name = explainer.queries().identity(((Finding.Named) draft.finding()).name());
    draft.fact("element", name);
    Optional<Subject> subject = subject(explainer, name);
    if (subject.isEmpty()) return;

    Subject element = subject.orElseThrow();
    draft.fact("kind", element.kind().name()).fact("component", element.kind().component());
    Cause cause = draft.finding().cause();
    if (cause == Cause.UNKNOWN_READ) {
      unknownRead(explainer, draft, element);
    } else if (cause == Cause.DEPENDENCY) {
      dependency(explainer, draft, element);
    } else if (cause == Cause.CYCLE) {
      cycle(explainer, draft, element);
    } else if (cause == Cause.REFUSED) {
      refused(explainer, draft, element);
    } else if (COMPONENT_CAUSES.contains(cause)) {
      componentDefect(draft, element);
    }
  }

  /// Causes of a lowerer whose output breaks the extension contract, which no design edit fixes.
  private static final Set<Cause> COMPONENT_CAUSES =
      Set.of(
          Cause.FOREIGN_ROLE,
          Cause.DUPLICATE_MARK,
          Cause.DUPLICATE_SLOT,
          Cause.MALFORMED_RESOURCE_ID,
          Cause.MALFORMED_PROPERTY,
          Cause.MALFORMED_TAG,
          Cause.MALFORMED_REPORT,
          Cause.UNDECLARED_FEATURE,
          Cause.DUPLICATE_FEATURE,
          Cause.FEATURE_TYPE,
          Cause.MISSING_FEATURE,
          Cause.TERMINAL_OUTSIDE,
          Cause.TERMINAL_INWARD);

  /// The element's declaration and registered kind, when both are unambiguous.
  private static Optional<Subject> subject(Explainer explainer, String name) {
    List<EditorQueries.Declaration> declared =
        explainer.declarations().getOrDefault(name, List.of());
    if (declared.size() != 1) return Optional.empty();
    EditorQueries.Declaration declaration = declared.getFirst();
    return explainer
        .kind(declaration.path(), declaration.block())
        .map(kind -> new Subject(name, declaration, kind));
  }

  /// A name an element member holds, with where it is written, which a default is not.
  private record Target(String name, Optional<Token> written) {}

  /// Why one read cannot be made, the elements it could be made of instead, the one of them whose
  /// name alone is close to the written one, and the closest of those whose names are close.
  private record Broken(
      EditorResult.KindRead read,
      Optional<Token> value,
      String target,
      String reason,
      List<Subject> candidates,
      Optional<String> near,
      List<String> close) {
    private Broken {
      candidates = List.copyOf(candidates);
      close = List.copyOf(close);
    }
  }

  /// The most elements a finding's candidates name. Every finding of a site can have the same
  /// candidates, so naming them all would make the text of a site grow with the square of their
  /// number.
  private static final int LISTED = 20;

  /// The elements a read could name by their kind alone, in name order.
  private record Published(List<Subject> subjects, Near.Names names) {}

  /// The elements of one compile as its reads can name them, worked out once for all its findings.
  /// Walking every declaration for each finding takes the square of their number.
  static final class Nameable {
    private final Explainer explainer;
    // By the feature read, and by the empty string for a read any extension element can answer.
    private final Map<String, Published> published = new LinkedHashMap<>();
    // The elements whose element members name each name, made on the first ask.
    private @Nullable Map<String, List<String>> readers;

    Nameable(Explainer explainer) {
      this.explainer = explainer;
    }

    /// The elements whose kind passes a read's check.
    private Published published(EditorResult.KindRead read) {
      String feature = read.read() == EditorResult.ReadKind.FEATURE ? read.target() : "";
      return published.computeIfAbsent(feature, this::passing);
    }

    /// The extension elements of one declaration each, whose kind publishes the feature when one is
    /// given.
    private Published passing(String feature) {
      List<Subject> passing =
          explainer.declarations().keySet().stream()
              .sorted(CodePointOrder.INSTANCE)
              .flatMap(name -> subject(explainer, name).stream())
              .filter(found -> feature.isEmpty() || publishes(found.kind(), feature))
              .toList();
      return new Published(
          passing, explainer.queries().elementNames(passing.stream().map(Subject::name).toList()));
    }

    /// An element and every element that reads it, directly or through others. Naming one of them
    /// in the element would close a loop.
    private Set<String> withReaders(String name) {
      Map<String, List<String>> by = readers();
      var found = new LinkedHashSet<String>();
      var next = new ArrayDeque<String>();
      found.add(name);
      next.add(name);
      while (!next.isEmpty()) {
        for (String reader : by.getOrDefault(next.remove(), List.of())) {
          if (found.add(reader)) next.add(reader);
        }
      }
      return found;
    }

    /// The read edges of the elements, turned around.
    private Map<String, List<String>> readers() {
      Map<String, List<String>> found = readers;
      if (found != null) {
        return found;
      }

      var made = new LinkedHashMap<String, List<String>>();
      explainer
          .declarations()
          .keySet()
          .forEach(name ->
              subject(explainer, name)
                  .ifPresent(reader ->
                      publishers(explainer, reader)
                          .forEach(read ->
                              made.computeIfAbsent(read, _ -> new ArrayList<>()).add(name))));
      readers = made;
      return made;
    }
  }

  /// `unknown_read`: a read whose element member names nothing that can be read.
  private static void unknownRead(Explainer explainer, Draft draft, Subject element) {
    // Only the first broken read is explained, and its candidates can be every other element, so
    // no later read is looked at.
    Optional<Broken> broken =
        element.kind().reads().stream()
            .flatMap(read -> check(explainer, element, read).stream())
            .findFirst();
    if (broken.isEmpty()) return;

    Broken first = broken.orElseThrow();
    String what = readText(first.read());
    draft
        .summary(
            "`"
                + element.name()
                + "` cannot read `"
                + first.target()
                + "` through `"
                + first.read().member()
                + "`: `"
                + element.kind().name()
                + "` reads "
                + what
                + " of the element `"
                + first.read().member()
                + "` names, and "
                + first.reason()
                + "."
                + (first.value().isPresent()
                    ? ""
                    : " The block leaves `"
                        + first.read().member()
                        + "` out, so it names its default."))
        .fact("member", first.read().member())
        .fact("target", first.target())
        .fact("requires", what.replace("`", ""));
    candidateFacts(draft, first);
    first
        .value()
        .ifPresent(token ->
            draft.related(
                Explainer.range(element.declaration().path(), token.start(), token.end()),
                "`" + first.read().member() + "` names `" + first.target() + "` here."));
    declaration(explainer, first.target())
        .ifPresent(target ->
            draft.related(
                Explainer.range(
                    target.path(), target.block().name().start(), target.block().name().end()),
                "`"
                    + first.target()
                    + "` is declared here as "
                    + Explainer.label(target.block())
                    + "."));
    first.near().ifPresent(name -> explainer.definition(draft, name));
    steps(explainer, draft, element, first);
  }

  /// The candidates as a finding lists them, those whose names are close to the written one before
  /// the others, which are in name order, and how many it does not list.
  private static void candidateFacts(Draft draft, Broken broken) {
    var listed = new LinkedHashSet<>(broken.close());
    for (Subject candidate : broken.candidates()) {
      if (listed.size() == LISTED) break;
      listed.add(candidate.name());
    }
    draft.fact("candidates", String.join(", ", listed));
    int omitted = broken.candidates().size() - listed.size();
    if (omitted > 0) draft.fact("candidatesOmitted", Integer.toString(omitted));
  }

  /// The steps for a broken read: a verified candidate with an example, or how to provide one.
  private static void steps(Explainer explainer, Draft draft, Subject element, Broken broken) {
    if (broken.candidates().isEmpty()) {
      draft.step(
          "No element of the assembly can be read through `"
              + broken.read().member()
              + "`. Declare an element of an extension kind"
              + (broken.read().read() == EditorResult.ReadKind.FEATURE
                  ? " that publishes the feature `" + broken.read().target() + "`"
                  : "")
              + " and name it in `"
              + broken.read().member()
              + "`.");
      return;
    }

    replacementStep(explainer, draft, element, broken, preferredCandidate(explainer, broken));
    intendedTargetStep(explainer, draft, broken);
  }

  /// A verified publisher, with whether the written name uniquely suggests this publisher.
  private record Candidate(EditorQueries.Declaration declaration, boolean correctsSpelling) {
    String name() {
      return declaration.block().name().spelling();
    }
  }

  /// A unique near match can repair a typo. Otherwise the first candidate in name order is only an
  /// example, since choosing another publisher can change the element's cells.
  private static Candidate preferredCandidate(Explainer explainer, Broken broken) {
    return broken
        .near()
        .map(name -> new Candidate(declaration(explainer, name).orElseThrow(), true))
        .orElseGet(() -> new Candidate(broken.candidates().getFirst().declaration(), false));
  }

  /// Replaces only the token that named the unreadable element, including inside a list. An element
  /// is named by a bare word, so a string would be refused.
  private static void spellingFix(
      Draft draft, Subject element, Broken broken, Candidate candidate, Token token) {
    String name = candidate.name();
    draft
        .summary(
            draft.summaryText() + " `" + name + "`, which can be read, is spelled almost the same.")
        .fix(
            new Explanation.Fix(
                "Change `" + broken.target() + "` to `" + name + "`",
                "`" + element.name() + "` reads " + readText(broken.read()) + " of `" + name + "`.",
                List.of(
                    new Explanation.Edit(
                        Explainer.range(element.declaration().path(), token.start(), token.end()),
                        name)),
                true));
  }

  /// A replacement that passes the declaration check may still yield different cells.
  private static void replacementStep(
      Explainer explainer, Draft draft, Subject element, Broken broken, Candidate candidate) {
    String name = candidate.name();
    EditorQueries.Declaration source = element.declaration();
    String example =
        broken
            .value()
            .map(token ->
                explainer.rewritten(
                    source.path(), source.block(), token.start(), token.end(), name))
            .orElse("");
    if (candidate.correctsSpelling()) {
      broken.value().ifPresent(token -> spellingFix(draft, element, broken, candidate, token));
    }
    draft.step(
        "Name an element that can be read instead, such as `"
            + name
            + "` ("
            + Explainer.label(candidate.declaration().block())
            + " in `"
            + candidate.declaration().path()
            + "`)"
            + (broken.candidates().size() > 1
                ? "; " + others(broken.candidates(), name) + " also pass this check"
                : "")
            + ".",
        example);
    if (setsCells(broken.read())) {
      draft.detail(
          "Naming another element changes what `"
              + element.name()
              + "` is built from: it reads "
              + readText(broken.read())
              + " of that element. Whether the element sets any cells under that role is only known"
              + " once it is lowered against a snapshot, so the check above cannot promise it.");
    }
  }

  /// A reader that wants the original target needs a publisher of the required kind.
  private static void intendedTargetStep(Explainer explainer, Draft draft, Broken broken) {
    String text =
        "If you did mean `"
            + broken.target()
            + "`, it has to be an extension element"
            + switch (broken.read().read()) {
              case FEATURE -> " whose kind publishes the feature `" + broken.read().target() + "`";
              case DIGEST -> "";
              case FACET, COMPOSED_FACET ->
                  ", whose cells under `" + broken.read().target() + "` this read takes";
            }
            + ". Change its block type to such a kind.";
    // The block type to change is the target's, which may be in the site's own files.
    if (isSiteElement(explainer, broken.target())) {
      draft.stepElsewhere(text);
    } else {
      draft.step(text);
    }
  }

  /// Whether the one declaration of a name is in the site's own files.
  private static boolean isSiteElement(Explainer explainer, String name) {
    return declaration(explainer, name)
        .filter(found -> explainer.queries().library(found.path()).isEmpty())
        .isPresent();
  }

  /// Whether a read takes the cells its publisher sets, which are only known once it is lowered.
  private static boolean setsCells(EditorResult.KindRead read) {
    return read.read() == EditorResult.ReadKind.FACET
        || read.read() == EditorResult.ReadKind.COMPOSED_FACET;
  }

  /// The other candidates, at most five, named briefly.
  private static String others(List<Subject> candidates, String shown) {
    return String.join(
        ", ",
        candidates.stream()
            .map(c -> c.declaration().block().name().spelling())
            .filter(name -> !name.equals(shown))
            .limit(5)
            .map(name -> "`" + name + "`")
            .toList());
  }

  /// Checks one read the way lowering does before it calls a lowerer, and gives the first name it
  /// goes through that cannot be read.
  private static Optional<Broken> check(
      Explainer explainer, Subject element, EditorResult.KindRead read) {
    for (Target named : targets(explainer, element, read.member())) {
      Optional<Broken> broken = check(explainer, element, read, named);
      if (broken.isPresent()) return broken;
    }
    return Optional.empty();
  }

  /// Checks the read through one name an element member holds.
  private static Optional<Broken> check(
      Explainer explainer, Subject element, EditorResult.KindRead read, Target named) {
    return unreadable(explainer, read, named.name())
        .map(reason -> broken(explainer, element, read, named, reason));
  }

  /// Why a name cannot be read, or nothing when it can.
  private static Optional<String> unreadable(
      Explainer explainer, EditorResult.KindRead read, String target) {
    Optional<EditorQueries.Declaration> declared = declaration(explainer, target);
    if (declared.isEmpty()) {
      return Optional.of("no design file declares `" + target + "`");
    }
    Optional<EditorResult.Kind> kind =
        explainer.kind(declared.orElseThrow().path(), declared.orElseThrow().block());
    if (kind.isEmpty()) {
      String type = declared.orElseThrow().block().kind().spelling();
      return Optional.of(
          "`"
              + target
              + "` is a `"
              + type
              + "` block, which is not an extension element and publishes no facets or features");
    }
    if (read.read() == EditorResult.ReadKind.FEATURE
        && !publishes(kind.orElseThrow(), read.target())) {
      return Optional.of(
          "`"
              + target
              + "` is a `"
              + kind.orElseThrow().name()
              + "`, which does not publish the feature `"
              + read.target()
              + "`");
    }
    return Optional.empty();
  }

  /// A broken read with its candidates: the elements that pass the lowering's check, which are the
  /// extension elements other than the reader whose kind publishes the feature when the read is of
  /// one, and that do not read the reader.
  private static Broken broken(
      Explainer explainer,
      Subject element,
      EditorResult.KindRead read,
      Target named,
      String reason) {
    Nameable nameable = explainer.nameable();
    Published published = nameable.published(read);
    Set<String> loops = nameable.withReaders(element.name());
    List<Subject> candidates =
        published.subjects().stream()
            .filter(candidate -> !loops.contains(candidate.name()))
            .toList();
    return new Broken(
        read,
        named.written(),
        named.name(),
        reason,
        candidates,
        published.names().single(named.name(), loops),
        published.names().closest(named.name(), loops, LISTED));
  }

  private static boolean publishes(EditorResult.Kind kind, String feature) {
    return kind.features().stream().anyMatch(f -> f.name().equals(feature));
  }

  /// The one declaration of a name.
  private static Optional<EditorQueries.Declaration> declaration(Explainer explainer, String name) {
    List<EditorQueries.Declaration> declared =
        explainer.declarations().getOrDefault(name, List.of());
    return declared.size() == 1 ? Optional.of(declared.getFirst()) : Optional.empty();
  }

  /// The names an element member holds, in the order written: the one value of a member of type
  /// `ELEMENT` and the items of the list of a member of type `ELEMENTS`, from the words and
  /// complete strings of the element's block. A member of type `ELEMENT` the block leaves out holds
  /// its default.
  private static List<Target> targets(Explainer explainer, Subject element, String member) {
    String type = element.kind().members().getOrDefault(member, "");
    var written =
        element.declaration().block().members().stream()
            .filter(m -> m.name().spelling().equals(member))
            .findFirst();
    if (written.isEmpty()) {
      return "ELEMENT".equals(type)
          ? element.kind().namedDefault(member).stream()
              .map(name -> new Target(explainer.queries().identity(name), Optional.empty()))
              .toList()
          : List.of();
    }
    return EditorQueries.elementNames(type, written.orElseThrow()).stream()
        .flatMap(token ->
            EditorQueries.named(token).stream()
                .map(name -> new Target(explainer.queries().identity(name), Optional.of(token))))
        .toList();
  }

  /// What a read takes, as a reader would say it.
  private static String readText(EditorResult.KindRead read) {
    return switch (read.read()) {
      case FEATURE -> "the feature `" + read.target() + "`";
      case FACET -> "the `" + read.target() + "` facet";
      case COMPOSED_FACET -> "the composed `" + read.target() + "` facet";
      case DIGEST -> "the digest";
    };
  }

  /// `dependency`: the element reads one that cannot be lowered itself.
  private static void dependency(Explainer explainer, Draft draft, Subject element) {
    Map<String, Finding> failed = explainer.loweringFindings();
    for (String publisher : publishers(explainer, element)) {
      // An element a lowerer's read refused has a finding of `AE3510` that names the setting.
      Finding root = failed.getOrDefault(publisher, explainer.settingRefusals().get(publisher));
      if (root == null || publisher.equals(element.name())) continue;
      // An element of a locked library cannot be edited, so nothing is ordered of it.
      boolean locked =
          declaration(explainer, publisher)
              .filter(found -> explainer.queries().library(found.path()).isPresent())
              .isPresent();
      draft
          .root(root)
          .fact("depends_on", publisher)
          .summary(
              "`"
                  + element.name()
                  + "` cannot be lowered because it reads `"
                  + publisher
                  + "`, which cannot be lowered itself ("
                  + Prose.words(root.cause())
                  + "). This is a consequence"
                  + (locked
                      ? " of the finding on `"
                          + publisher
                          + "`, an element of a locked library, and clears when that one does."
                      : ": fix `" + publisher + "` and this finding clears with it."));
      String first = "Fix the finding on `" + publisher + "` first.";
      // A missing setting is the site's to write, wherever the element that needs it is.
      if (root.code() == Code.SETTING || isSiteElement(explainer, publisher)) {
        draft.stepElsewhere(first);
      } else {
        draft.step(first);
      }
      return;
    }
  }

  /// `cycle`: the element is in a loop of elements that read each other.
  private static void cycle(Explainer explainer, Draft draft, Subject element) {
    List<String> path = loop(explainer, element.name(), element.name(), new LinkedHashSet<>());
    if (path.isEmpty()) return;
    draft
        .summary(
            "`"
                + element.name()
                + "` is in a loop of elements that read each other: "
                + String.join(" reads ", path.stream().map(n -> "`" + n + "`").toList())
                + ". Each element is lowered after the ones it reads, so no order can lower any of"
                + " them.")
        .fact("loop", String.join(" -> ", path))
        .step("Break the loop by changing one element member so it names an element outside it.");
    // The path ends at the element it starts from.
    List<String> own =
        path.stream()
            .distinct()
            .filter(name -> isSiteElement(explainer, name))
            .map(name -> "`" + name + "`")
            .toList();
    if (!own.isEmpty()) {
      draft.stepIfLocked(
          "Break the loop by changing an element member of "
              + String.join(" or ", own)
              + " so it names an element outside it.");
    }
  }

  /// A path of read edges from an element back to the start, or none.
  private static List<String> loop(Explainer explainer, String start, String at, Set<String> seen) {
    if (!seen.add(at)) return List.of();
    Optional<Subject> subject = subject(explainer, at);
    if (subject.isEmpty()) return List.of();
    for (String next : publishers(explainer, subject.orElseThrow())) {
      if (next.equals(start)) return List.of(at, start);
      List<String> rest = loop(explainer, start, next, seen);
      if (!rest.isEmpty()) {
        var path = new ArrayList<String>();
        path.add(at);
        path.addAll(rest);
        return path;
      }
    }
    return List.of();
  }

  /// The elements an element's element members name, in the kind's member order.
  private static List<String> publishers(Explainer explainer, Subject element) {
    var names = new ArrayList<String>();
    element
        .kind()
        .members()
        .forEach((member, type) ->
            targets(explainer, element, member).forEach(target -> names.add(target.name())));
    return names;
  }

  /// `refused`: the kind's lowerer refused the element's members.
  private static void refused(Explainer explainer, Draft draft, Subject element) {
    Block block = element.declaration().block();
    String members =
        String.join(
            ", ",
            block.members().stream()
                .map(m ->
                    "`"
                        + m.name().spelling()
                        + " = "
                        + (m.value().isEmpty()
                            ? ""
                            : explainer
                                .slice(
                                    element.declaration().path(),
                                    m.value().getFirst().start(),
                                    Explainer.memberEnd(m))
                                .replace("\n", " "))
                        + "`")
                .toList());
    // A lowerer that gave a reason has said more than this sentence can, and the finding's message
    // already holds it, so that message stays the summary.
    if (((Finding.Named) draft.finding()).reason().isEmpty()) {
      draft.summary(
          "The `"
              + element.kind().component()
              + "` component refused to lower `"
              + element.name()
              + "` with the members it has: "
              + members
              + ". The members are well formed, but the kind does not accept these values"
              + " together.");
    }
    draft
        .fact("members", members)
        .step(
            "Change the members to values `"
                + element.kind().name()
                + "` accepts. The component decides what it accepts; its documentation for `"
                + element.kind().name()
                + "` is the place to check.");
    element
        .kind()
        .docs()
        .ifPresent(docs -> draft.detail("`" + element.kind().name() + "`: " + docs.summary()));
  }

  /// Output of a component that breaks the extension contract: a component defect. A report is made
  /// after composition, so a broken one costs its element no cells.
  private static void componentDefect(Draft draft, Subject element) {
    String component = element.kind().component();
    boolean report = draft.finding().cause() == Cause.MALFORMED_REPORT;
    draft
        .category(Category.COMPONENT)
        .summary(
            "The `"
                + component
                + "` component broke the extension contract while "
                + (report ? "reporting on" : "lowering")
                + " `"
                + element.name()
                + "` ("
                + Prose.words(draft.finding().cause())
                + "). This is a defect in the component, not in the design, and no change to `"
                + element.name()
                + "` is known to fix it.")
        .stepElsewhere(
            "Report it to the author of `"
                + component
                + "` with this finding's code and cause, the kind `"
                + element.kind().name()
                + "` and the element's members. Until it is fixed, "
                + (report
                    ? "the plan is blocked and has no report for this element."
                    : "other elements still plan; only this one sets no cells."));
  }
}
