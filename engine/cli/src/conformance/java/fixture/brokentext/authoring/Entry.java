package fixture.brokentext.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A solver of `answer` elements that hands over, one way for each `mode`, a text that holds half
/// of a surrogate pair, and two tools of `post` elements, one of whose proposals holds one.
public final class Entry implements Authoring {
  private static final String HALF = "\uD83D";
  private static final Name MODE = new Name("mode");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(new Name("answer"), List.of(new Name("answer")), new Answers()));
    List<Name> posts = List.of(new Name("post"));
    // The comment is no part of the value, so only the half itself can refuse the first proposal.
    registry.tool(
        new ToolDeclaration(
            new Name("noted"), posts, List.of(), new Proposes("0 # " + HALF + "\n")));
    registry.tool(new ToolDeclaration(new Name("whole"), posts, List.of(), new Proposes("0")));
  }

  /// Ends the job as the element's `mode` says.
  private static final class Answers implements Solver {
    @Override
    public Outcome solve(Problem problem, Job job) {
      Element element = problem.element();
      var box = new Box(new Position(0, 65, 0), new Position(0, 65, 0));
      var stops = List.of(new Stop("stopped " + HALF, box));
      return switch ((int) element.integer(MODE)) {
        case 1 -> answer("summed " + HALF, List.of(), List.of());
        case 2 -> answer("summed", stops, List.of());
        case 3 -> new Stopped("summed " + HALF, List.of());
        case 4 -> throw new IllegalStateException("broke " + HALF);
        case 5 ->
            answer(
                "summed",
                List.of(),
                List.of(new DesignEdit.Members(List.of(new Edit(MODE, "0 # " + HALF + "\n")))));
        default -> answer("summed \uD83D\uDE00", List.of(), List.of());
      };
    }

    private static Solution answer(String summary, List<Stop> stops, List<DesignEdit> edits) {
      return new Solution(
          new Name("answer"), ByteBuffer.wrap(new byte[] {1}), summary, stops, List.of(), edits);
    }
  }

  /// A tool that is its own session and proposes one value of `mode`.
  private record Proposes(String mode) implements Tool, Session {
    @Override
    public Session begin(Element element) {
      return this;
    }

    @Override
    public Session scratch(Name kind, Name element) {
      return this;
    }

    @Override
    public State state() {
      return new State(List.of(), commit());
    }

    @Override
    public State move(Name handle, int index, Point to) {
      return state();
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      return state();
    }

    @Override
    public State remove(Name handle, int index) {
      return state();
    }

    @Override
    public Proposal commit() {
      return new Proposal(List.of(new Edit(MODE, mode)));
    }

    @Override
    public void cancel() {}
  }
}
