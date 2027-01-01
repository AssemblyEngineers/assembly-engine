package fixture.music;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Pick;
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
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// Records the names and values handed to the selection callback in submission order.
public final class Tools implements Authoring, SequencePreviewTool {
  @Override
  public void register(AuthoringRegistry registry) {
    var tunable = new Aspect.Id("fixture.music", new Name("tunable"));
    var silent = new Aspect.Id("fixture.music", new Name("silent"));
    var picks =
        List.of(
            new Pick(new Name("sources"), List.of(), 1, 2, tunable),
            new Pick(
                new Name("mixed"),
                List.of(new Name("drum"), new Name("missing"), new Name("bell")),
                0,
                2,
                tunable),
            new Pick(new Name("silent"), List.of(), 1, 1, silent));
    registry.tool(
        new ToolDeclaration(
            new Name("mix"),
            List.of(new Name("drum")),
            List.of(),
            this,
            picks,
            List.of(),
            Optional.of(new SequenceGesture(1, 2, false))));
  }

  @Override
  public Session begin(Element element) {
    return new Mixing();
  }

  @Override
  public Session scratch(Name kind, Name element) {
    return new Mixing();
  }

  /// Only a successful selection should reach this callback.
  public static final class Mixing implements SequencePreviewSession {
    private final Proposal proposal = new Proposal(List.of());
    private String sources = "";

    @Override
    public SequencePreview preview(SequenceInput input, List<Integer> explicitHeights) {
      return new SequencePreview(List.of(), Optional.of("Sources " + sources));
    }

    @Override
    public State gesture(SequenceInput input, List<Integer> explicitHeights) {
      return state();
    }

    @Override
    public State state() {
      return new State(List.of(), proposal);
    }

    @Override
    public State pickElements(Name pick, List<Element> elements) {
      var values =
          elements.stream()
              .map(element -> element.name().text() + "=" + element.integer(new Name("pitch")))
              .collect(Collectors.joining(","));
      System.setProperty("assembly.music.selection", pick.text() + ":" + values);
      if (pick.text().equals("sources")) sources = values;
      return state();
    }

    @Override
    public State move(Name handle, int index, Point to) {
      throw new AssertionError();
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      throw new AssertionError();
    }

    @Override
    public State remove(Name handle, int index) {
      throw new AssertionError();
    }

    @Override
    public Proposal commit() {
      return proposal;
    }

    @Override
    public void cancel() {}
  }
}
