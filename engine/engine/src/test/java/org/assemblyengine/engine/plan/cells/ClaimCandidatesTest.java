package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.plan.core.DirectSupport;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.Test;

/// Checks the broad phase against the support offsets and the distant-assembly fixture.
class ClaimCandidatesTest {
  private static final Position P = new Position(1, 1, 1);
  private static final Position R = new Position(1, 2, 1);
  private static final Headers.Assembly AMBER = header("amber", P, P);
  private static final Headers.Assembly BLUE = header("blue", R, R);

  private static Headers.Assembly header(String name, Position min, Position max) {
    return new Headers.Assembly(name, "minecraft:overworld", new Box(min, max));
  }

  @Test
  void includesAClaimWhoseSupportLiesOutsideItsBounds() {
    var other = new Headers.Assembly("other", "minecraft:the_end", BLUE.bounds());
    var headers = List.of(AMBER, BLUE, other);
    assertEquals(List.of(BLUE), ClaimCandidates.select(AMBER, headers, List.of(P)));
    assertEquals(List.of(BLUE), ClaimCandidates.select(AMBER, headers, List.of(R)));
    assertTrue(ClaimCandidates.select(AMBER, headers, List.of(new Position(1, 0, 1))).isEmpty());
  }

  @Test
  void everyRegistrySupportAndPartnerDirectionFitsTheCandidateReach() {
    var cell = new org.assemblyengine.sync.protocol.Position(R.x(), R.y(), R.z());
    for (var direction : Registry.Direction.values()) {
      var at = DirectSupport.at(cell, direction);
      var support = new Position(at.x(), at.y(), at.z());
      assertEquals(CellPrediction.step(R, direction), support);
      assertEquals(List.of(BLUE), ClaimCandidates.select(AMBER, List.of(BLUE), List.of(support)));
    }
    var gravity = DirectSupport.below(cell);
    assertEquals(P, new Position(gravity.x(), gravity.y(), gravity.z()));
    assertEquals(List.of(BLUE), ClaimCandidates.select(AMBER, List.of(BLUE), List.of(P)));
  }

  @Test
  void excludesAllDistantDesignsUntilTheirBoundsMoveIntoRange() {
    var headers = new ArrayList<Headers.Assembly>();
    for (int i = 0; i < 24; i++) {
      long x = 256 + 16L * i;
      headers.add(header("far_" + i, new Position(x, 0, 0), new Position(x + 15, 15, 15)));
    }
    var touched = List.of(P, new Position(2, 1, 1));
    assertTrue(ClaimCandidates.select(AMBER, headers, touched).isEmpty());
    var moved = header("far_0", new Position(2, 1, 1), new Position(271, 15, 15));
    headers.set(0, moved);
    assertEquals(List.of(moved), ClaimCandidates.select(AMBER, headers, touched));
  }

  @Test
  void wideningAtTheLimitsNeverWraps() {
    var low = new Position(Long.MIN_VALUE, 0, 0);
    var high = new Position(Long.MAX_VALUE, 0, 0);
    var headers = List.of(header("low", low, low), header("high", high, high));
    assertEquals(List.of(headers.getFirst()), ClaimCandidates.select(AMBER, headers, List.of(low)));
    assertEquals(List.of(headers.getLast()), ClaimCandidates.select(AMBER, headers, List.of(high)));
  }
}
