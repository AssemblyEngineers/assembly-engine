package org.assemblyengine.engine.core;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/// A coded diagnostic about a design, placed in a file. The catalog gives the code, cause and
/// default message. A grammar failure can instead name a missing delimiter.
///
/// A finding is only built with a cause its code takes, and with a name exactly when the code's
/// template has a place for one, so every finding's message is complete. A pairing that breaks this
/// is a bug in the engine and throws [EngineFault].
///
/// A finding may also be about cells of the world, which it keeps beside its message because a
/// message holds no coordinate. A refused element may show the reason its lowerer gave, a refused
/// class scan shows examples of the rules the jar breaks, a finding of a span shows its label, a
/// finding of a shared stretch the two elements it is between and a finding of cells taken from a
/// solved element the other element of the pair.
public sealed interface Finding {
  /// The finding's code.
  Code code();

  /// The cause kind, one the code takes.
  Cause cause();

  /// Where the finding is.
  Place place();

  /// Exact ranges, primary first, when the finding has written evidence.
  default List<Origin> marks() {
    return List.of();
  }

  /// The cells of the world the finding is about, none for most findings.
  default FindingCells cells() {
    return FindingCells.NONE;
  }

  /// Whether the finding is a solve its element waits for: a cause the catalog gives the standing
  /// `pending`, rather than a finding propagated from one.
  default boolean pendingSolve() {
    return code().pendingCauses().contains(cause());
  }

  /// Whether the finding waits for a solver result rather than for a change to the design: a
  /// pending solve, or a lowering dependency propagated from pending solves alone.
  default boolean pending() {
    return pendingSolve()
        || (this instanceof Named named && named.propagation() == Propagation.PENDING_SOLVE);
  }

  /// What a reader has to do about a finding: an error blocks, a warning informs, and a pending
  /// finding waits for a solver result.
  enum Standing {
    ERROR,
    WARNING,
    PENDING;

    /// The standing of a finding: pending when it waits for a solve, a warning when its code is one
    /// or the plan downgraded it, and an error otherwise.
    ///
    /// @param downgraded the findings a `downgrade` block made warnings
    public static Standing of(Finding finding, Set<Finding> downgraded) {
      if (finding.pending()) return PENDING;
      return finding.code().warning() || downgraded.contains(finding) ? WARNING : ERROR;
    }

    /// The standing as the protocols write it.
    public String text() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /// What gave a lowering finding the cause `dependency`.
  enum Propagation {
    /// No failed prerequisite: the finding is not a dependency, or the lowerer read through a
    /// member the design left out.
    NONE,
    /// Failed prerequisites, at least one of which, or a read of the element's own lowerer, waits
    /// for something other than a solve.
    FAILED,
    /// Failed prerequisites that each wait for a solve alone.
    PENDING_SOLVE
  }

  /// The finding's message: a specific expectation or the filled catalog template.
  default String message() {
    return switch (this) {
      case Plain plain -> plain.expectation().isEmpty() ? messageWithCause() : plain.expectation();
      case Named named -> {
        String message =
            messageWithCause()
                .replace("{member}", named.name())
                .replace("{type}", named.name())
                .replace("{name}", named.name());
        if (named.reason().isEmpty()) yield message;
        if (named.code() == Code.ELEMENT_REFERENCE) {
          yield message + " This is the default for `" + named.reason() + "`.";
        }
        // The reason of a refused component says in full what the cause names.
        yield named.code() == Code.DISTRIBUTION_COMPONENT || named.code() == Code.COMPONENT_REMOVAL
            ? message.replace(": " + named.cause().text() + ".", ". ") + named.reason()
            : message.substring(0, message.length() - 1) + ": " + named.reason();
      }
    };
  }

  private String messageWithCause() {
    return code().template().replace("{cause}", cause().text());
  }

  /// The original block examined by design recovery. Offsets count code points in the captured
  /// file. An uncertain interval can guide advice but cannot authorize a trial.
  record SyntaxBlock(String digest, int start, int end, boolean proven) {}

  /// A finding that does not name a catalog part, and may specify an expectation.
  ///
  /// @param expectation the message that replaces the catalog's, empty for the catalog's own
  /// @param detail what exactly is wrong in a refused `servers.json`, for a person to read below
  ///   the message, empty for other findings; the message and the protocols leave it out
  /// @param advice the first step for this template finding, empty for catalog guidance
  /// @param syntaxBlock transient recovery evidence for trying edits against the same source
  record Plain(
      Code code,
      Cause cause,
      Place place,
      String expectation,
      String detail,
      List<Origin> marks,
      String advice,
      Optional<SyntaxBlock> syntaxBlock)
      implements Finding {
    /// Checks that the code takes the cause, that only a grammar error, missing option, template
    /// finding or snapshot dimension mismatch has an expectation, and that only `servers.json` has
    /// a detail.
    public Plain {
      marks = List.copyOf(marks);
      if (code.named() || !code.causes().contains(cause)) {
        throw new EngineFault(
            "finding-matches-catalog",
            code.text() + " with cause " + cause.text() + " and no name");
      }
      if (!expectation.isEmpty() && !allowsExpectation(code, cause)) {
        throw new EngineFault(
            "finding-expectation-matches-grammar", code.text() + " with cause " + cause.text());
      }
      if (!detail.isEmpty() && code != Code.SERVERS_FILE) {
        throw new EngineFault("finding-detail-matches-code", code.text());
      }
      if (!advice.isEmpty() && !code.templateFinding()) {
        throw new EngineFault("finding-advice-matches-code", code.text());
      }
    }

    /// Only these findings may replace the catalog message with a specific expectation.
    private static boolean allowsExpectation(Code code, Cause cause) {
      return code.templateFinding()
          || (code == Code.SYNTAX
              && (cause == Cause.NESTED_TOO_DEEP
                  || cause == Cause.UNEXPECTED_CHARACTER
                  || cause == Cause.UNEXPECTED_END))
          || (code == Code.COMMAND_LINE && cause == Cause.MISSING_OPTION)
          || (code == Code.SYNC_ANSWER && cause == Cause.OTHER_DIMENSION);
    }

    /// Recovery evidence accompanies the finding through terminal and editor projections. It does
    /// not change the diagnostic's identity or its stored representation.
    public Plain withSyntaxBlock(SyntaxBlock block) {
      return new Plain(code, cause, place, expectation, detail, marks, advice, Optional.of(block));
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof Plain plain
          && code == plain.code
          && cause == plain.cause
          && place.equals(plain.place)
          && expectation.equals(plain.expectation)
          && detail.equals(plain.detail)
          && marks.equals(plain.marks)
          && advice.equals(plain.advice);
    }

    @Override
    public int hashCode() {
      return Objects.hash(code, cause, place, expectation, detail, marks, advice);
    }

    /// A finding without recovery evidence.
    public Plain(
        Code code,
        Cause cause,
        Place place,
        String expectation,
        String detail,
        List<Origin> marks,
        String advice) {
      this(code, cause, place, expectation, detail, marks, advice, Optional.empty());
    }

    /// A marked finding with catalog guidance.
    public Plain(
        Code code,
        Cause cause,
        Place place,
        String expectation,
        String detail,
        List<Origin> marks) {
      this(code, cause, place, expectation, detail, marks, "");
    }

    /// An ordinary finding with no related sites.
    public Plain(Code code, Cause cause, Place place, String expectation, String detail) {
      this(code, cause, place, expectation, detail, List.of());
    }

    /// A finding with no detail.
    public Plain(Code code, Cause cause, Place place, String expectation) {
      this(code, cause, place, expectation, "");
    }

    /// A finding with the default catalog message.
    public Plain(Code code, Cause cause, Place place) {
      this(code, cause, place, "");
    }
  }

  /// A finding whose message names a member, a block type or an element.
  ///
  /// @param cells the cells the finding is about, none unless the code is one that has cells
  /// @param reason guidance for a malformed box, the detail of a refused lowerer or class scan, the
  ///   label of a span, the other element and the carried one of a shared stretch, the other
  ///   element of a pair of which one takes cells from a solved one, how to take out an element
  ///   that is still built, the field supplying a default of the wrong kind, or why shared claim
  ///   evidence cannot be verified, empty for other findings
  /// @param propagation what gave a lowering dependency finding its cause, [Propagation#NONE] for
  ///   every other finding
  /// @param provider the other endpoint of a release check, empty for other findings
  record Named(
      Code code,
      Cause cause,
      Place place,
      String name,
      FindingCells cells,
      String reason,
      Propagation propagation,
      String provider,
      List<Origin> marks)
      implements Finding {
    private static final Set<Cause> CLASS_SCAN_CAUSES =
        Set.of(
            Cause.NOT_A_CLASS,
            Cause.UNLISTED_CLASS,
            Cause.UNLISTED_SUPERTYPE,
            Cause.UNLISTED_MEMBER,
            Cause.RUN_DEPENDENT);
    private static final Set<Cause> REGISTRATION_DETAILS =
        Set.of(
            Cause.ASPECT_MEMBER_TYPE,
            Cause.ASPECT_OWNER,
            Cause.DUPLICATE_ASPECT,
            Cause.DUPLICATE_ASPECT_CLAIM,
            Cause.DUPLICATE_ASPECT_MEMBER,
            Cause.EMPTY_ASPECT,
            Cause.MISSING_ASPECT_MEMBER,
            Cause.MISSING_ASPECT_REQUIREMENT,
            Cause.SOCKET_DUPLICATE,
            Cause.SOCKET_EARLY,
            Cause.SOCKET_MISSING,
            Cause.SOCKET_OWNER,
            Cause.SOCKET_REQUIREMENT,
            Cause.SOCKET_TYPE,
            Cause.SOCKET_WORD,
            Cause.UNKNOWN_ASPECT);

    /// Checks that the code takes the cause and names a part, that only a code with cells has any,
    /// that only a refused element, an unknown read, an unmet requirement, a class scan, a jar
    /// entry that cannot be read, an unsupported authoring level, a part that threw while it
    /// loaded, a refused replacement or removal, an edited library, a span, a shared stretch, a
    /// pair with cells taken from a solved element or a default of the wrong kind has a reason, and
    /// that only a lowering dependency was propagated.
    public Named {
      marks = List.copyOf(marks);
      if (!code.named() || !code.causes().contains(cause)) {
        throw new EngineFault(
            "finding-matches-catalog", code.text() + " with cause " + cause.text() + " and a name");
      }

      if (cells.any() && !FindingCells.takenBy(code)) {
        throw new EngineFault(
            "finding-cells-match-code", code.text() + " is about no cell of the world");
      }

      if (!reason.isEmpty() && !takesReason(code, cause)) {
        throw new EngineFault(
            "finding-reason-matches-refusal",
            code.text() + " with cause " + cause.text() + " has no refusal");
      }

      if (propagation != Propagation.NONE
          && !(code == Code.LOWERING && cause == Cause.DEPENDENCY)) {
        throw new EngineFault(
            "finding-propagation-matches-dependency",
            code.text() + " with cause " + cause.text() + " was not propagated");
      }
    }

    /// Whether a finding of the code with the cause can show a reason beside its message.
    private static boolean takesReason(Code code, Cause cause) {
      return (code == Code.VALUE && cause == Cause.WRONG_TYPE)
          || referenceReason(code, cause)
          || updateRefusal(code, cause)
          || jarRefusal(code, cause)
          || code == Code.COMPONENT_REMOVAL
          || (code == Code.LOCK_COMPONENT && componentCause(cause))
          || (code == Code.REGISTRATION && REGISTRATION_DETAILS.contains(cause))
          || carriesCellReason(code);
    }

    /// These findings identify a span or the elements involved in a cell claim.
    private static boolean carriesCellReason(Code code) {
      return code == Code.PHYSICAL_UNCARRIED_SPAN
          || code == Code.PHYSICAL_EMPTY_SPAN
          || code == Code.PHYSICAL_SHARED_STRETCH
          || code == Code.TAKEN_FROM_SOLVED
          || code == Code.PLAN_STILL_BUILT
          || code == Code.SHARED_EVIDENCE;
    }

    /// The default field supplying a target, or the refusal of a lowering read.
    private static boolean referenceReason(Code code, Cause cause) {
      return (code == Code.ELEMENT_REFERENCE && cause == Cause.WRONG_KIND)
          || (code == Code.LOWERING && (cause == Cause.REFUSED || cause == Cause.UNKNOWN_READ));
    }

    /// Whether the reason says what stands in the way inside the jar of a refused component: an
    /// entry that cannot be read, a part built against a level this `ae` cannot load, or what a
    /// part threw while it loaded.
    private static boolean jarRefusal(Code code, Cause cause) {
      return (code == Code.DISTRIBUTION_COMPONENT && cause == Cause.NOT_A_COMPONENT)
          || (code == Code.AUTHORING_PART
              && (cause == Cause.UNSUPPORTED_API || cause == Cause.INVALID_ENTRY));
    }

    /// A locked component can give the details of a class, descriptor or release failure.
    private static boolean componentCause(Cause cause) {
      return CLASS_SCAN_CAUSES.contains(cause)
          || cause == Cause.UNKNOWN_REQUIREMENT
          || cause == Cause.INVALID_MEMBERS
          || releaseCause(cause);
    }

    /// Whether the finding refuses a change of a locked component or its library, so its reason can
    /// say how to go on.
    private static boolean updateRefusal(Code code, Cause cause) {
      return (code == Code.DISTRIBUTION_COMPONENT
              && (cause == Cause.LOCKED || cause == Cause.LIBRARY_LOCKED))
          || (code == Code.LOCK_LIBRARY
              && (cause == Cause.FINGERPRINT_MISMATCH
                  || cause == Cause.NOT_A_FILE
                  || cause == Cause.MISSING));
    }

    /// Whether the reason is what a class scan found, which the message already says in full. The
    /// reason of another refused component only adds to what the cause says.
    public boolean hasClassScanReason() {
      return code == Code.LOCK_COMPONENT && CLASS_SCAN_CAUSES.contains(cause) && !reason.isEmpty();
    }

    /// A release refusal carries its own action and is ordered by the edge that failed.
    public boolean releaseRefusal() {
      return code == Code.LOCK_COMPONENT && releaseCause(cause);
    }

    /// A minimum on a missing edge also gives its own batch action.
    public boolean batchAdvice() {
      return releaseRefusal()
          || (cause == Cause.UNKNOWN_REQUIREMENT && reason.contains("--replace"));
    }

    /// Release checks report each failing edge, even when a consumer has another unmet requirement.
    private static boolean releaseCause(Cause cause) {
      return cause == Cause.UNVERIFIABLE_RELEASE
          || cause == Cause.INVALID_PROVIDER_FLOOR
          || cause == Cause.PROVIDER_TOO_OLD
          || cause == Cause.CONSUMER_TOO_OLD;
    }

    /// A named finding with no related sites.
    public Named(
        Code code,
        Cause cause,
        Place place,
        String name,
        FindingCells cells,
        String reason,
        Propagation propagation,
        String provider) {
      this(code, cause, place, name, cells, reason, propagation, provider, List.of());
    }

    /// A named finding without a separate provider on a release edge.
    public Named(
        Code code,
        Cause cause,
        Place place,
        String name,
        FindingCells cells,
        String reason,
        Propagation propagation) {
      this(code, cause, place, name, cells, reason, propagation, "");
    }

    /// A named finding with no lowering dependency provenance.
    public Named(
        Code code, Cause cause, Place place, String name, FindingCells cells, String reason) {
      this(code, cause, place, name, cells, reason, Propagation.NONE);
    }

    /// A finding about no cell and with no reason.
    public Named(Code code, Cause cause, Place place, String name) {
      this(code, cause, place, name, FindingCells.NONE, "");
    }

    /// A finding about cells of the world.
    public Named(Code code, Cause cause, Place place, String name, FindingCells cells) {
      this(code, cause, place, name, cells, "");
    }

    /// A resolved default of the wrong kind. Several fields may share both the target and place.
    public static Named defaultReference(Place place, String name, String member) {
      return new Named(
          Code.ELEMENT_REFERENCE, Cause.WRONG_KIND, place, name, FindingCells.NONE, member);
    }

    /// The finding carried forward from one or more failed lowering prerequisites.
    ///
    /// @param propagation whether the prerequisites wait for a solve alone, never
    ///   [Propagation#NONE]
    public static Named dependency(Place place, String name, Propagation propagation) {
      return new Named(
          Code.LOWERING, Cause.DEPENDENCY, place, name, FindingCells.NONE, "", propagation);
    }

    /// The finding of an element with a read that cannot be read.
    ///
    /// @param unreadable what cannot be read, and what to do about it
    public static Named unknownRead(Place place, String name, String unreadable) {
      return new Named(
          Code.LOWERING, Cause.UNKNOWN_READ, place, name, FindingCells.NONE, unreadable);
    }

    /// The finding of a component that requires what the lock does not give it.
    ///
    /// @param unmet what is missing, and what to do about it
    public static Named unmetRequirement(Place place, String id, String unmet) {
      return new Named(
          Code.LOCK_COMPONENT, Cause.UNKNOWN_REQUIREMENT, place, id, FindingCells.NONE, unmet);
    }

    /// The finding of an element whose lowerer refused it.
    ///
    /// @param reason the lowerer's message, empty for none
    public static Named refused(Place place, String name, String reason) {
      return new Named(Code.LOWERING, Cause.REFUSED, place, name, FindingCells.NONE, reason);
    }
  }
}
