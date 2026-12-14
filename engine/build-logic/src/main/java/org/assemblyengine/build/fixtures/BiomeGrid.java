package org.assemblyengine.build.fixtures;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/// The biomes of a chunk as a grid of biome cells, 4 by 4 by 4 cells each, and the palette and runs
/// that encode the grid. The grid is walked from the lowest layer up, and in a layer z and then x
/// ascending, so a chunk of a given height holds four times that many biome cells.
final class BiomeGrid {
  private static final int ACROSS = 4;
  private static final int LAYER_CELLS = ACROSS * ACROSS;

  private BiomeGrid() {}

  /// A biome cell that holds another biome than the default, at x and z from 0 to 3 and a layer y
  /// counted from the lowest.
  record Spot(int x, int y, int z, String biome) {}

  /// A palette of biome ids and runs of a palette index and a count, flattened.
  record Encoded(List<String> palette, List<Long> runs) {}

  /// Every way the biomes of a chunk break the rules for a palette and its runs, each as a message.
  ///
  /// @param biomes the `biomes` member, already valid against its schema
  /// @param height the count of y layers of the snapshot's dimension
  /// @param at where the member is, for the messages
  static List<String> problems(JsonNode biomes, BigInteger height, String at) {
    var problems = new ArrayList<String>();
    JsonNode palette = biomes.path("palette");
    JsonNode runs = biomes.path("runs");
    for (int i = 1; i < palette.size(); i++) {
      for (int j = 0; j < i; j++) {
        if (palette.get(i).equals(palette.get(j))) {
          problems.add(
              "/" + at + "/palette/" + i + " repeats /" + at + "/palette/" + j + " (`R-BIOME-2`)");
        }
      }
    }
    if (runs.size() % 2 != 0) {
      problems.add("/" + at + "/runs is not pairs of an index and a count (`R-BIOME-3`)");
      return List.copyOf(problems);
    }

    BigInteger covered = BigInteger.ZERO;
    BigInteger previous = null;
    int seen = 0;
    for (int i = 0; i < runs.size(); i += 2) {
      BigInteger index = runs.get(i).bigIntegerValue();
      BigInteger count = runs.get(i + 1).bigIntegerValue();
      if (index.compareTo(BigInteger.valueOf(palette.size())) >= 0) {
        problems.add("/" + at + "/runs/" + i + " is not an index of the palette (`R-BIOME-3`)");
      } else if (index.compareTo(BigInteger.valueOf(seen)) > 0) {
        problems.add("/" + at + "/runs/" + i + " uses a biome before an earlier one (`R-BIOME-2`)");
      } else if (index.equals(BigInteger.valueOf(seen))) {
        seen++;
      }
      if (count.signum() < 1) {
        problems.add("/" + at + "/runs/" + (i + 1) + " is a count below 1 (`R-BIOME-3`)");
      }
      if (index.equals(previous)) {
        problems.add(
            "/" + at + "/runs/" + i + " repeats the index of the run before it (`R-BIOME-4`)");
      }
      previous = index;
      covered = covered.add(count);
    }

    BigInteger expected = BigInteger.valueOf(ACROSS).multiply(height);
    if (!covered.equals(expected)) {
      problems.add(
          "/"
              + at
              + "/runs cover "
              + covered
              + " biome cells, not the chunk's "
              + expected
              + " (`R-BIOME-3`)");
    }
    if (seen != palette.size()) {
      problems.add("/" + at + "/palette lists a biome no run uses (`R-BIOME-2`)");
    }
    return List.copyOf(problems);
  }

  /// The palette and runs of a chunk whose biome cells all hold the default biome except the spots.
  /// A spot out of the chunk, or two at one cell, is reported in `problems`, and the result is
  /// empty.
  static Optional<Encoded> encode(
      String fallback, List<Spot> spots, int height, List<String> problems) {
    int layers = height / ACROSS;
    var grid = new String[LAYER_CELLS * layers];
    Arrays.fill(grid, fallback);

    int before = problems.size();
    var taken = new LinkedHashMap<Integer, Spot>();
    for (Spot spot : spots) {
      if (spot.x() < 0
          || spot.x() >= ACROSS
          || spot.z() < 0
          || spot.z() >= ACROSS
          || spot.y() < 0
          || spot.y() >= layers) {
        problems.add(
            "the spot ["
                + spot.x()
                + ","
                + spot.y()
                + ","
                + spot.z()
                + "] is not a biome cell of a chunk of height "
                + height);
        continue;
      }
      int index = (spot.y() * ACROSS + spot.z()) * ACROSS + spot.x();
      if (taken.putIfAbsent(index, spot) != null) {
        problems.add(
            "two spots are at the biome cell [" + spot.x() + "," + spot.y() + "," + spot.z() + "]");
        continue;
      }
      grid[index] = spot.biome();
    }
    if (problems.size() != before) {
      return Optional.empty();
    }

    var palette = new ArrayList<String>();
    var runs = new ArrayList<Long>();
    Map<String, Integer> indices = new LinkedHashMap<>();
    int run = 0;
    for (int i = 0; i < grid.length; i++) {
      int index =
          indices.computeIfAbsent(
              grid[i],
              biome -> {
                palette.add(biome);
                return palette.size() - 1;
              });
      if (i > 0 && index == indices.get(grid[i - 1])) {
        run++;
        runs.set(runs.size() - 1, (long) run);
      } else {
        run = 1;
        runs.add((long) index);
        runs.add(1L);
      }
    }
    return Optional.of(new Encoded(List.copyOf(palette), List.copyOf(runs)));
  }

  /// The palette and runs a chunk's `biomes` member holds.
  static Encoded read(JsonNode biomes) {
    var palette = new ArrayList<String>();
    for (JsonNode id : biomes.path("palette")) {
      palette.add(id.stringValue());
    }
    var runs = new ArrayList<Long>();
    for (JsonNode run : biomes.path("runs")) {
      runs.add(run.asLong());
    }
    return new Encoded(List.copyOf(palette), List.copyOf(runs));
  }
}
