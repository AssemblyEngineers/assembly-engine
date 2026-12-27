package test.proposed.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.ProposedView;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Copy a staged plan and save what the proposed trace sees on each side of a contact.
public final class Entry implements Authoring {
  private static final Name PLAN = new Name("plan");
  private static final Name LINE = new Name("line");
  private static final Name RADIUS = new Name("radius");
  private static final Name ANSWER = new Name("answer");
  private static final Name MODE = new Name("mode");

  @Override
  public void register(AuthoringRegistry registry) {
    var kinds = List.of(PLAN, new Name("trace"), new Name("wide"), new Name("unknown"));
    registry.solver(new SolverDeclaration(ANSWER, kinds, (problem, _) -> solve(problem)));
  }

  /// A plan publishes its three coordinates after its own digest. Other traces are independent.
  private static Solution solve(Problem problem) {
    var target = problem.element();
    if (!target.name().text().equals("guide") && target.has(PLAN)) return copy(problem, target);
    var answer = ByteBuffer.allocate(35).put(target.digest());
    for (var point : target.positions(LINE)) answer.put((byte) point.x());
    return new Solution(ANSWER, answer.flip(), "plan", List.of());
  }

  /// Both questions use the same edited line, even when the caller reads the original too.
  private static Solution copy(Problem problem, Element target) {
    var source = problem.named(target.element(PLAN)).dataFile(ANSWER);
    var line =
        new Edit(
            LINE, "[[0, 1, 0], [" + source.get(33) + ", 1, 0], [" + source.get(34) + ", 1, 0]]");
    var members = new DesignEdit.Members(List.of(line, new Edit(RADIUS, "1")));
    var view = problem.proposed(members);
    var mode = target.has(MODE) ? target.name(MODE).text() : "normal";
    var kind =
        new Name(
            switch (mode) {
              case "reach" -> "wide";
              case "uncovered" -> "unknown";
              default -> "trace";
            });
    var near = view.peersNear(kind);
    var b = near.getFirst();
    var around = view.peersNear(b, kind);
    var edited = around.getFirst();
    var digest = problem.digestWith(members.edits());
    for (int i = 0; i < digest.remaining(); i++) {
      if (edited.digest().get(i) != digest.get(i))
        throw new IllegalArgumentException("wrong edited digest");
    }
    if (edited.integer(RADIUS) != 1) {
      throw new IllegalArgumentException("wrong edited digest");
    }
    if (mode.equals("both") || mode.equals("separate") || mode.equals("conflict")) {
      original(problem, kind, mode, b, view);
    }
    if (mode.equals("origins")) origins(view, kind, near.getLast(), edited);
    var link = new DesignLink(edited, "test.proposed", PLAN, PLAN, List.of(LINE));
    if (view.outgoing(link).size() != 1) throw new IllegalArgumentException("missing plan");
    var incoming = new DesignLink(b, "test.proposed", kind, new Name("on"), List.of(RADIUS));
    if (view.incoming(incoming).size() != 1) throw new IllegalArgumentException("missing trace");
    var bytes =
        ByteBuffer.allocate(34)
            .put(edited.digest())
            .put((byte) near.size())
            .put((byte) around.size());
    return new Solution(
        ANSWER, bytes.flip(), "copy", List.of(), List.of(), changes(mode, members, line, kind));
  }

  /// Each returned target and the directly supplied target can ask the same design questions.
  private static void origins(ProposedView view, Name kind, Element peer, Element edited) {
    var second = view.peersNear(peer, kind).getFirst();
    var direct = view.element();
    if (edited.equals(second) || direct.equals(second) || direct.equals(edited)) {
      throw new IllegalArgumentException("the target lost a peer origin");
    }
    for (var subject : List.of(direct, second, edited)) {
      view.outgoing(new DesignLink(subject, "test.proposed", PLAN, PLAN, List.of(LINE)));
      view.incoming(new DesignLink(subject, "test.proposed", kind, new Name("on"), List.of()));
    }
  }

  /// Use the same original and projected peer as distinct subjects.
  private static void original(
      Problem problem, Name kind, String mode, Element projected, ProposedView view) {
    var boxes = List.of(new Box(new Position(0, 1, 0), new Position(4, 1, 0)));
    var original = problem.peersNear(kind, boxes).getFirst();
    var link = new DesignLink(original, "test.proposed", kind, new Name("on"), List.of());
    if (problem.incoming(link).size() != 1) throw new IllegalArgumentException("missing original");
    try {
      view.incoming(link);
      throw new IllegalStateException("original peer authorized a proposed question");
    } catch (IllegalArgumentException expected) {
      // The original answer has no authority in the projected graph.
    }
    try {
      problem.peersNear(projected, kind);
      throw new IllegalStateException("proposed peer authorized an original question");
    } catch (IllegalArgumentException expected) {
      // The same peer is a different object in the original graph.
    }
    if (mode.equals("both")) problem.peersNear(original, kind);
    if (mode.equals("conflict")) {
      problem.incoming(
          new DesignLink(original, "test.proposed", kind, new Name("on"), List.of(RADIUS)));
    }
  }

  /// Exercise the three invalid ways to return the observed member proposal.
  private static List<DesignEdit> changes(
      String mode, DesignEdit.Members edit, Edit line, Name kind) {
    return switch (mode) {
      case "different" -> List.of(new DesignEdit.Members(List.of(line, new Edit(RADIUS, "2"))));
      case "omit" -> List.of();
      case "add" ->
          List.of(
              edit,
              new DesignEdit.NewElement(
                  "test.proposed",
                  kind,
                  new Name("outside"),
                  List.of(
                      new Edit(LINE, "[[12, 1, 0], [13, 1, 0], [14, 1, 0]]"),
                      new Edit(RADIUS, "0"))));
      default -> List.of(edit);
    };
  }
}
