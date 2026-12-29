package fixture.toolpeers.authoring;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolPeers;
import org.assemblyengine.authoring.api.ToolView;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// An isolated drawing tool. The test sends questions through the same callback as a real edit.
public final class Drawing implements Authoring, Tool {
  private static final Name POINT = new Name("point");
  private static final Name LINE = new Name("line");
  private static final Name PATH = new Name("path");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.tool(
        new ToolDeclaration(
            new Name("draw"),
            List.of(new Name("stroke"), new Name("open")),
            List.of(new Handle(POINT, List.of(Axis.X, Axis.Y, Axis.Z), 1000)),
            this));
  }

  @Override
  public Session begin(Element element) {
    throw new AssertionError("expected the captured view");
  }

  @Override
  public Session scratch(Name kind, Name element) {
    throw new AssertionError("expected the captured view");
  }

  @Override
  public Session begin(Element element, ToolView view) {
    return open(view, new Proposal(List.of()));
  }

  @Override
  public Session scratch(Name kind, Name element, ToolView view) {
    return open(view, new Proposal(List.of(new Edit(PATH, "[[0, 0, 0]]"))));
  }

  private static Session open(ToolView view, Proposal proposal) {
    System.setProperty("assembly.toolpeers.view", view.peers().isPresent() ? "present" : "absent");
    String question = System.getProperty("assembly.toolpeers.question", "");
    if (question.startsWith("setting/")) {
      System.setProperty("assembly.toolpeers.answer", setting(view, question));
    } else if (question.equals("all")) {
      var peers = view.peers().orElseThrow();
      long start = System.nanoTime();
      var lines = peers.peers(LINE);
      long elapsed = System.nanoTime() - start;
      System.setProperty("assembly.toolpeers.all", lines.size() + "," + elapsed);
    } else if (!question.isEmpty()) {
      System.setProperty("assembly.toolpeers.answer", answer(view.peers().orElseThrow(), question));
    }
    return new Pending(view, proposal);
  }

  /// Compare a direct read with the omitted member of a peer when both views are available.
  private static String setting(ToolView view, String question) {
    var names = question.substring("setting/".length()).split("/", -1);
    try {
      var group = names[0].equals("null") ? null : new Name(names[0]);
      var member = names[1].equals("null") ? null : new Name(names[1]);
      var result = view.setting(group, member);
      if (result.isEmpty()) return "unavailable";
      var value = result.orElseThrow();
      var answer = value.has() + "," + value.integerOrDefault();
      if (!question.equals("setting/style/rise") || view.peers().isEmpty()) return answer;
      var beam =
          view.peers().orElseThrow().peers(LINE).stream()
              .filter(e -> e.name().text().equals("beam"))
              .findFirst()
              .orElseThrow();
      return answer + "," + beam.integerOrSetting(Member.optional(member, Member.Type.INTEGER));
    } catch (IllegalArgumentException | NullPointerException refused) {
      return refused.getClass().getSimpleName();
    }
  }

  /// Ask an unrestricted question or a list of single-cell boxes, retaining the exact refusal.
  private static String answer(ToolPeers peers, String question) {
    var parts = question.split(";", -1);
    try {
      var kind = parts[0].equals("null") ? null : new Name(parts[0]);
      if (question.equals("restricted")) return restricted(peers.peers(LINE));
      var elements = parts.length == 1 ? peers.peers(kind) : peers.peersNear(kind, boxes(parts[1]));
      return String.join(",", elements.stream().map(e -> e.name().text()).toList());
    } catch (IllegalArgumentException | NullPointerException refused) {
      return refused.getClass().getSimpleName();
    }
  }

  private static List<Box> boxes(String input) {
    if (input.equals("null")) return null;
    if (input.equals("entry")) return java.util.Collections.singletonList(null);
    if (input.isEmpty()) return List.of();
    return java.util.Arrays.stream(input.split("/", -1))
        .map(text -> {
          String[] xyz = text.split(",", -1);
          var point =
              new Position(Long.parseLong(xyz[0]), Long.parseLong(xyz[1]), Long.parseLong(xyz[2]));
          return new Box(point, point);
        })
        .toList();
  }

  /// A peer cannot recover a file or another element's digest, even by asking for a default.
  private static String restricted(List<Element> elements) {
    var beam =
        elements.stream().filter(e -> e.name().text().equals("beam")).findFirst().orElseThrow();
    var file = new Name("file");
    var kit = new Name("kit");
    var reference = new Name("reference");
    if (beam.has(file) || beam.has(kit)) throw new AssertionError("file presence");
    refused(() -> beam.dataFile(file));
    refused(() -> beam.dataFileDigest(file));
    refused(() -> beam.dataFileOrDefault(Member.optional(file, Member.Type.DATA_FILE)));
    refused(() -> beam.kit(kit));
    refused(() -> beam.kitOrDefault(Member.optional(Member.kitFile(kit))));
    refused(() -> beam.digestOf(reference));
    refused(() -> beam.feature(reference, new Name("height")));
    refused(() -> beam.facet(reference, new RoleName("toolpeers:height")));
    try {
      elements.clear();
      throw new AssertionError("mutable peer list");
    } catch (UnsupportedOperationException immutable) {
      var digest = beam.digest();
      var bytes = new byte[digest.remaining()];
      digest.get(bytes);
      return beam.integer(new Name("width"))
          + ","
          + beam.integerOrDefault(Member.optional(new Name("weight"), Member.Type.INTEGER))
          + ","
          + beam.integerOrSetting(Member.optional(new Name("rise"), Member.Type.INTEGER))
          + ","
          + beam.element(reference).text()
          + ","
          + java.util.HexFormat.of().formatHex(bytes);
    }
  }

  private static void refused(Runnable read) {
    try {
      read.run();
      throw new AssertionError("restricted read succeeded");
    } catch (IllegalStateException expected) {
      // The member exists in the design but the projection cannot read it.
    }
  }

  /// The pending point follows a line at the pointer's horizontal coordinates.
  private static final class Pending implements Session {
    private final ToolView view;
    private final Proposal proposal;
    private final IdentityHashMap<Element, Boolean> seen = new IdentityHashMap<>();
    private Point point = new Point(0, 0, 0);
    private int queries;
    private long elapsed;

    Pending(ToolView view, Proposal proposal) {
      this.view = view;
      this.proposal = proposal;
    }

    @Override
    public State state() {
      return new State(List.of(new HandlePoint(POINT, 0, point, Optional.empty())), proposal);
    }

    @Override
    public State move(Name handle, int index, Point to) {
      readSetting();
      point = view.peers().map(peers -> place(peers, to)).orElse(to);
      return state();
    }

    /// Search the full height at one horizontal point. A repeated identity proves that the worker
    /// reuses the restricted projection when different questions return the same line.
    private Point place(ToolPeers peers, Point to) {
      long x = to.x() / 1000;
      long z = to.z() / 1000;
      var column = new Box(new Position(x, -64, z), new Position(x, 320, z));
      long start = System.nanoTime();
      var lines = peers.peersNear(LINE, List.of(column));
      long duration = System.nanoTime() - start;
      if (queries == 0) System.setProperty("assembly.toolpeers.first", Long.toString(duration));
      else elapsed += duration;
      for (var line : lines) {
        seen.put(line, true);
      }
      System.setProperty("assembly.toolpeers.moves", ++queries + "," + seen.size() + "," + elapsed);
      for (var line : lines) {
        var path = line.positions(PATH);
        if (path.size() < 2) continue;
        var a = path.getFirst();
        var b = path.getLast();
        if (x >= a.x() && x <= b.x() && z >= a.z() && z <= b.z()) {
          return new Point(to.x(), a.y() * 1000, to.z());
        }
      }
      return to;
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      throw new AssertionError("unexpected insert");
    }

    @Override
    public State remove(Name handle, int index) {
      throw new AssertionError("unexpected remove");
    }

    @Override
    public Proposal commit() {
      readSetting();
      return proposal;
    }

    private void readSetting() {
      var question = System.getProperty("assembly.toolpeers.question", "");
      if (question.startsWith("setting/")) {
        System.setProperty("assembly.toolpeers.answer", setting(view, question));
      }
    }

    @Override
    public void cancel() {}
  }
}
