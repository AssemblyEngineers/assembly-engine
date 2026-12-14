package org.assemblyengine.engine.apply;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.sync.protocol.Position;

/// The accepted index has at most one live scoped record per position in a chunk. That claim
/// retains other roles at the same position while its own receipt supplies the content for drift.
final class ScopedClaims {
  private final Map<Position, IndexRecord> claims;

  private ScopedClaims(Map<Position, IndexRecord> claims) {
    this.claims = claims;
  }

  /// Retired claims cannot hide evidence from the current live owners.
  static ScopedClaims in(List<IndexRecord> records, Set<Integer> scopedRoles) {
    var claims = new LinkedHashMap<Position, IndexRecord>();
    for (IndexRecord record : records) {
      if (record.isLive() && scopedRoles.contains(record.role())) {
        claims.put(record.position(), record);
      }
    }
    return new ScopedClaims(claims);
  }

  boolean retains(IndexRecord record) {
    IndexRecord claim = claims.get(record.position());
    return claim != null && claim.role() != record.role();
  }

  /// A build check can set a position aside only if its receipt still holds the cell and the claim
  /// belongs to a later receipt.
  Set<Position> retainedFrom(List<IndexRecord> records, long receipt) {
    if (claims.isEmpty()) {
      return Set.of();
    }
    var own = new LinkedHashMap<Position, Integer>();
    for (IndexRecord record : records) {
      if (record.isLive() && record.since() == receipt) {
        Position at = record.position();
        if (claims.containsKey(at)) {
          own.put(at, record.role());
        }
      }
    }

    var retained = new LinkedHashSet<Position>();
    claims.forEach((at, claim) -> {
      Integer role = own.get(at);
      if (role != null && role != claim.role() && claim.since() > receipt) {
        retained.add(at);
      }
    });
    return retained;
  }
}
