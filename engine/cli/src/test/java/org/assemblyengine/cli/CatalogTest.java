package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.junit.jupiter.api.Test;

/// Pins the catalog the tool carries: it is the contract's file byte for byte, it holds every code
/// the engine raises, and it answers an entry's members as the file gives them.
class CatalogTest {
  private static final Path CONTRACT = Path.of("..", "..", "contracts", "findings.json");

  @Test
  void theToolCarriesTheContractsCatalogByteForByte() throws IOException {
    try (InputStream carried = Catalog.class.getResourceAsStream("findings.json")) {
      assertNotNull(carried);
      assertArrayEquals(Files.readAllBytes(CONTRACT), carried.readAllBytes());
    }
  }

  @Test
  void anEntryHasTheMembersTheFileGives() {
    Optional<Catalog.Entry> entry = Catalog.find("AE8002");

    assertTrue(entry.isPresent());
    assertEquals("AE8002", entry.get().code());
    assertEquals("environment.unknown_server", entry.get().name());
    assertEquals("kernel", entry.get().owner());
    assertEquals("error", entry.get().severity());
    assertFalse(entry.get().downgradable());
    assertEquals(List.of("site_not_listed", "unknown"), entry.get().causes());
    assertEquals("The server {name} cannot be used: {cause}.", entry.get().message());
    assertTrue(entry.get().remedy().startsWith("Name a server that servers.json lists"));
    assertTrue(entry.get().explanation().startsWith("A command that reaches a server"));
    assertEquals(
        "ae fetch registry --servers ../servers.json --server mian\n", entry.get().example());
  }

  @Test
  void aDowngradableEntrySaysSo() {
    assertTrue(Catalog.find("AE4170").orElseThrow().downgradable());
  }

  @Test
  void causesKeepTheOrderOfTheFile() {
    assertEquals(
        List.of("missing", "no_site_block", "several_site_blocks"),
        Catalog.find("AE2001").orElseThrow().causes());
  }

  @Test
  void aCodeOfTheFormTheCatalogHasNoEntryForIsEmpty() {
    assertEquals(Optional.empty(), Catalog.find("AE8099"));
  }

  @Test
  void aCatalogTheToolDoesNotCarryIsAnEngineFault() {
    EngineFault fault = assertThrows(EngineFault.class, () -> Catalog.carried("absent.json"));

    assertEquals("catalog-is-carried", fault.invariant());
  }

  @Test
  void aCatalogThatIsNotAnObjectOfJsonIsAnEngineFault() {
    assertFault("catalog-is-json", "{\"AE8002\": ", "AE8002");
    assertFault("catalog-is-an-object", "[]", "AE8002");
  }

  @Test
  void anEntryThatIsNotAnObjectIsAnEngineFault() {
    assertFault("catalog-entry-is-an-object", "{\"AE8002\": \"text\"}", "AE8002");
  }

  @Test
  void anEntryWithoutAMemberTheSchemaRequiresIsAnEngineFault() {
    String full = entry("\"downgradable\": false");

    assertTrue(Catalog.find("AE8002", full.getBytes(StandardCharsets.UTF_8)).isPresent());
    assertFault("catalog-entry-has-members", entry(""), "AE8002");
    assertFault("catalog-entry-has-members", entry("\"downgradable\": \"no\""), "AE8002");
    assertFault(
        "catalog-entry-has-members",
        entry("\"downgradable\": false").replace("\"name\": \"n\", ", ""),
        "AE8002");
    assertFault(
        "catalog-entry-has-members",
        entry("\"downgradable\": false").replace("\"causes\": [\"c\"], ", ""),
        "AE8002");
    assertFault(
        "catalog-entry-has-members",
        entry("\"downgradable\": false").replace("[\"c\"]", "[1]"),
        "AE8002");
  }

  @Test
  void aCodeAbsentFromAWellFormedCatalogIsEmpty() {
    assertEquals(
        Optional.empty(),
        Catalog.find("AE8099", entry("\"downgradable\": false").getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void everyCodeTheEngineRaisesHasAnEntryThatAgreesWithIt() {
    for (Code code : Code.values()) {
      Catalog.Entry entry = Catalog.find(code.text()).orElseThrow();

      assertEquals(code.template(), entry.message(), code.text());
      assertEquals(code.downgradable(), entry.downgradable(), code.text());
    }
  }

  private static String entry(String downgradable) {
    String flag = downgradable.isEmpty() ? "" : downgradable + ", ";
    return "{\"AE8002\": {\"name\": \"n\", \"owner\": \"o\", \"severity\": \"s\", "
        + flag
        + "\"causes\": [\"c\"], \"message\": \"m\", \"remedy\": \"r\", \"explanation\": \"x\", \"example\": \"e\"}}";
  }

  private static void assertFault(String invariant, String catalog, String code) {
    EngineFault fault =
        assertThrows(
            EngineFault.class, () -> Catalog.find(code, catalog.getBytes(StandardCharsets.UTF_8)));

    assertEquals(invariant, fault.invariant(), catalog);
  }
}
