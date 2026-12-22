package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.solve.FormLowering;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Mask;
import org.junit.jupiter.api.Test;

/// Pins that the lowering a solver gets from a captured site holds what its block packs declare,
/// and that the fingerprint a solve records follows each declaration lowering reads.
class CapturedLoweringTest {
  private static final Path SITE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "lowering", "base", "site");
  private static final EditorInputs REGISTRY =
      new EditorInputs(Optional.empty(), Optional.of(new DigestPrefix("9e134178")));
  private static final String COMPONENT = "fixture.stores";
  private static final String KIND = "store";
  private static final String CHEST = "minecraft:chest";
  private static final String OTHER = "minecraft:oak_log";

  // {label: "", lines: 2}
  private static final String PAYLOAD = "CgAACAAFbGFiZWwAAAMABWxpbmVzAAAAAgA=";
  // {label: "", lines: 3}
  private static final String OTHER_PAYLOAD = "CgAACAAFbGFiZWwAAAMABWxpbmVzAAAAAwA=";

  private static final List<List<String>> LABEL = List.of(List.of("label"));
  private static final Role BODY =
      new Role(new RoleName("stores:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(3, 3, 3));

  @Test
  void aSolversLoweringTakesThePayloadsAndDesignSetsOfTheCapturedPacks() throws Exception {
    assertEquals(List.of(Cause.BLOCK_ENTITY), refusal(lowering()));
    assertEquals(
        List.of(Cause.UNDECLARED_FIELD), refusal(lowering(family(CHEST, PAYLOAD, List.of()))));
    assertInstanceOf(
        FormLowering.Result.Laid.class, labeled(lowering(family(CHEST, PAYLOAD, LABEL))));
  }

  @Test
  void theFingerprintOfABlockFollowsItsOwnPackDeclarationAlone() throws Exception {
    Set<Fingerprint> prints =
        Stream.of(
                fingerprint(),
                fingerprint(family(CHEST, PAYLOAD, List.of())),
                fingerprint(family(CHEST, OTHER_PAYLOAD, List.of())),
                fingerprint(family(CHEST, PAYLOAD, LABEL)),
                fingerprint(family(CHEST, PAYLOAD, List.of(List.of("lines")))))
            .collect(Collectors.toSet());
    assertEquals(5, prints.size());
    assertEquals(fingerprint(), fingerprint(family(OTHER, PAYLOAD, LABEL)));
  }

  private static Fingerprint fingerprint(Family... families) throws Exception {
    return lowering(families).fingerprint(CHEST).orElseThrow();
  }

  private static List<Cause> refusal(FormLowering lowering) {
    return assertInstanceOf(FormLowering.Result.Refused.class, labeled(lowering)).causes();
  }

  /// A chest whose part sets the label of its payload.
  private static FormLowering.Result labeled(FormLowering lowering) {
    var part =
        Part.withPayload(BODY, "a", new BlockState(CHEST, Map.of()), "{\"label\":\"goods\"}");
    return lowering.lower(
        COMPONENT, KIND, BOUNDS, List.of(new Form.Cells(Map.of(new Position(1, 1, 1), part))));
  }

  private static FormLowering lowering(Family... families) throws Exception {
    var selection = StoredInputs.select(new SnapshotStore(SITE), REGISTRY);
    return CapturedPhysics.planningWorld(selection, loaded(List.of(families)))
        .formLowering()
        .orElseThrow();
  }

  private static Family family(String block, String payload, List<List<String>> designSet) {
    return new Family(
        block,
        new Family.Origin("fixture:pack", "pack.jar"),
        new Family.Declared("{}", "sha256:" + "0".repeat(64)),
        new Family.Writes(
            Optional.of(payload), new Mask(List.of(), List.of(), List.of()), List.of(), designSet),
        new Family.Behavior(new TreeMap<>(), Optional.empty(), Optional.empty(), false));
  }

  private static Loaded loaded(List<Family> families) {
    var roles = new TreeMap<String, Role>(Map.of(BODY.name().text(), BODY));
    var kind =
        new Registration(
            KIND,
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of()),
            roles);
    return new Loaded(
        List.of(kind),
        List.of(COMPONENT),
        families,
        Conditions.NONE,
        List.of(),
        List.of(),
        Map.of(),
        Map.of(),
        Map.of(),
        Optional.empty(),
        Map.of());
  }
}
