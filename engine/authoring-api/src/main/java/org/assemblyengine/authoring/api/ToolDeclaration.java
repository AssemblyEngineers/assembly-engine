package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.kernel.KernelTool;
import org.assemblyengine.extension.api.Name;

/// A tool's capabilities and session factory. The engine uses the declaration to present controls
/// and validate inputs before calling the session. Implement the corresponding [Session] methods to
/// accept picks, ranges or a completed gesture.
///
/// @param name the tool's name, unique among its component's tools
/// @param kinds the accepted element kinds, at least one and each listed once
/// @param handles the drag controls in the order reported to the client, with unique names
/// @param tool the factory for a new session on an existing or new element
/// @param picks the selection controls in the order reported to the client, with unique names
/// @param ranges the exact numeric inputs in the order reported to the client, with unique names
/// @param gesture the geometric input to collect as a whole, or empty to offer no gesture
public record ToolDeclaration(
    Name name,
    List<Name> kinds,
    List<Handle> handles,
    Tool tool,
    List<Pick> picks,
    List<ToolRange> ranges,
    Optional<ToolGesture> gesture) {
  /// Declares a tool with handle controls only.
  ///
  /// @param name the public name within the component
  /// @param kinds the element kinds that can use the tool
  /// @param handles the drag controls, in client order
  /// @param tool the factory that opens sessions
  /// @throws NullPointerException when an argument or list entry is null
  /// @throws IllegalArgumentException when no kind is listed, a kind repeats or a handle name
  ///   repeats
  public ToolDeclaration(Name name, List<Name> kinds, List<Handle> handles, Tool tool) {
    this(name, kinds, handles, tool, List.of(), List.of());
  }

  /// Declares a tool with handle, selection and numeric controls and no geometric gesture.
  ///
  /// @param name the public name within the component
  /// @param kinds the element kinds that can use the tool
  /// @param handles the drag controls, in client order
  /// @param tool the factory that opens sessions
  /// @param picks the ordered element selection controls, in client order
  /// @param ranges the exact numeric controls, in client order
  /// @throws NullPointerException when an argument or list entry is null
  /// @throws IllegalArgumentException when no kind is listed, a kind repeats or a name repeats
  ///   within one control list
  public ToolDeclaration(
      Name name,
      List<Name> kinds,
      List<Handle> handles,
      Tool tool,
      List<Pick> picks,
      List<ToolRange> ranges) {
    this(name, kinds, handles, tool, picks, ranges, Optional.empty());
  }

  /// Declares an engine-supplied tool for editing spatial members of existing elements.
  /// Registration requires every listed kind to declare each handle name as a box or positions
  /// member.
  ///
  /// A box supplies two ordered corners that can move but cannot be inserted or removed. An absent
  /// box prevents opening the session. An absent positions member starts with no points and stays
  /// absent if the final list is empty. The engine accepts only whole-cell positions for these
  /// members and refuses to open if the coordinates cannot be represented in thousandths of a
  /// block.
  ///
  /// @param name the public name within the component
  /// @param kinds the element kinds whose spatial members the tool edits
  /// @param handles the controls, named for the members they edit, in client order
  /// @return a declaration for existing-element editing with no pick, range or gesture inputs
  /// @throws NullPointerException when an argument or list entry is null
  /// @throws IllegalArgumentException when no kind is listed, a kind repeats or a handle name
  ///   repeats
  public static ToolDeclaration handles(Name name, List<Name> kinds, List<Handle> handles) {
    return new ToolDeclaration(name, kinds, handles, new KernelTool(handles));
  }

  /// Copies the capability lists in declaration order.
  ///
  /// @throws NullPointerException when a part is null or a list holds null
  /// @throws IllegalArgumentException when no kind is listed, a kind repeats, a name repeats within
  ///   one control list, an engine-supplied handle tool declares a gesture or a
  ///   [SequencePreviewTool] lacks a sequence gesture
  public ToolDeclaration {
    Objects.requireNonNull(name, "a tool needs a name");
    kinds = List.copyOf(Objects.requireNonNull(kinds, "a tool needs its kinds"));
    Checks.kinds(kinds, "the tool " + name.text());
    handles = List.copyOf(Objects.requireNonNull(handles, "a tool needs its handles"));
    Checks.distinct(handles, Handle::name, "the tool " + name.text() + " has the handle ");
    Objects.requireNonNull(tool, "a tool declaration needs its tool");
    picks = List.copyOf(picks);
    ranges = List.copyOf(ranges);
    Checks.distinct(picks, Pick::name, "the tool has the pick ");
    Checks.distinct(ranges, ToolRange::name, "the tool has the range ");

    Objects.requireNonNull(gesture, "a tool needs an optional gesture declaration");
    if (tool instanceof KernelTool && gesture.isPresent()) {
      throw new IllegalArgumentException("a kernel tool cannot declare a gesture");
    }
    if (tool instanceof SequencePreviewTool && !(gesture.orElse(null) instanceof SequenceGesture)) {
      throw new IllegalArgumentException("a sequence preview tool needs a sequence gesture");
    }
  }
}
