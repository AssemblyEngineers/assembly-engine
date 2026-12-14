package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// Checks the binder's findings for values in declared record fields.
class RecordFieldBindingTest {
  @Test
  void rejectsAnIntegerInAnElementFieldAtTheInteger() {
    var rows =
        new Kinds.Declared(
            Kinds.Type.RECORDS,
            false,
            List.of(),
            List.of(
                new Kinds.Field("box", Kinds.Type.BOX, List.of()),
                new Kinds.Field("step", Kinds.Type.NUMBER, List.of()),
                new Kinds.Field("face", Kinds.Type.ELEMENT, true, List.of())),
            false);
    Kinds kinds =
        TestSites.declaredKinds(
            Map.of("fixture", Map.of("terrace", Map.of("rows", rows))), Map.of());

    Parsed site =
        parsed(
            "site.ae",
            """
            site test {
              language = 1
              dimension = "minecraft:overworld"
              bounds = { min = [0, 0, 0] max = [10, 10, 10] }
              uses = ["fixture"]
            }
            """);
    Parsed design =
        parsed(
            "design.ae",
            """
            terrace broken {
              rows = [
                {
                  box = { min = [0, 0, 0] max = [2, 3, 4] }
                  step = 4
                  face = 7
                }
              ]
            }
            """);

    List<Finding> findings =
        switch (Binder.bind(List.of(site, design), kinds, _ -> false, List.of())) {
          case Outcome.Refused<BoundSite> refused -> refused.findings();
          case Outcome.Done<BoundSite> _ -> List.of();
        };

    assertEquals(
        List.of(
            new Finding.Named(
                Code.VALUE, Cause.WRONG_TYPE, new Place.Position("design.ae", 6, 14), "face")),
        findings);
  }

  private static Parsed parsed(String path, String text) {
    return (Parsed)
        assertInstanceOf(
                Outcome.Done.class, SourceReader.read(path, text.getBytes(StandardCharsets.UTF_8)))
            .value();
  }
}
