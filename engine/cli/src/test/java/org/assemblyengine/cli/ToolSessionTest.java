package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.ElementValues;
import org.assemblyengine.authoring.Sessions;
import org.assemblyengine.authoring.SiteSettings;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.Delivery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Dispatches calls to an independently loaded authoring part from its generated jar.
class ToolSessionTest {
  @TempDir Path site;

  @Test
  void dispatchesCapturedValuesConstrainedMovesCommitAndScratchCancel() throws Exception {
    var installed = WorkerListFixtures.install(site);
    var load =
        new Delivery.Load(
            Map.of("fixture.earthworks", installed.get("fixture.earthworks")),
            List.of("fixture.earthworks"),
            java.util.List.of());
    var catalog = new WorkerLists(site).catalog(load).orElseThrow();
    var tool = catalog.tool("fixture.earthworks", new Name("zeta")).orElseThrow();
    var session = new ToolSession(catalog, tool);
    var element =
        new ElementValues(
                "fixture.earthworks",
                new Name("bank1"),
                List.of(
                    new Member(
                        new Name("width"),
                        Member.Type.INTEGER,
                        Member.Presence.REQUIRED,
                        List.of(),
                        List.of())),
                Map.of("width", new JsonInteger(41)),
                ByteBuffer.allocate(32),
                Map.of(),
                Map.of(),
                EditorResult.Presentation.EMPTY)
            .element(new SiteSettings(List.of(), Map.of()));

    var opened = assertInstanceOf(Sessions.Answer.Stated.class, session.begin(element));
    assertEquals(new Point(41, 17, 39), opened.state().handles().getFirst().position());
    var moved =
        assertInstanceOf(
            Sessions.Answer.Stated.class,
            session.move(new Name("height"), 0, new Point(370, 88, 610)).orElseThrow());
    assertEquals(new Point(250, 17, 500), moved.state().handles().getFirst().position());
    var committed = assertInstanceOf(Sessions.Answer.Committed.class, session.commit());
    assertEquals("250", committed.proposal().edits().getFirst().text());
    assertInstanceOf(Sessions.Answer.Refused.class, session.commit());
    var scratch =
        assertInstanceOf(
            Sessions.Answer.Stated.class, session.scratch(new Name("bank"), new Name("bank2")));
    assertEquals(new Point(100, 17, 39), scratch.state().handles().getFirst().position());
    assertInstanceOf(Sessions.Answer.Cancelled.class, session.cancel());
    assertInstanceOf(Sessions.Answer.Refused.class, session.cancel());
  }
}
