package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.kernel.KernelTool;
import org.assemblyengine.extension.api.Name;

/// A tool as a part declares it.
///
/// @param name the tool's name, unique among the tools of its component
/// @param kinds the element kinds it works on, each once
/// @param handles what a user drags, each of another name
/// @param tool what opens its sessions
/// @param gesture the complete geometric input to collect, when the tool declares one
public record ToolDeclaration(
    Name name,
    List<Name> kinds,
    List<Handle> handles,
    Tool tool,
    List<Pick> picks,
    List<ToolRange> ranges,
    Optional<ToolGesture> gesture) {
  /// Declares a coded tool without selection or numeric inputs.
  public ToolDeclaration(Name name, List<Name> kinds, List<Handle> handles, Tool tool) {
    this(name, kinds, handles, tool, List.of(), List.of());
  }

  /// Declares a coded tool without a geometric gesture.
  public ToolDeclaration(
      Name name,
      List<Name> kinds,
      List<Handle> handles,
      Tool tool,
      List<Pick> picks,
      List<ToolRange> ranges) {
    this(name, kinds, handles, tool, picks, ranges, Optional.empty());
  }

  /// Declares a kernel tool backed only by the named BOX or POSITIONS members.
  public static ToolDeclaration handles(Name name, List<Name> kinds, List<Handle> handles) {
    return new ToolDeclaration(name, kinds, handles, new KernelTool(handles));
  }

  /// Copies the lists and checks the parts.
  ///
  /// @throws NullPointerException when a part is null or a list holds null
  /// @throws IllegalArgumentException when there is no kind or one twice, or two handles of one
  ///   name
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
  }
}
