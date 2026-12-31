package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;

/// A change to the design that a [Solution] proposes beside its solved file. A person accepts or
/// refuses the edits together with the file.
///
/// A [SurveyProposal] uses [NewElement] too, for which [SurveyProposal] gives the rules.
///
/// The engine prints each edit into the captured design and checks the whole assembly with the
/// result and the solved file. It refuses the solution, and offers nothing, when an edit uses a
/// name or a design file that it may not use, when the edited assembly has a finding of syntax,
/// binding or form that the captured assembly does not have, or when the solved file would be stale
/// in the edited assembly.
///
/// An edit whose value is what the design already holds changes no text. A new element, a new or
/// deleted protection, a new box or a name added to a protection may leave other elements of the
/// assembly to solve.
///
/// A design file is named by its path relative to the assembly, with `/` between the parts. It is a
/// design file of the assembly, or a path at which the assembly could have one and has nothing,
/// which the edit creates. Neither header (`world.ae` or `assembly.ae`) nor a locked library file
/// can be edited. A file to create has names of at most 200 bytes of UTF-8, and its path is not
/// that of another file, below one or a folder on the way to one, with letter case and Unicode
/// composition left out of the comparison.
///
/// A value nests at most 64 levels of lists and records, and every text of an edit is valid
/// Unicode. A solution beyond that is refused like any other.
///
/// @since 0.2.5
public sealed interface DesignEdit {
  /// Sets members of the solved element, as a tool's [Proposal] does. The members that the edits
  /// leave out keep their values. A solver that saves the digest of its element uses
  /// [Problem#digestWith(List)] with these same edits.
  ///
  /// @param edits the new values, at most one per member
  record Members(List<Edit> edits) implements DesignEdit {
    /// Copies the edits.
    ///
    /// @throws NullPointerException when the list is null or holds null
    /// @throws IllegalArgumentException when two edits are of one member
    public Members {
      edits = List.copyOf(Objects.requireNonNull(edits, "member edits need their list"));
      Checks.edits(edits, "a solution");
    }
  }

  /// Adds an element. Its kind is one of the solver's own component or of a component that it
  /// requires, directly or through another, and `uses` in `world.ae` lists that component.
  ///
  /// When the assembly has an element with this name and kind, the edit does nothing, whatever its
  /// members are, since it may have been changed by hand. When the name belongs to anything else,
  /// the solution is refused. A new element with a solved member waits for a solve of its own. A
  /// solver can instead require [Problem#requireUnused] or [Problem#requireUnusedOrExact].
  ///
  /// @param component the id of the component that registers the kind
  /// @param kind the kind of the element
  /// @param name the name of the element
  /// @param members the values of its members, at most one per member
  /// @param file the design file to write in, or empty for the file that holds the solved element,
  ///   which in a survey is the file the request names
  record NewElement(
      String component, Name kind, Name name, List<Edit> members, Optional<String> file)
      implements DesignEdit {
    /// Copies the members.
    ///
    /// @throws NullPointerException when a part is null or the list holds null
    /// @throws IllegalArgumentException when two edits are of one member
    public NewElement {
      Objects.requireNonNull(component, "a new element needs its component");
      Objects.requireNonNull(kind, "a new element needs its kind");
      Objects.requireNonNull(name, "a new element needs its name");
      members = List.copyOf(Objects.requireNonNull(members, "a new element needs its members"));
      Objects.requireNonNull(file, "a new element needs its file, which can be empty");
      Checks.edits(members, "a new element");
    }

    /// Adds an element to the file that holds the solved element.
    ///
    /// @param component the id of the component that registers the kind
    /// @param kind the kind of the element
    /// @param name the name of the element
    /// @param members the values of its members, at most one per member
    /// @throws NullPointerException when a part is null or the list holds null
    /// @throws IllegalArgumentException when two edits are of one member
    public NewElement(String component, Name kind, Name name, List<Edit> members) {
      this(component, kind, name, members, Optional.empty());
    }
  }

  /// Adds a `protection` block whose `allows` names the solved element and after it the further
  /// elements, or brings the block of this name up to date.
  ///
  /// A block that exists is changed only when its `allows` already names the solved element: the
  /// edit sets its box, keeps the names it lists, adds at their end, in the order of the edit, each
  /// further element that they lack and leaves the block in its file. It takes no name out, since a
  /// person may have added it. When the name belongs to anything else, the solution is refused. So
  /// is a further name that is no element a protection can allow. A new or changed box, or a name
  /// added to a block, may leave other elements to solve.
  ///
  /// A protection does not say which element it guards for, so this holds for every name its
  /// `allows` lists. The solver of an element that a guard lets in may give that guard another box
  /// and add names to it with this edit, or delete it with [RemoveGuard]. A solver should name its
  /// guard after its own element, so that two solvers do not come to share one.
  ///
  /// The further elements are a part since 0.2.10.
  ///
  /// @param name the name of the protection
  /// @param box the box to protect
  /// @param file the design file of a new block, or empty for the file that holds the solved
  ///   element
  /// @param allows the further elements that the protection lets through, each once. The solved
  ///   element is let through without being one of them, and naming it here adds nothing.
  record GuardBox(Name name, Box box, Optional<String> file, List<Name> allows)
      implements DesignEdit {
    /// Copies the further names.
    ///
    /// @throws NullPointerException when a part is null or the list holds null
    /// @throws IllegalArgumentException when a further name is given twice
    /// @since 0.2.10
    public GuardBox {
      Objects.requireNonNull(name, "a guard needs its name");
      Objects.requireNonNull(box, "a guard needs its box");
      Objects.requireNonNull(file, "a guard needs its file, which can be empty");
      allows = List.copyOf(Objects.requireNonNull(allows, "a guard needs its further elements"));
      Checks.distinct(allows, Name::text, "a guard lets through the element ");
    }

    /// Guards a box, letting the solved element alone through.
    ///
    /// @param name the name of the protection
    /// @param box the box to protect
    /// @param file the design file of a new block, or empty for the file that holds the solved
    ///   element
    /// @throws NullPointerException when a part is null
    public GuardBox(Name name, Box box, Optional<String> file) {
      this(name, box, file, List.of());
    }

    /// Guards a box, letting the solved element alone through and writing a new block in the file
    /// that holds it.
    ///
    /// @param name the name of the protection
    /// @param box the box to protect
    /// @throws NullPointerException when a part is null
    public GuardBox(Name name, Box box) {
      this(name, box, Optional.empty());
    }
  }

  /// Deletes the `protection` block of this name when its `allows` names the solved element. Any
  /// other block of that name refuses the solution, and a name the assembly does not have changes
  /// nothing.
  ///
  /// The solved element may be one that a guard of another element lets in, since a protection does
  /// not say which element it guards for. A solver should name its guard after its own element.
  /// Deleting a protection may leave other elements to solve.
  ///
  /// @param name the name of the protection
  record RemoveGuard(Name name) implements DesignEdit {
    /// Holds the name.
    ///
    /// @throws NullPointerException when the name is null
    public RemoveGuard {
      Objects.requireNonNull(name, "a removed guard needs its name");
    }
  }
}
