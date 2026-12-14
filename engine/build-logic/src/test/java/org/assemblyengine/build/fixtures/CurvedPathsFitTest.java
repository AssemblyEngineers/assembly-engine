package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.build.fixtures.CurvedPaths.Corner;
import org.assemblyengine.build.fixtures.CurvedPaths.Laying;
import org.assemblyengine.build.fixtures.CurvedPaths.Refusal;
import org.junit.jupiter.api.Test;

class CurvedPathsFitTest {
  @Test
  void adjacentTangentsCanMeetButCannotOverlap() {
    Corner start = new Corner(0, 0, 0, 0);
    Corner firstTurn = new Corner(8, 0, 0, 2);
    Corner end = new Corner(12, 0, 4, 0);
    var meet = List.of(start, firstTurn, new Corner(8, 0, 4, 2), end);
    var overlap = List.of(start, firstTurn, new Corner(8, 0, 4, 3), end);

    assertEquals(Optional.empty(), CurvedPaths.refusal(meet, Laying.WALKED, List.of()));
    assertEquals(
        Optional.of(Refusal.UNFIT), CurvedPaths.refusal(overlap, Laying.WALKED, List.of()));
  }

  @Test
  void aWalkedPathRejectsAnEmptyLastLegOrAReversalWithoutAnArc() {
    Corner start = new Corner(0, 0, 0, 0);
    Corner turn = new Corner(8, 0, 0, 0);
    for (Corner end : List.of(turn, start)) {
      assertEquals(
          Optional.of(Refusal.UNFIT),
          CurvedPaths.refusal(List.of(start, turn, end), Laying.WALKED, List.of()));
    }
  }
}
