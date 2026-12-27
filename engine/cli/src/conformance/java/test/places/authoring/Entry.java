package test.places.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;

/// The reader checks actual contact using its own design reads. A broad control makes the same
/// calculation on every joint, including those that are too far away to matter.
public final class Entry implements Authoring {
  private static final Name AT = new Name("at");
  private static final Name LINE = new Name("line");
  private static final Name STYLE = new Name("style");
  private static final Name LAYERS = new Name("layers");
  private static final Name PAD = new Name("pad");
  private static final Name ANSWER = new Name("answer");
  private static final Name JOINT = new Name("joint");
  private static final Name FOLLOWED = new Name("followed");
  private static final Name FOLLOWER = new Name("follower");
  private static final Name SPAN = new Name("span");
  private static final Name MODE = new Name("mode");
  private static final Name SOURCE = new Name("source");
  private static final Name PLAN = new Name("plan");
  private static final Name ADJUSTMENT = new Name("adjustment");
  private static final String COMPONENT = "test.places";

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(ANSWER, List.of(new Name("reader")), (problem, _) -> read(problem)));
    registry.solver(
        new SolverDeclaration(FOLLOWER, List.of(FOLLOWER), (problem, _) -> copy(problem)));
    registry.solver(
        new SolverDeclaration(ADJUSTMENT, List.of(ADJUSTMENT), (problem, _) -> adjust(problem)));
  }

  /// Stage the new pad in the same review as the dependent follower.
  private static Solution adjust(Problem problem) {
    var edit = new DesignEdit.Members(List.of(new Edit(PAD, "50")));
    problem.proposed(edit);
    return new Solution(
        ANSWER,
        ByteBuffer.allocate(1).put((byte) 50).flip(),
        "adjust",
        List.of(),
        List.of(),
        List.of(edit));
  }

  /// A repeated raw question costs no comparisons. Only a returned joint authorizes its reads.
  private static Solution read(Problem problem) {
    var subject = problem.element();
    var at = subject.box(AT);
    var mode = subject.has(MODE) ? subject.name(MODE).text() : "normal";
    var kind =
        switch (mode) {
          case "wide", "wide_project" -> new Name("broad");
          case "follow" -> FOLLOWED;
          case "layers" -> new Name("layered");
          case "scale" -> new Name("scaled");
          default -> JOINT;
        };
    var peers = problem.peersNear(kind, List.of(at));
    if (peers.size() != problem.peersNear(kind, List.of(at, at)).size())
      throw new IllegalStateException("repeat");
    boolean hit = false;
    for (var peer : peers) {
      if (mode.equals("conflict")) problem.peersNear(peer, new Name("reader"));
      hit |= touches(problem, peer, at.min(), kind.equals(FOLLOWED) ? FOLLOWER : SPAN);
    }
    var bytes = ByteBuffer.allocate(1).put((byte) (hit ? 1 : 0)).flip();
    if (mode.equals("cache")) {
      bytes.put(0, (byte) test.places.engine.Entry.lastPad());
    }
    if (mode.equals("both") || mode.equals("conflict")) {
      var edit = new DesignEdit.Members(List.of(new Edit(new Name("note"), "1")));
      var view = problem.proposed(edit);
      var projected = view.peersNear(kind, List.of(at));
      if (mode.equals("conflict")) view.peersNear(projected.get(0), new Name("reader"));
      return new Solution(ANSWER, bytes, "contact", List.of(), List.of(), List.of(edit));
    }
    var store = new StoreFile(new StoreName(Optional.of(subject.name()), "contact"), bytes);
    return new Solution(ANSWER, bytes, "contact", List.of(), List.of(store), List.of());
  }

  /// Compare the point to the actual interval and to the three detailed features separately.
  private static boolean touches(Problem problem, Element joint, Position point, Name firstKind) {
    var left = line(problem, joint, "first", firstKind);
    var right = line(problem, joint, "second", SPAN);
    long start = StrictMath.max(left.get(0).x(), right.get(0).x());
    long end = StrictMath.min(left.get(1).x(), right.get(1).x());
    long pad = pad(problem, joint);
    long x = point.x();
    long z = point.z();
    long y = point.y();
    if (y == 0 && z == 0 && x >= start - pad && x <= end + pad) return true;
    if (!joint.has(new Name("details"))) return false;
    return (x == start - pad && z == pad && y == 0)
        || (x == end && z == -pad && y == 0)
        || (x == end && z == 0 && y == 2 * pad);
  }

  /// Read the actual reference and scalar fallback through the solver's own observations.
  private static long pad(Problem problem, Element joint) {
    var mode = problem.element().name(MODE).text();
    if (mode.equals("project") || mode.equals("wide_project")) {
      var question = new DesignLink(joint, COMPONENT, STYLE, STYLE, List.of(PAD));
      var value = problem.outgoing(question).get(0).written().get(PAD);
      return ((DesignValue.IntegerValue) value).value();
    }
    var member = Member.optional(PAD, Member.Type.INTEGER);
    if (mode.equals("scale")) {
      var style = problem.peer(new Name("scale"), joint.element(STYLE)).orElseThrow();
      return style.integerOrDefault(member);
    }
    var name =
        mode.equals("layers")
            ? joint.record(LAYERS, 0).element(STYLE)
            : joint.elementOrDefault(Member.optional(STYLE, Member.Type.ELEMENT));
    return problem.peer(STYLE, name).orElseThrow().integerOrSetting(member);
  }

  /// Read only the written line at one reference, with no solution or digest access.
  private static List<Position> line(Problem problem, Element subject, String member, Name kind) {
    var question = new DesignLink(subject, COMPONENT, kind, new Name(member), List.of(LINE));
    var value = problem.outgoing(question).get(0).written().get(LINE);
    return ((DesignValue.Positions) value).values();
  }

  /// A checked copy makes the follower and the joint that names it reliable together.
  private static Solution copy(Problem problem) {
    var subject = problem.element();
    if (!subject.has(SOURCE))
      return new Solution(ANSWER, ByteBuffer.allocate(1), "fixed", List.of());
    var kind = FOLLOWED;
    if (subject.has(PLAN)) {
      if (problem.named(subject.element(PLAN)).dataFile(ANSWER).get(0) != 50)
        throw new IllegalStateException("missing adjustment");
      kind = new Name("staged");
    }
    var points = line(problem, subject, "source", new Name("guide"));
    var raw = "[[0,0,0],[" + points.get(1).x() + ",0,0]]";
    var edit = new DesignEdit.Members(List.of(new Edit(LINE, raw)));
    var proposed = problem.proposed(edit);
    var at = new Position(70, 0, 0);
    var distant =
        proposed.peersNear(kind, List.of(new org.assemblyengine.extension.api.space.Box(at, at)));
    var around = proposed.peersNear(kind);
    var contact =
        proposed.peersNear(
            kind,
            List.of(
                new org.assemblyengine.extension.api.space.Box(
                    new Position(20, 0, 0), new Position(20, 0, 0))));
    proposed.peersNear(contact.get(0), FOLLOWER);
    var bytes = ByteBuffer.allocate(2).put((byte) distant.size()).put((byte) around.size()).flip();
    return new Solution(ANSWER, bytes, "copy", List.of(), List.of(), List.of(edit));
  }
}
