package org.assemblyengine.engine.ownership;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.sync.protocol.Position;
import org.jspecify.annotations.Nullable;

/// The accepted index has at most one live scoped record per position in a chunk. That claim
/// retains other roles at the same position while its own receipt supplies the content for drift.
public final class ScopedClaims {
  private final Map<Position, IndexRecord> claims;

  private ScopedClaims(Map<Position, IndexRecord> claims) {
    this.claims = claims;
  }

  /// Retired claims cannot hide evidence from the current live owners.
  public static ScopedClaims in(List<IndexRecord> records, Set<Integer> scopedRoles) {
    var claims = new LinkedHashMap<Position, IndexRecord>();
    for (IndexRecord record : records) {
      if (record.isLive() && scopedRoles.contains(record.role())) {
        claims.put(record.position(), record);
      }
    }
    return new ScopedClaims(claims);
  }

  /// Whether a claim on another role at the record's cell stands over it.
  public boolean retains(IndexRecord record) {
    return retainingClaim(record) != null;
  }

  /// A build check only sets aside cells covered by a claim applied after the build.
  public boolean retainsAfter(IndexRecord record, long receipt) {
    IndexRecord claim = retainingClaim(record);
    return claim != null && claim.since() > receipt;
  }

  private @Nullable IndexRecord retainingClaim(IndexRecord record) {
    IndexRecord claim = claims.get(record.position());
    return claim != null && claim.role() != record.role() ? claim : null;
  }
}
