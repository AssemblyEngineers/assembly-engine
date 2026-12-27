package fixture.ends.authoring;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Select a continuation independently at each written end. The far-end case also uses a crossing's
/// own contacts, with a separate question graph for a moving follower.
public final class Entry implements Authoring {
  private static final Name LINE = new Name("line");
  private static final Name WIDTH = new Name("width");
  private static final Name TRACE = new Name("trace");
  private static final Name ANSWER = new Name("answer");
  private static final Name MODE = new Name("mode");
  private static final Name TYPE = new Name("type");
  private static final Position P = new Position(0, 65, 0);

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(new SolverDeclaration(ANSWER, List.of(TRACE), (problem, _) -> solve(problem)));
  }

  /// Keep the target's own digest separate from the names selected by the solver.
  private static Solution solve(Problem problem) {
    var target = problem.element();
    var mode = target.has(MODE) ? target.name(MODE).text() : "normal";
    if (mode.equals("far") || mode.equals("move") || mode.equals("both")) {
      return follower(problem, mode);
    }
    if (mode.equals("idle")) return result(target.digest(), "", List.of());
    var peers = problem.peersAtEnds(LINE);
    var line = target.has(LINE) ? target.positions(LINE) : List.<Position>of();
    var text =
        line.size() < 2
            ? ""
            : select(line, target.integer(WIDTH), peers)
                + ","
                + select(line.reversed(), target.integer(WIDTH), peers);
    return result(target.digest(), text, List.of());
  }

  /// The engine supplies contacts. Only the fixture decides which of them oppose the subject.
  private static String select(List<Position> line, long width, List<Element> peers) {
    long best = 0;
    String name = "";
    for (var peer : peers) {
      var other = peer.positions(LINE);
      long size = peer.integer(WIDTH);
      if (size >= width || size <= best || other.size() < 2) continue;
      if (opposes(line, other) || opposes(line, other.reversed())) {
        best = size;
        name = peer.name().text();
      }
    }
    return name;
  }

  /// The synthetic traces are flat. Compare the inward vectors at the same cell.
  private static boolean opposes(List<Position> first, List<Position> second) {
    var at = first.getFirst();
    if (!at.equals(second.getFirst())) return false;
    long x = first.get(1).x() - at.x();
    long z = first.get(1).z() - at.z();
    long u = second.get(1).x() - at.x();
    long v = second.get(1).z() - at.z();
    return x * v == z * u && x * u + z * v < 0;
  }

  /// Two spatial answers independently authorize the same far-end question.
  private static Solution follower(Problem problem, String mode) {
    var crossing = problem.peersNear(TRACE, List.of(new Box(P, P))).getFirst();
    var far = problem.peersAtEnds(crossing, LINE);
    var larger = new Box(P, new Position(1, 65, 0));
    var second = problem.peersNear(TRACE, List.of(larger)).getFirst();
    if (!far.equals(problem.peersAtEnds(second, LINE)))
      throw new IllegalStateException("changed answer");
    for (var peer : far) {
      problem.peersAtEnds(peer, LINE);
      if (peer.has(TYPE)) {
        problem.outgoing(
            new DesignLink(
                peer, "fixture.ends", new Name("style"), TYPE, List.of(new Name("grade"))));
      }
    }
    var text = names(far);
    if (mode.equals("far")) return result(problem.element().digest(), text, List.of());
    var edit = new DesignEdit.Members(List.of(new Edit(LINE, "[[0,65,0],[0,65,20]]")));
    var view = problem.proposed(edit);
    var b = view.peersNear(TRACE, List.of(new Box(P, P))).getFirst();
    if (!far.stream()
        .map(Element::name)
        .toList()
        .equals(view.peersAtEnds(b, LINE).stream().map(Element::name).toList())) {
      throw new IllegalStateException("the moving target joined its own answer");
    }
    if (mode.equals("both")) problem.peersAtEnds(LINE);
    return result(
        problem.digestWith(edit.edits()),
        text + "/" + names(view.peersAtEnds(LINE)),
        List.of(edit));
  }

  private static String names(List<Element> peers) {
    return String.join(",", peers.stream().map(peer -> peer.name().text()).toList());
  }

  private static Solution result(ByteBuffer digest, String text, List<DesignEdit> edits) {
    var chosen = text.getBytes(StandardCharsets.UTF_8);
    var bytes =
        ByteBuffer.allocate(digest.remaining() + chosen.length).put(digest).put(chosen).flip();
    return new Solution(ANSWER, bytes, "checked", List.of(), List.of(), edits);
  }
}
