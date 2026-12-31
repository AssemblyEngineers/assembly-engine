package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;

/// Read-only inputs for one [Surveyor#survey(SurveyProblem, Job)] call.
///
/// The engine captures them from an assembly that binds, as for a solve. Nothing a survey reads is
/// recorded: what it proposes is ordinary design once accepted, and a later change of the world
/// makes none of it stale.
///
/// @since 0.2.5
public interface SurveyProblem {
  /// {@return the boxes of the request, in its order}
  List<Box> boxes();

  /// Gives the settings of the request, read as the fields of a record are: a setting that the
  /// request leaves out is absent, and the `OrDefault` reads give its registered default. No
  /// setting inherits one of the assembly.
  ///
  /// @return a record with a field for each declared setting
  RecordValue settings();

  /// Gives access to the stored snapshot selected for the survey. A cell outside the boxes can be
  /// read.
  ///
  /// @return the read-only view, whose queries report unknown data if no snapshot was selected
  SnapshotWorld world();

  /// Looks up a block's exact default state in the registry selected for planning, as
  /// [Problem#defaultBlockState(String)] does.
  ///
  /// @param block the exact block resource id
  /// @return the immutable default state, or empty if the selected registry has no such block
  /// @throws NullPointerException if the block is null
  /// @throws IllegalStateException if the selected registry is unavailable
  Optional<BlockState> defaultBlockState(String block);

  /// Whether a kit of this assembly may hold a block state. It is false exactly when a proposed kit
  /// that writes the state is refused with `AE2601`: the state has a block id or a word that no kit
  /// can write, the registry selected for planning lists no such block, the block does not take a
  /// property or a value, or the block has a property that follows its neighbors, that no block
  /// pack of the world describes and that the state leaves out. Those properties are `shape`, and
  /// `north`, `south`, `west` and `east` of a block that has all four.
  ///
  /// A kit writes the properties the state has and no other, and the state is judged by those. A
  /// state read from the world has every property, so ask about the state as the kit will write it.
  /// A survey that needs a block that no kit can hold can stop with a reason of its own and a box.
  ///
  /// A kit may hold a block that a design cannot place, such as one with a block entity that no
  /// block pack of the world describes. The plan refuses that block with `AE5001`.
  ///
  /// @param state the block and the properties a kit would write
  /// @return true when a kit may hold it
  /// @throws NullPointerException if the state is null
  /// @throws IllegalStateException if the selected registry is unavailable
  /// @since 0.2.11
  boolean kitTakes(BlockState state);

  /// {@return the assembly's inclusive box}
  Box bounds();

  /// Lists the protections of the assembly. A survey has no element that a protection could allow.
  ///
  /// @return an unmodifiable list of protection boxes in code point order of protection name
  List<Box> protections();

  /// Looks up a setting of the assembly across component groups, as [Problem#setting(Name, Name)]
  /// does.
  ///
  /// @param group the registered group name
  /// @param setting the member name within the selected registration
  /// @return the setting view, which can represent an unwritten value
  /// @throws NullPointerException when either name is null
  /// @throws IllegalArgumentException when no locked component registers the group, more than one
  ///   used component registers it, or the selected group declares no such setting
  Setting setting(Name group, Name setting);

  /// Whether the assembly has a block of this name: an element of any kind, a protection or another
  /// named block. A new element of a taken name refuses the proposal.
  ///
  /// @param name the name to ask about
  /// @return true when the name is taken
  /// @throws NullPointerException when the name is null
  boolean hasElement(Name name);

  /// Whether the assembly has a data file at this path. A proposed file at a taken path refuses the
  /// proposal. A path that is not taken can still be refused, as [SurveyProposal] describes.
  ///
  /// @param path a path below `data/`, as a data file member writes it
  /// @return true when a file is there
  /// @throws NullPointerException when the path is null
  boolean hasDataFile(String path);
}
