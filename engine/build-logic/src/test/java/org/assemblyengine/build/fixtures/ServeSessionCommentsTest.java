package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;
import org.junit.jupiter.api.Test;

class ServeSessionCommentsTest {
  @Test
  void nestedCommentsStayInSourceOrder() throws IOException {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var language = LspFixtures.language(repository);
    String text =
        "deck crossing {\n  piers = [\n    # first\n    {\n      # second\n      at = 4\n      height = 2\n      style = \"plain\"\n    }\n    # third\n  ]\n}\n";
    Language.Reading reading = language.read("decks.ae", text.getBytes(StandardCharsets.UTF_8));

    assertEquals(List.of(), reading.findings());
    Ebnf.Symbol block = ShapeSyntax.blocks(reading.source().tree().orElseThrow()).getFirst();
    Ebnf.Symbol member = ShapeSyntax.members(block.first("record")).getFirst();
    assertEquals(
        "# first\n# second\n# third\n",
        ServeSession.nestedComments(reading.source().text(), ShapeSyntax.value(member)));
  }
}
