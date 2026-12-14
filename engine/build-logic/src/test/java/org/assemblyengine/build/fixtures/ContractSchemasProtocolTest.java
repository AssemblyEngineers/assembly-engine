package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import org.assemblyengine.build.findings.Finding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The protocol read preserves existing findings and reports missing and malformed inputs.
class ContractSchemasProtocolTest {
  @TempDir Path repository;

  @Test
  void missingMalformedAndValidProtocol() throws Exception {
    var prior = new Finding("prior", 1, "earlier finding");
    var findings = new ArrayList<Finding>();
    findings.add(prior);

    var missing = ContractSchemas.protocol(repository);
    findings.addAll(missing.findings());
    assertTrue(missing.protocol().isEmpty());
    assertEquals(prior, findings.get(0));
    assertEquals(
        new Finding(SyncProtocolFixtures.CONTRACT, 0, "the sync protocol contract is missing"),
        findings.get(1));

    Path file = repository.resolve(SyncProtocolFixtures.CONTRACT);
    Files.createDirectories(file.getParent());
    Files.writeString(file, "broken: [\n");
    var malformed = ContractSchemas.protocol(repository);
    findings.addAll(malformed.findings());
    assertTrue(malformed.protocol().isEmpty());
    assertEquals(3, findings.size());
    assertTrue(findings.get(2).message().startsWith("is not YAML:"));

    Files.writeString(file, "name: protocol\n");
    var protocol = ContractSchemas.protocol(repository);
    findings.addAll(protocol.findings());
    assertEquals("protocol", protocol.protocol().orElseThrow().path("name").stringValue());
    assertEquals(3, findings.size());
  }
}
