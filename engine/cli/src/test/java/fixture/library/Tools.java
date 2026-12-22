package fixture.library;

import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// A tool whose proposal names a file of a locked library.
public final class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.tool(
        new ToolDeclaration(
            new Name("name_file"), List.of(new Name("route")), List.of(), new Naming()));
  }

  /// Opens the session that proposes the library's file.
  public static final class Naming implements Tool {
    @Override
    public Session begin(Element element) {
      return new Named();
    }

    @Override
    public Session scratch(Name kind, Name element) {
      return new Named();
    }
  }

  /// Proposes the same file whatever it is told.
  public static final class Named implements Session {
    @Override
    public State state() {
      return new State(
          List.of(),
          new Proposal(List.of(new Edit(new Name("file"), "\"fixture.halls:beams.txt\""))));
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
      return state().proposal();
    }

    @Override
    public void cancel() {}
  }
}
