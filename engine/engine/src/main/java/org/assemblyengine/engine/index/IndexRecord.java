package org.assemblyengine.engine.index;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.assemblyengine.sync.protocol.Position;

/// One record of a chunk file: an element owns a cell under a role from the receipt `since` until
/// the receipt `until`, with the co-owners that share it.
///
/// @param x the cell's x
/// @param y the cell's y
/// @param z the cell's z
/// @param role the id of the role
/// @param element the id of the element
/// @param since the number of the receipt that merged the record
/// @param until 0 while the record is live, or the number of the receipt that retired it
/// @param coOwners the ids of the co-owners, in ascending order
public record IndexRecord(
    long x, long y, long z, int role, int element, long since, long until, List<Integer> coOwners) {
  /// The order of the records of a chunk file: `y`, then `z`, then `x`, then `role`, then `since`.
  public static final Comparator<IndexRecord> ORDER =
      Comparator.comparingLong(IndexRecord::y)
          .thenComparingLong(IndexRecord::z)
          .thenComparingLong(IndexRecord::x)
          .thenComparingInt(IndexRecord::role)
          .thenComparingLong(IndexRecord::since);

  /// Copies the co-owners.
  public IndexRecord {
    coOwners = List.copyOf(coOwners);
  }

  /// A live record, as a merge adds it.
  public static IndexRecord live(
      Position at, int role, int element, long since, List<Integer> coOwners) {
    return new IndexRecord(at.x(), at.y(), at.z(), role, element, since, 0, coOwners);
  }

  /// A live record with no co-owner.
  public static IndexRecord live(Position at, int role, int element, long since) {
    return live(at, role, element, since, List.of());
  }

  /// The cell the record is of.
  public Position position() {
    return new Position(x, y, z);
  }

  /// Whether the record is live, with an `until` of 0.
  public boolean isLive() {
    return until == 0;
  }

  /// The same record with another `until`.
  public IndexRecord withUntil(long next) {
    return new IndexRecord(x, y, z, role, element, since, next, coOwners);
  }

  /// Whether the record's element, or one of its co-owners, is one of the ids.
  public boolean heldBy(Set<Integer> ids) {
    return ids.contains(element) || coOwners.stream().anyMatch(ids::contains);
  }
}
