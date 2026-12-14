package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Registry operations report all prevalidation findings in the same order.
class RegistryOperationTest {
  @TempDir Path site;

  @Test
  void readAndLoadReturnOrderedFindings() throws IOException {
    String digest = "0".repeat(64);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"example.z\":\"sha256:"
            + digest
            + "\",\"example.a\":\"sha256:"
            + digest
            + "\"},\"libraries\":{\"example.lib\":\"sha256:"
            + digest
            + "\"}}",
        StandardCharsets.UTF_8);

    List<Finding> expected =
        List.of(
            new Finding.Named(
                Code.LOCK_COMPONENT,
                Cause.MISSING,
                new Place.WholeFile(".ae/components/" + digest + ".jar"),
                "example.a"),
            new Finding.Named(
                Code.LOCK_COMPONENT,
                Cause.MISSING,
                new Place.WholeFile(".ae/components/" + digest + ".jar"),
                "example.z"),
            new Finding.Named(
                Code.LOCK_LIBRARY,
                Cause.MISSING,
                new Place.WholeFile(".ae/libraries/" + digest),
                "example.lib"));

    assertEquals(expected, ((Outcome.Refused<Families>) ComponentRegistry.read(site)).findings());
    assertEquals(expected, ((Outcome.Refused<Loaded>) ComponentRegistry.load(site)).findings());
  }
}
