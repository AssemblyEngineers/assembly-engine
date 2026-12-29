package fixture.toolpeers.authoring;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.OverlayColumn;
import org.assemblyengine.authoring.api.OverlayStyle;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.SequenceGesture;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.SequencePreview;
import org.assemblyengine.authoring.api.SequencePreviewSession;
import org.assemblyengine.authoring.api.SequencePreviewTool;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.authoring.api.ToolView;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Draws the separation from the captured line. The fixture's proposal also distinguishes equal
/// vertices by choosing the line height for automatic points and keeping explicit heights.
public final class SequenceDrawing implements Authoring, SequencePreviewTool {
  private static final Name PATH = new Name("path");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.tool(
        new ToolDeclaration(
            new Name("draw"),
            List.of(new Name("stroke")),
            List.of(),
            this,
            List.of(),
            List.of(),
            Optional.of(new SequenceGesture(3, 4, true))));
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
    return new Draft(view);
  }

  @Override
  public Session scratch(Name kind, Name element, ToolView view) {
    return new Draft(view);
  }

  /// Keeps the opening capture and the proposal from the last accepted placement.
  private static final class Draft implements SequencePreviewSession {
    private final ToolView view;
    private int peerLookups;
    private int settingLookups;
    private State state = new State(List.of(), new Proposal(List.of()));

    Draft(ToolView view) {
      this.view = view;
    }

    @Override
    public State state() {
      return state;
    }

    @Override
    public SequencePreview preview(SequenceInput input, List<Integer> explicitHeights) {
      if (System.getProperty("assembly.sequence.timing") == null) {
        return draw(input, explicitHeights);
      }
      long start = System.nanoTime();
      var drawing = draw(input, explicitHeights);
      long elapsed = System.nanoTime() - start;
      System.setProperty(
          "assembly.sequence.callback", elapsed + "," + peerLookups + "," + settingLookups);
      return drawing;
    }

    /// Draws the gap between the draft and the captured line, including deliberately bad answers.
    private SequencePreview draw(SequenceInput input, List<Integer> explicitHeights) {
      var point = input.points().getLast();
      if (point.x() == 0) throw new ToolInputRefused("Choose a point inside the span.");
      if (point.x() == 1) return null;
      if (point.x() == 2) throw new IllegalStateException("failed to draw");
      if (point.x() == 3) return new SequencePreview(List.of(), Optional.of("bad\ntext"));
      if (point.x() == 4) return new SequencePreview(List.of(), Optional.empty());
      long line = lineHeight(point);
      settingLookups++;
      long clearance =
          view.setting(new Name("style"), new Name("rise")).orElseThrow().integerOrDefault();
      long gap = Math.abs(line - point.y());
      String relation = gap == 0 ? "join" : gap < clearance ? "conflict" : "clear";
      var style = relation.equals("conflict") ? OverlayStyle.WARNING : OverlayStyle.GUIDE;
      var mark =
          new OverlayColumn(
              point.x(), point.z(), Math.min(line, point.y()), Math.max(line, point.y()), style);
      String text =
          relation + " at " + point.y() + ", gap " + gap + ", explicit " + explicitHeights;
      return new SequencePreview(List.of(mark), Optional.of(text));
    }

    private long lineHeight(Position point) {
      var peers = view.peers().orElseThrow();
      var kind = new Name("line");
      peerLookups++;
      var lines =
          "near"
                  .equals(
                      System.getProperty(
                          "assembly.sequence.timing", System.getenv("AE_SEQUENCE_TIMING")))
              ? peers.peersNear(kind, List.of(new Box(point, point)))
              : peers.peers(kind);
      return lines.getFirst().positions(PATH).getFirst().y();
    }

    @Override
    public State gesture(SequenceInput input, List<Integer> explicitHeights) {
      if (input.points().getFirst().x() == 0)
        throw new ToolInputRefused("Choose a different start.");
      long line = lineHeight(input.points().getFirst());
      var points = input.points();
      String path =
          java.util.stream.IntStream.range(0, points.size())
              .mapToObj(index ->
                  coordinates(
                      points.get(index),
                      explicitHeights.contains(index) ? points.get(index).y() : line))
              .collect(Collectors.joining(",", "[", "]"));
      state = new State(List.of(), new Proposal(List.of(new Edit(PATH, path))));
      return state;
    }

    private static String coordinates(Position point, long y) {
      return "[" + point.x() + "," + y + "," + point.z() + "]";
    }

    @Override
    public State move(Name handle, int index, Point to) {
      throw new AssertionError("no handles");
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      throw new AssertionError("no handles");
    }

    @Override
    public State remove(Name handle, int index) {
      throw new AssertionError("no handles");
    }

    @Override
    public Proposal commit() {
      return state.proposal();
    }

    @Override
    public void cancel() {}
  }
}
