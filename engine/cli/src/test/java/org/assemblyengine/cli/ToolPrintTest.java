package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;

/// Proposals pass through the engine's declaration-aware canonical printer.
class ToolPrintTest {
  @Test
  void printsExistingAndScratchProposalsAndRefusesUnknownMembers() {
    var engine = new Engine(Path.of("."));
    var kind =
        new EditorResult.Kind(
            "component",
            "block",
            Map.of("width", "NUMBER"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var proposal = new Proposal(List.of(new Edit(new Name("width"), "3/4")));
    byte[] source = "block first { width = 1 }\n".getBytes(StandardCharsets.UTF_8);
    var existing = new ToolPrint.Target.Existing(new Place.Position("a.ae", 1, 1));
    var changed =
        assertInstanceOf(
            MemberEdit.Edited.class,
            ToolPrint.proposal(
                engine, "a.ae", source, existing, kind, proposal, List.of(), Map.of(), Map.of()));
    assertEquals("block first {\n  width = 3/4\n}", changed.block());
    var scratch = new ToolPrint.Target.Scratch("block", "next");
    var inserted =
        assertInstanceOf(
            MemberEdit.Edited.class,
            ToolPrint.proposal(
                engine, "a.ae", source, scratch, kind, proposal, List.of(), Map.of(), Map.of()));
    assertEquals("\nblock next {\n  width = 3/4\n}\n", inserted.block());
    var bad = new Proposal(List.of(new Edit(new Name("missing"), "1")));
    assertInstanceOf(
        MemberEdit.UnknownMember.class,
        ToolPrint.proposal(
            engine, "a.ae", source, existing, kind, bad, List.of(), Map.of(), Map.of()));
  }
}
