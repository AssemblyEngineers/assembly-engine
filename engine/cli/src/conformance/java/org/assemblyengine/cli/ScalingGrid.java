package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/// The work counted for the operations on one grid, in the order a person runs them: the first
/// build, a plan of what was built, and a move of one node with the solve and accept it causes.
record ScalingGrid(
    Map<ScalingWork.Work, Long> firstBuild,
    Map<ScalingWork.Work, Long> plan,
    Map<ScalingWork.Work, Long> move,
    int solvedAfterMove) {

  static ScalingGrid counted(Path directory, int elements) throws IOException {
    var site = new ScalingWorld(64, elements, 0, 0).write(directory.resolve("grid" + elements));
    var firstBuild = ScalingWork.count(() -> ScalingRun.accept(site, ScalingRun.solve(site)));
    var plan = ScalingWork.count(() -> ScalingRun.plan(site));
    ScalingRun.move(site, elements);
    var offers = new JsonNode[1];
    var move =
        ScalingWork.count(() -> {
          offers[0] = ScalingRun.solve(site);
          ScalingRun.accept(site, offers[0]);
        });
    return new ScalingGrid(firstBuild, plan, move, offers[0].size());
  }
}
