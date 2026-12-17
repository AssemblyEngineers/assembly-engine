package org.assemblyengine.engine.render.scene;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.LazyDesign;
import org.assemblyengine.engine.editor.RetainedCompile;

/// The retained compile of a scene tiles fixture case, read from the facts of its `design.txt`: the
/// cells after composition with their owners, the elements held out of the plan, the masks of the
/// families, and what the stored snapshot gives some cells. The runs the facts give are worked out
/// from them here, so a case is held to the request and the layer built over the same runs, and not
/// to the planner. The engine's tests and the command line's conformance test share it.
public final class DesignFacts {
  private static final String AIR = "minecraft:air";

  /// A cell's place, ordered by y, then z, then x as the runs are.
  private record Place(long y, long z, long x) implements Comparable<Place> {
    @Override
    public int compareTo(Place other) {
      int byY = Long.compare(y, other.y);
      if (byY != 0) {
        return byY;
      }

      int byZ = Long.compare(z, other.z);
      return byZ != 0 ? byZ : Long.compare(x, other.x);
    }
  }

  /// A block and its properties.
  private record Content(String block, Map<String, String> properties) {
    /// Reads `block[name=value,name=value]`.
    static Content parse(String text) {
      int open = text.indexOf('[');
      var properties = new TreeMap<String, String>();
      if (open < 0) {
        return new Content(text, properties);
      }

      for (String pair : text.substring(open + 1, text.length() - 1).split(",", -1)) {
        int equals = pair.indexOf('=');
        properties.put(pair.substring(0, equals), pair.substring(equals + 1));
      }

      return new Content(text.substring(0, open), properties);
    }

    /// The content without the properties given.
    Content without(Set<String> masked) {
      var kept = new TreeMap<>(properties);
      kept.keySet().removeAll(masked);
      return new Content(block, kept);
    }
  }

  private DesignFacts() {}

  /// The retained compile the facts state, or none when they are not given.
  public static RetainedCompile read(List<String> lines) {
    if (lines.isEmpty()) {
      return RetainedCompile.NONE;
    }

    String compile = "";
    boolean stale = false;
    var versions = new TreeMap<String, Integer>();
    var masks = new HashMap<String, Set<String>>();
    var held = new HashSet<String>();
    var planned = new TreeMap<Place, String[]>();
    var world = new HashMap<Place, Content>();

    for (String raw : lines) {
      String line = raw.strip();
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }

      String[] f = line.split("\\s+", -1);
      switch (f[0]) {
        case "compile" -> compile = f[1];
        case "stale" -> stale = true;
        case "version" -> versions.put(f[1], Integer.parseInt(f[2]));
        case "mask" -> masks.put(f[1], new HashSet<>(Arrays.asList(f).subList(2, f.length)));
        case "element" -> {
          if (f.length > 2 && f[2].equals("held")) {
            held.add(f[1]);
          }
        }
        case "cell", "conflict" -> {
          boolean conflict = f[0].equals("conflict");
          // Every contender of a conflict is held out of the plan.
          if (conflict) {
            held.addAll(Arrays.asList(f).subList(4, f.length));
          }

          for (long x : columns(f[1])) {
            var at = new Place(Long.parseLong(f[2]), Long.parseLong(f[3]), x);
            planned.put(at, conflict ? contenders(f) : new String[] {"cell", f[4], f[5]});
          }
        }
        case "world" -> {
          for (long x : columns(f[1])) {
            world.put(
                new Place(Long.parseLong(f[2]), Long.parseLong(f[3]), x), Content.parse(f[4]));
          }
        }
        default -> throw new IllegalArgumentException("not a fact of a design: " + line);
      }
    }

    var runs = new ArrayList<DesignCells.Run>();
    planned.forEach((at, value) -> append(runs, cell(at, value, held, masks, world)));

    var design = Optional.of(LazyDesign.of(new DesignCells(runs)));
    return new RetainedCompile.Bound(compile, stale, versions, design);
  }

  /// The contenders of a conflict line, sorted by the line's author or not, with the word first.
  private static String[] contenders(String[] line) {
    var names = new ArrayList<>(Arrays.asList(line).subList(4, line.length));
    names.sort(CodePointOrder.INSTANCE);

    var out = new ArrayList<String>();
    out.add("conflict");
    out.addAll(names);
    return out.toArray(new String[0]);
  }

  /// The one-cell run a fact gives.
  private static DesignCells.Run cell(
      Place at,
      String[] value,
      Set<String> held,
      Map<String, Set<String>> masks,
      Map<Place, Content> world) {
    if (value[0].equals("conflict")) {
      return new DesignCells.Conflict(
          at.x, at.y, at.z, 1, Arrays.asList(value).subList(1, value.length));
    }

    String owner = value[1];
    Content content = Content.parse(value[2]);
    Set<String> mask = masks.getOrDefault(content.block(), Set.of());
    Content seen = world.get(at);
    boolean same =
        seen != null
            && seen.block().equals(content.block())
            && seen.without(mask).equals(content.without(mask));
    boolean clear = content.block().equals(AIR) && content.properties().isEmpty();

    return new DesignCells.Owned(
        at.x,
        at.y,
        at.z,
        1,
        clear ? DesignCells.Role.CLEAR : DesignCells.Role.WRITE,
        content.block(),
        content.properties(),
        owner,
        held.contains(owner),
        !held.contains(owner) && same);
  }

  /// Adds a one-cell run, joined to the last when it continues it.
  private static void append(List<DesignCells.Run> runs, DesignCells.Run cell) {
    if (!runs.isEmpty() && runs.getLast().continuedBy(cell)) {
      DesignCells.Run last = runs.removeLast();
      runs.add(last.part(last.x(), last.length() + 1));
    } else {
      runs.add(cell);
    }
  }

  /// A column as `n` or `a..b`.
  private static long[] columns(String text) {
    int dots = text.indexOf("..");
    if (dots < 0) {
      return new long[] {Long.parseLong(text)};
    }

    long from = Long.parseLong(text.substring(0, dots));
    long to = Long.parseLong(text.substring(dots + 2));
    var out = new long[Math.toIntExact(to - from + 1)];
    for (int i = 0; i < out.length; i++) {
      out[i] = from + i;
    }

    return out;
  }
}
