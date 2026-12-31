package org.assemblyengine.authoring.api;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.assemblyengine.extension.api.Name;

/// A solve that proposes data for one or more solved members, optional component store replacements
/// and optional changes to the design.
///
/// The engine checks each member and any stop subjects against the captured assembly. It also
/// checks store ownership, file and directory name collisions, and limits on the whole store after
/// replacing any previous file of the same name, and it checks the design edits as [DesignEdit]
/// describes. Returning this result proposes the changes for acceptance, and everything it proposes
/// is accepted or refused together.
///
/// A kind that declares several solved members can have one solve answer for all of them, so that
/// their files never come from different solves. A member that the solution leaves out keeps the
/// file it has, or stays without one.
///
/// @param member the target's solved data file member
/// @param data the raw payload bytes from the buffer's position to its limit
/// @param summary a user-facing description of the result
/// @param stops the individual stops in report order, or an empty list if none apply
/// @param storeFiles the files to create or replace in the solver's component store. An owned file
///   must belong to the target element.
/// @param edits the design edits, at most 1,024, with new blocks written in this order
/// @param others the data of the other solved members that the solve answers for, if any
public record Solution(
    Name member,
    ByteBuffer data,
    String summary,
    List<Stop> stops,
    List<StoreFile> storeFiles,
    List<DesignEdit> edits,
    List<SolvedMember> others)
    implements Outcome {
  private static final int MAX_EDITS = 1_024;

  /// Copies the buffer's remaining bytes without advancing it and copies the lists.
  ///
  /// @throws NullPointerException when a part is null or a list holds null
  /// @throws IllegalArgumentException when store file names repeat, more than 1,024 files are
  ///   proposed or their combined size exceeds 256 MiB, when there are more than 1,024 design
  ///   edits, two edits of one name or two [DesignEdit.Members], or when two of the solved members,
  ///   the first one included, are the same
  /// @since 0.2.6
  public Solution {
    Objects.requireNonNull(member, "a solution needs its data file member");
    Objects.requireNonNull(data, "a solution needs its data");
    Objects.requireNonNull(summary, "a solution needs a summary");
    stops = List.copyOf(Objects.requireNonNull(stops, "a solution needs its stops"));
    Objects.requireNonNull(storeFiles, "a solution needs its store files");
    if (storeFiles.size() > StoreFile.MAX_FILES) {
      throw new IllegalArgumentException("invalid solver store");
    }
    storeFiles = List.copyOf(storeFiles);

    checkStoreFiles(storeFiles);
    edits = List.copyOf(Objects.requireNonNull(edits, "a solution needs its design edits"));
    checkEdits(edits);
    others = List.copyOf(Objects.requireNonNull(others, "a solution needs its other members"));
    checkMembers(member, others);

    var copy = ByteBuffer.allocate(data.remaining());
    copy.put(data.duplicate());
    data = copy.flip().asReadOnlyBuffer();
  }

  /// Proposes solved data without replacing any private store files.
  ///
  /// @param member the target's solved data file member
  /// @param data the raw payload bytes from the buffer's position to its limit
  /// @param summary a user-facing description of the result
  /// @param stops the individual stops in report order, or an empty list if none apply
  /// @throws NullPointerException when an argument or a stop is null
  public Solution(Name member, ByteBuffer data, String summary, List<Stop> stops) {
    this(member, data, summary, stops, List.of());
  }

  /// Proposes solved data and store files without changing the design.
  ///
  /// @param member the target's solved data file member
  /// @param data the raw payload bytes from the buffer's position to its limit
  /// @param summary a user-facing description of the result
  /// @param stops the individual stops in report order, or an empty list if none apply
  /// @param storeFiles the files to create or replace in the solver's component store
  /// @throws NullPointerException when a part is null or a list holds null
  /// @throws IllegalArgumentException when the store files are refused
  public Solution(
      Name member, ByteBuffer data, String summary, List<Stop> stops, List<StoreFile> storeFiles) {
    this(member, data, summary, stops, storeFiles, List.of());
  }

  /// Proposes solved data, store files and changes to the design for one solved member.
  ///
  /// @param member the target's solved data file member
  /// @param data the raw payload bytes from the buffer's position to its limit
  /// @param summary a user-facing description of the result
  /// @param stops the individual stops in report order, or an empty list if none apply
  /// @param storeFiles the files to create or replace in the solver's component store
  /// @param edits the design edits
  /// @throws NullPointerException when a part is null or a list holds null
  /// @throws IllegalArgumentException when the store files or the design edits are refused
  /// @since 0.2.5
  public Solution(
      Name member,
      ByteBuffer data,
      String summary,
      List<Stop> stops,
      List<StoreFile> storeFiles,
      List<DesignEdit> edits) {
    this(member, data, summary, stops, storeFiles, edits, List.of());
  }

  /// A member has one file, so two payloads for it would leave which one holds to their order.
  private static void checkMembers(Name member, List<SolvedMember> others) {
    var members = new ArrayList<Name>();
    members.add(member);
    others.forEach(other -> members.add(other.member()));
    Checks.distinct(members, Name::text, "a solution gives the member ");
  }

  /// A name stands for one block, so two edits of it would leave which one holds to their order.
  private static void checkEdits(List<DesignEdit> edits) {
    if (edits.size() > MAX_EDITS) {
      throw new IllegalArgumentException("a solution holds at most 1,024 design edits");
    }

    var names = new ArrayList<Name>();
    int members = 0;
    for (DesignEdit edit : edits) {
      switch (edit) {
        case DesignEdit.Members _ -> members++;
        case DesignEdit.NewElement added -> names.add(added.name());
        case DesignEdit.GuardBox guard -> names.add(guard.name());
        case DesignEdit.RemoveGuard removed -> names.add(removed.name());
      }
    }
    if (members > 1) {
      throw new IllegalArgumentException("a solution holds one set of member edits");
    }
    Checks.distinct(names, Function.identity(), "a solution edits the name ");
  }

  /// Checks the output files independently of the captured store so a solution is valid on its own.
  private static void checkStoreFiles(List<StoreFile> files) {
    if (files.isEmpty()) return;

    var names = new LinkedHashSet<StoreName>();
    long bytes = 0;
    for (StoreFile file : files) {
      bytes += file.size();
      if (!names.add(file.name()) || bytes > StoreFile.MAX_TOTAL_BYTES) {
        throw new IllegalArgumentException("invalid solver store");
      }
    }
  }

  /// {@return an independent read-only view of the copied payload at position zero}
  @Override
  public ByteBuffer data() {
    return data.duplicate();
  }
}
