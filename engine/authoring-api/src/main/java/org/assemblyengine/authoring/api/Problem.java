package org.assemblyengine.authoring.api;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.ValueKey;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Read-only inputs for one [Solver#solve(Problem, Job)] call.
///
/// The engine captures inputs before calling the solver. To check whether a saved solution is
/// current, it compares settings and assembly constraints and replays recorded queries. See
/// [SnapshotWorld] for cell reads and the methods below for peer areas and physical checks.
public interface Problem extends ProblemWorld {
  /// A source returned by this problem. Its selection grants access only to the named element.
  ///
  /// @since 0.2.22
  interface ValueSource {
    /// {@return the selected element's local name}
    ///
    /// @since 0.2.22
    Name name();
  }

  /// Select a written reference in member order, using index zero for a single reference.
  ///
  /// @param member the reference member on the target
  /// @param index the zero-based index in design order
  /// @return the referenced element for this attempt
  /// @since 0.2.22
  default ValueSource reference(Name member, int index) {
    throw new UnsupportedOperationException("Published values are not supported");
  }

  /// Select eligible peers by kind, with the same membership as [#peerNames(Name)].
  ///
  /// @param kind the eligible peer kind
  /// @return the ordered sources for this attempt
  /// @since 0.2.22
  default List<ValueSource> valueSources(Name kind) {
    throw new UnsupportedOperationException("Published values are not supported");
  }

  /// Select eligible peers by place without taking a view or its digest.
  ///
  /// @param kind the eligible peer kind
  /// @param boxes the unexpanded boxes to match
  /// @return the ordered sources for this attempt
  /// @since 0.2.22
  default List<ValueSource> valueSourcesNear(Name kind, List<Box> boxes) {
    throw new UnsupportedOperationException("Published values are not supported");
  }

  /// An optional question can return absence or oversize. Both modes require currency.
  ///
  /// @since 0.2.22
  enum ValueMode {
    /// Refuse an absent or oversized publication.
    REQUIRED,
    /// Return absence or the measured size and limit.
    OPTIONAL
  }

  /// Read the exact declared value. A required missing or oversized value refuses the attempt.
  /// Requires extension API 0.5.35.
  ///
  /// @param source a source selected in this attempt
  /// @param key the exact identity declared by the reader
  /// @param mode whether absence or oversize is allowed
  /// @return the typed answer or the reason the value is unavailable
  /// @since 0.2.22
  default ValueAnswer value(ValueSource source, ValueKey key, ValueMode mode) {
    throw new UnsupportedOperationException("Published values are not supported");
  }

  /// Supply a typed value once for the returned solved member that owns it. Requires extension API
  /// 0.5.35.
  ///
  /// @param member the owning solved member
  /// @param key the declared publication identity
  /// @param value the integer or position set to publish
  /// @since 0.2.22
  default void publish(Name member, ValueKey key, ValueAnswer value) {
    throw new UnsupportedOperationException("Published values are not supported");
  }

  /// Gives the target of this solve. As with [#named(Name)], the engine provides captured element
  /// values and data files. Reads of features and facets require a plan and throw
  /// [IllegalStateException] in the solver.
  ///
  /// @return the captured element, of a kind listed in the solver's declaration
  Element element();

  /// Gives the target's kit reference for [Edit#string(Name, String)] in a proposed design. A
  /// assembly's file is named below `data/`, regardless of the design file's directory. A library's
  /// file keeps its library id and colon. The engine checks the proposal as usual.
  ///
  /// A changed answer makes the solution stale, even for files with identical bytes. The question
  /// alone requires no guarded review.
  ///
  /// @param member the exact kit member declaration of the target's kind
  /// @return the unquoted reference, including the default when omitted, or empty when the target
  ///   leaves it out and the member has no default
  /// @throws NullPointerException when the declaration is null
  /// @throws IllegalArgumentException when the declaration does not match or names no kit
  /// @throws UnsupportedOperationException if this implementation does not support kit references
  /// @since 0.2.17
  default Optional<String> kitReference(Member member) {
    Objects.requireNonNull(member, "a kit reference needs its declaration");
    throw new UnsupportedOperationException("Kit references are not supported");
  }

  /// Gives what [Element#digest()] of the target will be once member edits are accepted. A solver
  /// that saves that digest and proposes a [DesignEdit.Members] calls this with the same edits and
  /// saves this result. A solution with member edits whose solver called `digest()` and did not
  /// call this with the same edits is refused, since the saved digest would be out of date as soon
  /// as the edits were accepted. A solver that records its members in another way has to record the
  /// edited values.
  ///
  /// @param edits the edits the [DesignEdit.Members] carries, in any order
  /// @return the digest of the target with those values
  /// @throws NullPointerException when the list is null or holds null
  /// @throws IllegalArgumentException when two edits are of one member or a value does not fit the
  ///   kind's declaration
  /// @throws UnsupportedOperationException if this implementation does not support the digest
  /// @since 0.2.5
  default ByteBuffer digestWith(List<Edit> edits) {
    Checks.edits(List.copyOf(edits), "a digest");
    throw new UnsupportedOperationException("Digests of edited members are not supported");
  }

  /// Looks up a direct reference from the target. A reference from a named element does not extend
  /// the scope of this lookup.
  ///
  /// @param element a name in a present top-level element or element-list member of the target
  /// @return the captured extension element, with its member values and data files
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the target does not directly name an available extension
  ///   element with that name
  Element named(Name element);

  /// Looks up a setting across component groups. The engine uses the registration from the
  /// component the world uses. If none of the registering components is used, the engine takes the
  /// first by component ID in code point order and treats its settings as absent. The scalar
  /// `OrDefault` methods can still read registered defaults. The engine tracks fallback lookups for
  /// optional settings, including an absent default.
  ///
  /// @param group the registered group name
  /// @param setting the member name within the selected registration
  /// @return the setting view, which can represent an unwritten value
  /// @throws NullPointerException when either name is null
  /// @throws IllegalArgumentException when no locked component registers the group, more than one
  ///   used component registers it, or the selected group declares no such setting
  Setting setting(Name group, Name setting);

  /// Gives access to the stored snapshot selected for this solve.
  ///
  /// @return the read-only view, whose queries report unknown data if no snapshot was selected
  @Override
  SnapshotWorld world();

  /// Looks up a block's exact default state in the registry selected for planning.
  ///
  /// The state contains every property and its default value, including an empty property map for a
  /// block with no properties. The lookup does not require a stored snapshot. The engine records
  /// the lookup outcome, including absence or an unavailable registry. A saved solve becomes stale
  /// if the outcome changes on replay.
  ///
  /// @param block the exact block resource id, such as `minecraft:birch_log`
  /// @return the immutable default state, or empty if the selected registry has no such block
  /// @throws NullPointerException if the block is null
  /// @throws IllegalStateException if the selected registry is unavailable
  /// @throws UnsupportedOperationException if this implementation does not support the lookup
  /// @since 0.2.3
  default Optional<BlockState> defaultBlockState(String block) {
    Objects.requireNonNull(block);
    throw new UnsupportedOperationException("Default block state lookups are not supported");
  }

  /// Lowers forms to the cells a plan would give them, so a solver can check the finished structure
  /// it is about to propose. The engine uses the code that lowers an element in a plan, with the
  /// assembly's bounds, the registry selected for planning and the block packs' declarations.
  ///
  /// The forms are judged as those of the target's kind. They can be any part of what its lowerer
  /// will return, so a declared feature that is missing is not a refusal. The call sees no other
  /// element and reads no world. It keeps the cells of roles the target does not own, and does not
  /// judge [#protections()].
  ///
  /// The engine records what it read of each block the forms name, including when it refuses them.
  /// A saved solve becomes stale if any of that changes.
  ///
  /// @param forms the forms, in the order a lowerer would return them, where a later form wins a
  ///   tie
  /// @return a [Lowered], or a [LoweringRefused] when a plan would refuse the forms
  /// @throws NullPointerException if the list or a form is null
  /// @throws IllegalArgumentException if a form reads the ground or names another element: a
  ///   `Columns`, `Removal` or `GuardedSolid`, or an anchor that is `GroundBelow` or `Named`
  /// @throws IllegalStateException if the selected registry is unavailable
  /// @throws UnsupportedOperationException if this implementation does not support lowering
  /// @since 0.2.4
  default Lowering lower(List<Form> forms) {
    List.copyOf(forms);
    throw new UnsupportedOperationException("Lowering forms is not supported");
  }

  /// Lists present boxes marked as peer areas on other elements of the solver's declared kinds. The
  /// engine tracks the full projection, including an empty result. Use
  /// [#intersectingAreaPaths(List)] to track only matching peer boxes.
  ///
  /// @return an unmodifiable list in code point order by element name, then full member path
  List<ElementArea> otherAreas();

  /// Lists the same projection as [#otherAreas()], with the full path of each marked box. The
  /// default uses each area's top-level member name as its path. Implementations with marked record
  /// fields supply their indexed paths by overriding this method.
  ///
  /// @return the unmodifiable peer projection in the same order as [#otherAreas()]
  default List<ElementAreaPath> otherAreaPaths() {
    return otherAreas().stream()
        .map(area -> new ElementAreaPath(area, area.member().text()))
        .toList();
  }

  /// The peer areas visible to [#otherAreaPaths()] that share a cell with any subject box.
  ///
  /// Intersections are inclusive on all three axes and use the given coordinates without clipping
  /// to assembly bounds. Each matching peer path appears once, with its full declared box, in the
  /// same element and member path order as [#otherAreaPaths()]. An empty subject list gives an
  /// empty result.
  ///
  /// The engine records the query and matching areas, even when there are no matches. A saved
  /// solution becomes stale if replay changes the result. The default filters the implementation's
  /// [#otherAreaPaths()] view, with whatever read tracking that view provides.
  ///
  /// @param subjectAreas the boxes to test, in any order and with duplicates allowed
  /// @return an unmodifiable list of the matching peer areas and their paths
  /// @throws NullPointerException when the list or any box is null
  /// @since 0.2.3
  default List<ElementAreaPath> intersectingAreaPaths(List<Box> subjectAreas) {
    var subjects = List.copyOf(subjectAreas);
    if (subjects.isEmpty()) return List.of();
    return otherAreaPaths().stream()
        .filter(
            peer -> subjects.stream().anyMatch(subject -> sharesCell(subject, peer.area().box())))
        .toList();
  }

  /// Comparing the corners directly includes shared faces without overflowing at a coordinate
  /// limit.
  private static boolean sharesCell(Box first, Box second) {
    return first.min().x() <= second.max().x()
        && second.min().x() <= first.max().x()
        && first.min().y() <= second.max().y()
        && second.min().y() <= first.max().y()
        && first.min().z() <= second.max().z()
        && second.min().z() <= first.max().z();
  }

  /// Gives the assembly limits captured for this solve.
  ///
  /// @return the inclusive assembly box
  Box bounds();

  /// Lists the protections that would hold the target out of a plan. A protection that names the
  /// target in its `allows` member is left out, since a plan lets the target write in its box.
  ///
  /// A solve that calls this records the protections it was given, by name and box, whether or not
  /// it uses the answer, and the saved solve becomes stale when they change. A solve that never
  /// calls it does not become stale because of a protection.
  ///
  /// @return an unmodifiable list of protection boxes in code point order of protection name
  List<Box> protections();

  /// Lists every protection in the captured assembly, including those that let existing elements
  /// through. Use this when placing an element that does not yet exist. No candidate name is looked
  /// up or reserved. Use [#protections()] for the target itself.
  ///
  /// The engine records names and boxes independently of the target's answer, even for an empty
  /// list or an ignored result. A changed name or box makes the solve stale. Changing only `allows`
  /// leaves this answer current. The plan still checks each cell against its owner.
  ///
  /// @return an unmodifiable list of protection boxes in code point order of protection name
  /// @throws UnsupportedOperationException if the implementation lacks the full list of assembly
  ///   protections
  /// @since 0.2.16
  default List<Box> protectionsForNewElement() {
    throw new UnsupportedOperationException("New element protection queries are not supported");
  }

  /// Tests one simultaneous removal using the stored snapshot. The engine treats this as
  /// [#stranded(List, Map)] with no replacements and tracks the outcome, including an empty result
  /// or a refusal the solver catches.
  ///
  /// @param removed the positions to clear, in any order and with duplicates allowed
  /// @return the distinct unsupported cells, ordered by y, then z, then x, in an unmodifiable list
  /// @throws NullPointerException when the list or a position is null
  /// @throws IllegalStateException when there is no stored snapshot or a cleared position is
  ///   unknown
  List<Position> stranded(List<Position> removed);

  /// The cells left unsupported by one simultaneous edit of [#world()], using the same floating,
  /// falling and decay rules as [#stranded(List)]. Every removed or replaced position belongs to
  /// the edit, even if the final state equals the captured state. A replacement at a removed
  /// position takes precedence over clearing it. A replaced cell can itself be reported if its
  /// final state is unsupported. A cell that is only cleared is omitted from the result.
  ///
  /// The engine checks that all edited cells are known and each replacement is an exact registered
  /// state. It records the result, including an empty list or a caught physical refusal. A saved
  /// solution becomes stale if replay changes the result, changes the type or message of a refusal,
  /// or cannot run the check.
  ///
  /// This query only predicts physical effects. Assembly constraints and permission to apply a plan
  /// are checked separately. The default delegates an empty replacement map to [#stranded(List)]
  /// and refuses a nonempty map.
  ///
  /// @param removed the positions to clear, in any order and with duplicates allowed
  /// @param replacements the final state at each replacement position, in any order. Each block
  ///   must be registered in the capture, with every property supplied at a legal value. The check
  ///   never fills in default properties.
  /// @return the distinct unsupported cells, ordered by y, then z, then x, in an unmodifiable list
  /// @throws NullPointerException if either input or any position or state is null
  /// @throws IllegalArgumentException if a replacement is not an exact state in the captured
  ///   registry
  /// @throws IllegalStateException if there is no stored snapshot or any edited position is unknown
  /// @throws UnsupportedOperationException if replacements are supplied to an implementation that
  ///   only supports removals
  /// @since 0.2.3
  default List<Position> stranded(List<Position> removed, Map<Position, BlockState> replacements) {
    var clears = List.copyOf(removed);
    if (!Map.copyOf(replacements).isEmpty()) {
      throw new UnsupportedOperationException("Replacement queries are not supported");
    }
    return List.copyOf(stranded(clears));
  }

  /// Lists the files captured from the selected solver's component store. In the engine, listing
  /// the files or looking one up makes the proposal depend on the captured store as a whole.
  ///
  /// @return an unmodifiable list of component-wide and element-owned file names, in code point
  ///   order of their component-relative paths
  List<StoreName> storeNames();

  /// Looks up one file in the same capture as [#storeNames()]. An absent file still counts as a
  /// store read.
  ///
  /// @param name the component-relative file identity, including its owner if it has one
  /// @return an independent read-only buffer at position zero, or an empty optional if the file was
  ///   absent. A present zero-byte file gives a present empty buffer.
  /// @throws NullPointerException when the name is null
  Optional<ByteBuffer> storeFile(StoreName name);

  /// Tells which of the blocks at the given positions another element of the design built, so a
  /// solver can tell a block that the design will move by itself from one that somebody placed. A
  /// position has an entry when all of these hold:
  ///
  /// - The ownership index has a live record there, in the dimension of the snapshot, with the
  ///   element as its primary owner, and no later scoped claim retains it.
  /// - The element wrote the block, or carries that share through a release. A block that the
  ///   element adopted because it already stood there has no entry, since somebody else placed it.
  /// - The snapshot holds what that write left, compared with the masks of the write.
  /// - The design as it is being solved has an extension element of that name, which is not the
  ///   target.
  ///
  /// A block that was broken and put back in the same state counts as the element's while its
  /// record stands, since nothing tells the two apart.
  ///
  /// The store is the receipts and the ownership index of the world. It cannot be judged while a
  /// receipt is not merged into the index, or when a receipt or the index cannot be read. Then no
  /// position has an entry, and neither has one without a snapshot. A share carried through a
  /// release has no entry without the plan of that release. The query does not fail and reports no
  /// finding.
  ///
  /// The engine records each asked position as a read of its block state, along with its answer. A
  /// saved solution becomes stale when such a block changes, when a named element is gone from the
  /// design, or when the answer to whether that element follows the target changes. A compile that
  /// has the store at hand, as planning does, also asks it again about each cell that named an
  /// element, and the solution is stale when the answer is no longer the same. A solution that was
  /// told nothing because the store could not be judged is stale once the store can be.
  ///
  /// An element follows the target when the references that it reads by digest reach the target,
  /// directly or through the elements they reach.
  ///
  /// An answer gives no permission to take the block. A plan that takes a block of another element
  /// is judged by the rules for contested cells.
  ///
  /// @param positions the cells to ask about, in any order and with duplicates allowed
  /// @return an unmodifiable map of the positions that have an entry, in the order y, z, x
  /// @throws NullPointerException if the list or a position is null
  /// @throws IllegalArgumentException if a coordinate is outside the `int` range, where no snapshot
  ///   has a cell
  /// @throws UnsupportedOperationException if this implementation does not support the query
  /// @since 0.2.8
  default Map<Position, Builder> builders(List<Position> positions) {
    List.copyOf(positions);
    throw new UnsupportedOperationException("Builder queries are not supported");
  }

  /// Tells which of the blocks at the given positions the target itself wrote, so a solver can tell
  /// its own work from blocks of the same material that grew or were placed there. A position is in
  /// the answer when [#builders] would name the target there if it were another element: the target
  /// is the primary owner of the live record, it wrote the block or carries that share, and the
  /// snapshot holds what that write left. A cell that the target wrote and that a later plan left
  /// unchanged is in the answer.
  ///
  /// A cell that already held what the target wanted is not in the answer, since a plan does not
  /// write such a cell of an extension element and records nothing about it. A block that the
  /// design did build can therefore be missing from the answer for good: after its element was
  /// renamed, or was left out of the design for a plan and brought back. A solver that needs to
  /// know such a cell keeps its own record. A renamed target has written nothing under its new
  /// name.
  ///
  /// The store cannot be judged in the cases that [#builders] gives, and then no position is in the
  /// answer, as without a snapshot. The query does not fail and reports no finding.
  ///
  /// The engine records each asked position as a read of its block state, along with its answer. A
  /// saved solution becomes stale when such a block changes. A compile that has the store at hand,
  /// as planning does, also asks it again about each cell that was in the answer, and the solution
  /// is stale when the target's block is no longer there. A cell that was not in the answer is not
  /// asked again, since the solution's own plan writes such cells. A solution that was told nothing
  /// because the store could not be judged is stale once the store can be.
  ///
  /// @param positions the cells to ask about, in any order and with duplicates allowed
  /// @return an unmodifiable set of the positions whose block the target wrote, in the order y, z,
  ///   x
  /// @throws NullPointerException if the list or a position is null
  /// @throws IllegalArgumentException if a coordinate is outside the `int` range, where no snapshot
  ///   has a cell
  /// @throws UnsupportedOperationException if this implementation does not support the query
  /// @since 0.2.9
  default Set<Position> ownBlocks(List<Position> positions) {
    List.copyOf(positions);
    throw new UnsupportedOperationException("Own-block queries are not supported");
  }

  /// Asks about every live primary claim of the target in its own assembly and the snapshot
  /// dimension, using the same judgment as [#ownBlocks(List)]. A complete answer includes every
  /// qualifying position, even ones the solver has forgotten after a move and rollback.
  ///
  /// The engine records the result, including an empty list or a refusal. Planning checks the
  /// positions and their observed states again. It can excuse additions proved to come from a later
  /// apply of this solution. An unavailable answer supplies no list to rely on.
  ///
  /// @return the complete positions or a reason the question could not be answered
  /// @throws UnsupportedOperationException if this implementation does not support the query
  /// @since 0.2.21
  default OwnBlocks ownBlocks() {
    throw new UnsupportedOperationException("Whole-element ownership is not supported");
  }

  /// Tells what each cell at the given positions held before the design built there, so a solver
  /// can work with the ground as it was, or give it back. A position has an entry when all of these
  /// hold:
  ///
  /// - The ownership index has a live record there, in the dimension of the snapshot. Any element
  ///   may hold it: the target, another element of the design or of the assembly, one that is gone
  ///   from the design, or an element of the kernel.
  /// - The snapshot holds what the last write left, compared with the masks of that write.
  /// - The run of ownership that ends in that record can be followed back to its start through the
  ///   receipts, and it starts with a write.
  /// - What that first write found has no block entity payload.
  ///
  /// The entry is the block state that the first write of the run found. The run is the ownership
  /// of the cell without a gap up to now, whatever elements and roles held it. It starts after the
  /// last time no element owned the cell. It also starts anew at a write that found something other
  /// than what the one before it left, such as a block that somebody set and a plan then took by a
  /// downgrade. A run that starts with an adoption, a block that was taken in as it stood, has no
  /// entry.
  ///
  /// The entry is what stood when the unbroken run began, which need not be older than the design.
  /// Where the design itself had cleared the cell to air before that, as the cut of an earthwork
  /// does, the entry is air and not the ground from before the cut.
  ///
  /// A run that starts after a gap with the block that the run before the gap left there has no
  /// entry either, since that block is the design's own. A plan made in stages releases its
  /// elements in its first stage, so this is so of a cell that it releases and writes in a later
  /// one. It has an entry where the run before the gap had put back the block that it had found.
  ///
  /// A position without an entry does not hold natural ground for that reason: it is a position of
  /// which the design knows nothing beyond the snapshot. A plan that clears a cell as earth leaves
  /// it to no element, and so does a plan that releases its element and writes nothing there.
  ///
  /// The store is that of [#builders]. While it cannot be judged, and without a snapshot, no
  /// position has an entry. A run that passes an adoption, a share that a release carried, or a
  /// write under the same role in a plan that releases is read from the plan of that receipt, and
  /// has no entry without it. The query does not fail and reports no finding.
  ///
  /// The engine records each asked position as a read of its block state, along with its answer. A
  /// saved solution becomes stale when such a block changes. A compile that has the store at hand,
  /// as planning does, also asks again about each cell that had an entry. The entry holds when the
  /// store gives the same first block, or when no element owns the cell any more and the snapshot
  /// holds that block. A cell without an entry is not asked again. A solution that was told nothing
  /// because the store could not be judged is stale once the store can be.
  ///
  /// An entry gives no permission to write anything.
  ///
  /// @param positions the cells to ask about, in any order and with duplicates allowed
  /// @return an unmodifiable map of the positions that have an entry, in the order y, z, x
  /// @throws NullPointerException if the list or a position is null
  /// @throws IllegalArgumentException if a coordinate is outside the `int` range, where no snapshot
  ///   has a cell
  /// @throws UnsupportedOperationException if this implementation does not support the query
  /// @since 0.2.12
  default Map<Position, BlockState> firstBlocks(List<Position> positions) {
    List.copyOf(positions);
    throw new UnsupportedOperationException("First-block queries are not supported");
  }

  /// Gives the plain state the world's first surviving direct change expected at each cell,
  /// including unowned clears. A cell with no such change gives its current plain snapshot state.
  /// An omitted cell is unknown, for example when its history is uncertain or the original had a
  /// block entity. Air is an answer. An entry grants no permission to write.
  ///
  /// The engine records the answers separately from reads of the standing blocks. A saved solution
  /// becomes stale when an answer changes or a historical origin is replaced.
  ///
  /// @param positions the cells to ask about, in any order and with duplicates allowed
  /// @return an unmodifiable map of known states in y, z, x order
  /// @throws NullPointerException if the list or a position is null
  /// @throws IllegalArgumentException if a coordinate is outside the `int` range
  /// @throws UnsupportedOperationException if this implementation does not support the query
  /// @since 0.2.14
  default Map<Position, BlockState> originalBlocks(List<Position> positions) {
    List.copyOf(positions);
    throw new UnsupportedOperationException("Original block queries are not supported");
  }

  /// Lists the elements of a kind as the design has them, without their solutions, so that two
  /// elements that shape each other can each work out where they meet from what both were asked to
  /// be. Neither names the other for it, and neither waits for the other's solve.
  ///
  /// The answer holds every element of the kind but the target, those that a library gives to the
  /// design among them. The kind is one that the component of the solver registers, whether or not
  /// the solver solves it. A solver that solves an element of another component asks for the kinds
  /// of its own.
  ///
  /// An element of the answer reads as [#named(Name)] gives one, except for its files and what they
  /// decide. [Element#has(Name)] is false for a data file member, and every read of a data file or
  /// a kit, with or without a default, throws [IllegalStateException], as does
  /// [Element#digestOf(Name)] through a member whose digest the kind reads. [Element#digest()] is
  /// the element's own. An element member gives the name it holds and no more.
  ///
  /// The engine records each asked kind with the name and own digest of each peer. A saved solution
  /// becomes stale when a peer is added, removed, renamed or given another kind, when its own
  /// digest changes, or when the component is no longer in use or no longer registers the kind. A
  /// default or an inherited setting read on a peer is tracked as one read on the target.
  ///
  /// A solve that asks for a kind cannot propose a new element of that kind, since the element
  /// would be a peer it was not told of, and the engine refuses the edit. An edit to the target's
  /// own members makes its peers stale, so one that follows what was read on the peers may never
  /// settle.
  ///
  /// @param kind the name of a kind that the solver's component registers
  /// @return an unmodifiable list in code point order of element name
  /// @throws NullPointerException if the kind is null
  /// @throws IllegalArgumentException if the solver's component registers no element kind of the
  ///   name
  /// @throws UnsupportedOperationException if this implementation does not support the query
  /// @since 0.2.9
  default List<Element> peers(Name kind) {
    Objects.requireNonNull(kind, "kind");
    throw new UnsupportedOperationException("Peer queries are not supported");
  }

  /// Filters [#peers(Name)] by the cells where an element could matter. The solver supplies
  /// unexpanded boxes. The engine expands them by the target's reach and each peer's place by its
  /// own reach. Unknown places count as near everything, even for an empty query.
  ///
  /// The engine records the boxes and the returned names and own digests. A changed answer makes
  /// the solve stale. A solver using a peer's shape must also account for what that shape depends
  /// on. Ask broadly when the necessary inputs are outside this question.
  ///
  /// @param kind the kind registered by the solver's component
  /// @param boxes the cells where the solver needs an answer
  /// @return the matching peer views in name order
  /// @throws NullPointerException for a null argument or box
  /// @throws IllegalArgumentException for an unregistered kind
  /// @throws UnsupportedOperationException if the implementation lacks nearby queries
  default List<Element> peersNear(Name kind, List<Box> boxes) {
    Objects.requireNonNull(kind, "kind");
    List.copyOf(boxes);
    throw new UnsupportedOperationException("Nearby peer queries are not supported");
  }

  /// Asks around a peer's full declared place. Use this for each neighbor whose shape depends on
  /// other elements, repeating the question on returned views as needed. The engine excludes the
  /// subject, so the original target can appear as a restricted peer. An unknown place includes
  /// every candidate. The engine records the boxes and answers and rechecks both.
  ///
  /// @param subject a view returned by a peer query of this solve
  /// @param kind the kind registered by the solver's component
  /// @return the immutable matching peer views in name order
  /// @throws NullPointerException for a null argument
  /// @throws IllegalArgumentException for a subject outside those views or an unregistered kind
  /// @throws UnsupportedOperationException if the implementation lacks neighborhood queries
  default List<Element> peersNear(Element subject, Name kind) {
    Objects.requireNonNull(subject, "subject");
    Objects.requireNonNull(kind, "kind");
    throw new UnsupportedOperationException("Peer neighborhoods are not supported");
  }

  /// Finds peers of the target's kind sharing a written end of the same position list. Only the
  /// first and last positions count, with exact equality on all three axes. A singleton has one
  /// end. Empty and omitted lists have none. No place declaration is required.
  ///
  /// The engine records names and own digests even for an empty answer. A changed answer makes the
  /// solve stale. The answer must hold before and after edits, and the proposal cannot add an
  /// element of the queried kind. Use [#proposed] for questions about edited ends.
  ///
  /// @param member the top-level position list member
  /// @return immutable restricted peers once each in code point name order
  /// @throws NullPointerException for a null member
  /// @throws IllegalArgumentException for an unregistered kind or an invalid member
  /// @throws UnsupportedOperationException if the implementation lacks end queries
  /// @since 0.2.15
  default List<Element> peersAtEnds(Name member) {
    Objects.requireNonNull(member, "member");
    throw new UnsupportedOperationException("Peer end queries are not supported");
  }

  /// Asks [#peersAtEnds(Name)] from a returned peer of the solver's component, using that peer's
  /// kind. Both the subject and the solver target are excluded.
  ///
  /// @param subject an actual peer returned in this problem, other than the target
  /// @param member the top-level position list member
  /// @return immutable restricted peers once each in code point name order
  /// @throws NullPointerException for a null argument
  /// @throws IllegalArgumentException for a foreign subject, unregistered kind or invalid member
  /// @throws UnsupportedOperationException if the implementation lacks end queries
  /// @since 0.2.15
  default List<Element> peersAtEnds(Element subject, Name member) {
    Objects.requireNonNull(subject, "subject");
    Objects.requireNonNull(member, "member");
    throw new UnsupportedOperationException("Peer end queries are not supported");
  }

  /// Asks which peers of a kind exist, with the scope and proposal restrictions of [#peers(Name)].
  /// Only the names are recorded. Changing a member alone leaves the answer current.
  ///
  /// @param kind the kind registered by the solver's component
  /// @return the immutable names in code point order
  /// @throws NullPointerException for a null kind
  /// @throws IllegalArgumentException for an unregistered kind
  /// @throws UnsupportedOperationException if the implementation lacks membership queries
  default List<Name> peerNames(Name kind) {
    Objects.requireNonNull(kind, "kind");
    throw new UnsupportedOperationException("Peer membership queries are not supported");
  }

  /// Looks up a peer by name regardless of distance, with the scope and proposal restrictions of
  /// [#peers(Name)]. The engine records its own digest or the absence of a match.
  ///
  /// @param kind the kind registered by the solver's component
  /// @param name the name to look up
  /// @return the restricted peer view, or empty for the target or a name outside the kind
  /// @throws NullPointerException for a null argument
  /// @throws IllegalArgumentException for an unregistered kind
  /// @throws UnsupportedOperationException if the implementation lacks by-name queries
  default Optional<Element> peer(Name kind, Name name) {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(name, "name");
    throw new UnsupportedOperationException("Peer lookup is not supported");
  }

  /// Lists the elements that name the target in a member of a name, so that a solver can tell which
  /// elements build with the target though the target names none of them.
  ///
  /// The answer holds every element but the target that has a member of the name whose value names
  /// the target, one element or a list of them, as written or by default. The kinds may be of any
  /// component, and an element that a library gives to the design counts. Kernel blocks such as
  /// `protection` and `cells` do not. A name that stands in a record of a member does not count,
  /// and neither does a member that takes a word or a string which happens to be the target's name.
  ///
  /// The answer is names and no more. [#named(Name)] still gives only what the target's own members
  /// name.
  ///
  /// The engine records each asked member with the names given. A saved solution becomes stale when
  /// they differ, and this query makes it stale at no other change of those elements. The query
  /// makes no element wait for another, so it takes no part in the order of the solves.
  ///
  /// A solve that asks for a member cannot propose a new element that names the target in it, since
  /// it was not told of that element, and the engine refuses the edit.
  ///
  /// @param member the name of a member that elements name the target in
  /// @return an unmodifiable list of element names in code point order, each once
  /// @throws NullPointerException if the member is null
  /// @throws UnsupportedOperationException if this implementation does not support the query
  /// @since 0.2.10
  default List<Name> namedBy(Name member) {
    Objects.requireNonNull(member, "member");
    throw new UnsupportedOperationException("Namer queries are not supported");
  }

  /// Reads the requested design members of every other element of the selected kind that names the
  /// subject through the reference, including defaults and libraries. The world must use the
  /// solver's component. The kind must belong to that component or one it requires, directly or
  /// transitively, excluding the kernel. A library can supply matches even when the world omits the
  /// required component. To add an element of that kind, the world must list its component.
  ///
  /// The answer, including an empty one, guards the proposal and is replayed at compile. Use
  /// [#predictLinks(DesignLink, List)] to identify additions that will join it.
  ///
  /// @param link the question for the target or an actual peer returned to this solve
  /// @return the immutable rows, once each in name order
  /// @throws IllegalArgumentException for a foreign subject, an inaccessible kind, a member outside
  ///   the declaration, a file member or a reference of another type
  /// @throws UnsupportedOperationException if the implementation lacks these questions
  /// @since 0.2.13
  default List<DesignRow> incoming(DesignLink link) {
    Objects.requireNonNull(link);
    throw new UnsupportedOperationException("Incoming design questions are not supported");
  }

  /// Follows a reference on the target or a returned peer. The same component scope as [#incoming]
  /// applies, including library elements. Only the requested written values are exposed. An absent
  /// reference without a default returns an empty list. The answer is replayed at compile.
  ///
  /// @param link the reference on the subject and the members to project on each match
  /// @return immutable rows in reference order, including repetitions
  /// @throws IllegalArgumentException for an invalid subject, reference, kind or projection
  /// @throws UnsupportedOperationException if the implementation lacks these questions
  /// @since 0.2.13
  default List<DesignRow> outgoing(DesignLink link) {
    Objects.requireNonNull(link);
    throw new UnsupportedOperationException("Outgoing design questions are not supported");
  }

  /// Guards the offer with equality of a previously read outgoing answer before and after edits.
  ///
  /// @param link the question already asked
  /// @throws IllegalArgumentException if the question was not asked
  /// @throws UnsupportedOperationException if the implementation lacks these conditions
  /// @since 0.2.13
  default void requireOutgoing(DesignLink link) {
    Objects.requireNonNull(link);
    throw new UnsupportedOperationException("Outgoing design conditions are not supported");
  }

  /// Declares which new elements will join the answer to an earlier [#incoming] question. The
  /// engine derives the new rows from the proposed edits and checks the exact result. Without this
  /// call the predicted list is empty.
  ///
  /// @param link the question already asked
  /// @param additions the distinct names of all new matches
  /// @throws IllegalArgumentException if the question was not asked, the prediction is repeated or
  ///   a name occurs twice
  /// @throws UnsupportedOperationException if the implementation lacks these questions
  /// @since 0.2.13
  default void predictLinks(DesignLink link, List<Name> additions) {
    Objects.requireNonNull(link);
    List.copyOf(additions);
    throw new UnsupportedOperationException("Design predictions are not supported");
  }

  /// Requires no match before the edits and exactly the specified fresh additions afterward,
  /// including at acceptance of the whole set. This condition gives no answer and leaves no
  /// continuing observation in the solved file.
  ///
  /// @param link the question with an empty member list
  /// @param additions the distinct names of the additions
  /// @throws IllegalArgumentException for an invalid question or list of names
  /// @throws UnsupportedOperationException if the implementation lacks these conditions
  /// @since 0.2.13
  default void requireUnlinked(DesignLink link, List<Name> additions) {
    Objects.requireNonNull(link);
    List.copyOf(additions);
    throw new UnsupportedOperationException("Design conditions are not supported");
  }

  /// Requires absence and then one fresh addition for a particular written key.
  ///
  /// @param link the question with an empty member list
  /// @param key a written integer or local name that a match must also hold
  /// @param addition the name of the one addition
  /// @throws IllegalArgumentException for an invalid question or key
  /// @throws UnsupportedOperationException if the implementation lacks these conditions
  /// @since 0.2.13
  default void requireUnlinked(DesignLink link, DesignKey key, Name addition) {
    Objects.requireNonNull(link);
    Objects.requireNonNull(key);
    Objects.requireNonNull(addition);
    throw new UnsupportedOperationException("Design conditions are not supported");
  }

  /// Requires a [DesignEdit.NewElement] in this solution to take a name unused anywhere in the
  /// captured assembly. The engine checks the condition again at acceptance.
  ///
  /// @param name the name of the proposed element
  /// @throws UnsupportedOperationException if the implementation lacks name conditions
  default void requireUnused(Name name) {
    Objects.requireNonNull(name);
    throw new UnsupportedOperationException("Name conditions are not supported");
  }

  /// Like [#requireUnused], but permits a no-op if the component, kind and all written members
  /// match the proposal exactly, including omissions. The match grants no ownership.
  ///
  /// @param name the name of the proposed element
  /// @throws UnsupportedOperationException if the implementation lacks name conditions
  default void requireUnusedOrExact(Name name) {
    Objects.requireNonNull(name);
    throw new UnsupportedOperationException("Name conditions are not supported");
  }

  /// Requests a review of an earlier proposal in the design before this job's edits. The summary
  /// reports the old name as present, missing or unverified. The solver receives no answer and the
  /// report creates no dependency or condition on acceptance.
  ///
  /// @param link the reference to the target or a returned peer, with an empty member list
  /// @param oldName the name previously proposed
  /// @throws UnsupportedOperationException if the implementation lacks review reports
  default void reportPrevious(DesignLink link, Name oldName) {
    Objects.requireNonNull(link);
    Objects.requireNonNull(oldName);
    throw new UnsupportedOperationException("Review reports are not supported");
  }

  /// Like [#reportPrevious(DesignLink, Name)], with a written key that can also distinguish a
  /// detached element or a possible rename. The report describes evidence, not authorship.
  ///
  /// @param link the reference to the target or a returned peer, with an empty member list
  /// @param oldName the name previously proposed
  /// @param key a written integer or local name
  /// @throws UnsupportedOperationException if the implementation lacks review reports
  default void reportPrevious(DesignLink link, Name oldName, DesignKey key) {
    Objects.requireNonNull(link);
    Objects.requireNonNull(oldName);
    Objects.requireNonNull(key);
    throw new UnsupportedOperationException("Review reports are not supported");
  }

  /// Reserves the first unused name for a new element in this proposal. The engine includes the
  /// whole design, libraries, earlier jobs and earlier selections in this solve. It checks the
  /// choice again at acceptance and refuses any occupied addition in the job.
  ///
  /// @param candidates the distinct names to try, in order
  /// @return the first unused name
  /// @throws IllegalArgumentException for an empty list, a duplicate or exhaustion
  /// @throws UnsupportedOperationException if the implementation lacks reservations
  /// @since 0.2.13
  default Name firstUnused(List<Name> candidates) {
    List.copyOf(candidates);
    throw new UnsupportedOperationException("Name reservations are not supported");
  }

  /// Opens a view of the captured design with exactly these member assignments applied to the
  /// target. Return the same assignments in one [DesignEdit.Members] in the solution. Their order
  /// may differ. An offer using this view requires a solve guard, even for an empty answer.
  /// Questions on this problem continue to use the original design.
  ///
  /// @param edit the member assignments to propose
  /// @return the edited design questions for this solve
  /// @throws NullPointerException when the edit is null
  /// @throws IllegalArgumentException when the edit cannot be applied or differs from the one
  ///   already used for a proposed view
  /// @throws UnsupportedOperationException if the implementation lacks proposed views
  /// @since 0.2.13
  default ProposedView proposed(DesignEdit.Members edit) {
    Objects.requireNonNull(edit);
    throw new UnsupportedOperationException("Proposed views are not supported");
  }
}

/// Keeps the rule-world descriptor available to authoring parts compiled against it.
interface ProblemWorld {
  /// {@return the read-only snapshot through the original rule-world interface}
  WorldView world();
}
