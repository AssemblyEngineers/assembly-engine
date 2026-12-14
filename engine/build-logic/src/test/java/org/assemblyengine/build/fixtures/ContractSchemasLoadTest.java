package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import org.assemblyengine.build.findings.Finding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Schema loading preserves prior findings and retains a usable schema with unknown keywords.
class ContractSchemasLoadTest {
  @TempDir Path repository;

  @Test
  void readsSchemasAndPreservesOrderedFindings() throws Exception {
    var findings = new ArrayList<Finding>();
    findings.add(new Finding("prior", 1, "earlier"));
    var missing = ContractSchemas.load(repository, "test.json");
    findings.addAll(missing.findings());
    assertTrue(missing.loaded().isEmpty());
    assertEquals("the schema is missing", findings.get(1).message());

    Path file = repository.resolve(ContractSchemas.path("test.json"));
    Files.createDirectories(file.getParent());
    Files.writeString(file, "{");
    var malformed = ContractSchemas.load(repository, "test.json");
    findings.addAll(malformed.findings());
    assertTrue(malformed.loaded().isEmpty());
    assertTrue(findings.get(2).message().startsWith("is not JSON"));

    Files.writeString(
        file, "{\"$schema\":\"wrong\",\"$ref\":\"#/$defs/missing\",\"required\":\"bad\"}");
    var invalid = ContractSchemas.load(repository, "test.json");
    findings.addAll(invalid.findings());
    assertTrue(invalid.loaded().isEmpty());
    assertTrue(findings.get(3).message().startsWith("`$schema` must be"));
    assertTrue(findings.get(4).message().startsWith("the reference"));
    assertTrue(findings.get(5).message().startsWith("is not a JSON Schema"));

    Files.writeString(
        file, "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"minimun\":1}");
    var unknown = ContractSchemas.load(repository, "test.json");
    findings.addAll(unknown.findings());
    assertTrue(unknown.loaded().isPresent());
    assertTrue(findings.get(6).message().startsWith("uses `minimun`"));

    Files.writeString(
        file, "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"string\"}");
    var valid = ContractSchemas.load(repository, "test.json");
    findings.addAll(valid.findings());
    assertTrue(valid.loaded().isPresent());
    assertEquals(7, findings.size());
  }
}
