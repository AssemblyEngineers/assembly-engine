package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.junit.jupiter.api.Test;

/// A fixture component declares a recursive word alongside its ordinary records member.
class NestedBlockRegistrationTest {
  private static final Name SEQUENCE = new Name("sequence");
  private static final Name PULSE = new Name("pulse");
  private static final Name STEPS = new Name("steps");
  private static final Name KEY = new Name("key");
  private static final Name PARENT = new Name("parent");
  private static final Name SCOPE = new Name("tempo");
  private static final NestedBlock BLOCK =
      new NestedBlock(SEQUENCE, STEPS, PULSE, KEY, true, Map.of(PULSE, PARENT));
  private static final ElementKind KIND =
      ElementKind.dataOnly(
          SEQUENCE,
          List.of(
              Member.records(
                  STEPS,
                  Member.definesName(KEY, SCOPE),
                  Member.optional(Member.refersToName(PARENT, SCOPE)),
                  Member.required(new Name("beats"), Member.Type.INTEGER))));

  @Test
  void resolvesTheDeclarationAfterTheComponentRegistersItsKind() {
    Component fixture =
        registry -> {
          registry.nestedBlock(BLOCK);
          registry.elementKind(KIND);
        };
    var recorder = new Recorder("pulses");
    fixture.register(recorder);
    recorder.close();
    assertTrue(recorder.refused().isEmpty(), recorder.refused().toString());
    assertThrows(IllegalStateException.class, () -> recorder.nestedBlock(BLOCK));
    var accepted = recorder.accepted().get("sequence");
    var registration =
        new Registration(
            "sequence",
            "example.pulses",
            accepted.members(),
            accepted.features(),
            accepted.reads(),
            accepted.lowers(),
            new TreeMap<>(),
            accepted.presentation(),
            accepted.place(),
            accepted.referencePlace(),
            recorder.nestedBlocks("sequence"));
    var loaded =
        new Loaded(
            List.of(registration),
            List.of("example.pulses"),
            List.of(),
            Conditions.NONE,
            List.of(),
            List.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of());
    assertEquals(List.of(BLOCK), loaded.kinds().nestedBlocks("example.pulses", "sequence"));
    assertEquals(KIND.members(), registration.members());
  }

  @Test
  void rejectsMissingTargetsAndIncompatibleFields() {
    Name absent = new Name("absent");
    for (var declaration :
        List.of(
            new NestedBlock(absent, STEPS, PULSE, KEY, true, Map.of()),
            new NestedBlock(SEQUENCE, absent, PULSE, KEY, true, Map.of()),
            new NestedBlock(SEQUENCE, STEPS, PULSE, absent, true, Map.of()),
            new NestedBlock(SEQUENCE, STEPS, PULSE, PARENT, true, Map.of()),
            new NestedBlock(SEQUENCE, STEPS, PULSE, KEY, true, Map.of(absent, PARENT)),
            new NestedBlock(SEQUENCE, STEPS, PULSE, KEY, true, Map.of(PULSE, KEY)),
            new NestedBlock(SEQUENCE, STEPS, PULSE, KEY, true, Map.of(PULSE, absent)))) {
      var recorder = new Recorder("pulses");
      recorder.elementKind(KIND);
      recorder.nestedBlock(declaration);
      recorder.close();
      assertEquals(Code.REGISTRATION, recorder.refused().getFirst().code());
    }
  }

  @Test
  void rejectsARepeatedWordWithinOneKind() {
    var recorder = new Recorder("pulses");
    recorder.elementKind(KIND);
    recorder.nestedBlock(BLOCK);
    recorder.nestedBlock(BLOCK);
    recorder.close();
    assertEquals(Code.REGISTRATION, recorder.refused().getFirst().code());
  }
}
