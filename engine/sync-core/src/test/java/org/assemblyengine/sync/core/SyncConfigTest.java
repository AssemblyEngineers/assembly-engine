package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.ScratchBox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Pins that the mod refuses to start without a declared backup schedule or without a key, and what
/// it reads from its configuration.
class SyncConfigTest {
  private static SyncConfig.Result read(String text) throws IOException {
    return SyncConfig.read(new StringReader(text));
  }

  private static String reasonOfRefusal(String text) throws IOException {
    return assertInstanceOf(SyncConfig.Refused.class, read(text)).reason();
  }

  @Test
  void aConfigurationThatDeclaresEverythingLoads() throws IOException {
    String text =
        """
        key = s3cret
        port = 28742
        backup_schedule = daily at 04:00
        transaction_item_drops = true
        """;

    SyncConfig.Result result = read(text);

    var loaded = assertInstanceOf(SyncConfig.Loaded.class, result);
    assertEquals(
        new SyncConfig(
            "s3cret",
            28742,
            "daily at 04:00",
            true,
            org.assemblyengine.sync.protocol.ScratchBox.Absent.NONE),
        loaded.config());
  }

  @Test
  void thePortAndItemDropsDefaultToTheContractsAddressAndNoDrops() throws IOException {
    String text =
        """
        key=s3cret
        backup_schedule=nightly
        """;

    var loaded = assertInstanceOf(SyncConfig.Loaded.class, read(text));

    assertEquals(
        new SyncConfig(
            "s3cret",
            SyncConfig.DEFAULT_PORT,
            "nightly",
            false,
            org.assemblyengine.sync.protocol.ScratchBox.Absent.NONE),
        loaded.config());
  }

  @Test
  void aMissingBackupScheduleIsRefusedAndTheReasonNamesIt() throws IOException {
    String reason = reasonOfRefusal("key=s3cret\n");

    assertTrue(reason.contains("backup_schedule"), reason);
  }

  @Test
  void aBlankBackupScheduleIsRefused() throws IOException {
    String reason = reasonOfRefusal("key=s3cret\nbackup_schedule=   \n");

    assertTrue(reason.contains("backup_schedule"), reason);
  }

  @Test
  void aConfigurationWithNoSettingsAtAllIsRefused() throws IOException {
    assertInstanceOf(SyncConfig.Refused.class, read(""));
  }

  @Test
  void aMissingKeyIsRefused() throws IOException {
    String reason = reasonOfRefusal("backup_schedule=nightly\n");

    assertTrue(reason.contains("`key`"), reason);
  }

  @Test
  void aMisspelledSettingIsRefusedInsteadOfIgnored() throws IOException {
    String reason =
        reasonOfRefusal("key=s3cret\nbackup-schedule=nightly\nbackup_schedule=nightly\n");

    assertTrue(reason.contains("backup-schedule"), reason);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "port=abc",
        "port=-1",
        "port=65536",
        "transaction_item_drops=yes",
        "key=has space"
      })
  void aSettingThatDoesNotParseIsRefused(String setting) throws IOException {
    String text = "key=s3cret\nbackup_schedule=nightly\n" + setting + "\n";

    assertInstanceOf(SyncConfig.Refused.class, read(text));
  }

  /// The scratch box the info reports is the one the configuration names.
  @Test
  void aScratchBoxIsADimensionAndTheSixCoordinatesOfItsCorners() throws IOException {
    String text =
        """
        key=s3cret
        backup_schedule=nightly
        scratch_box=minecraft:overworld -30000 -64 -30000  -29001 319 -29001
        """;

    var loaded = assertInstanceOf(SyncConfig.Loaded.class, read(text));

    var box =
        new Box(
            "minecraft:overworld",
            new Position(-30000, -64, -30000),
            new Position(-29001, 319, -29001));
    assertEquals(box, loaded.config().scratchBox());
  }

  @Test
  void noScratchBoxSettingIsNoScratchBox() throws IOException {
    var loaded = assertInstanceOf(SyncConfig.Loaded.class, read("key=s\nbackup_schedule=n\n"));

    assertEquals(ScratchBox.Absent.NONE, loaded.config().scratchBox());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "minecraft:overworld 0 0 0 1 1",
        "minecraft:overworld 0 0 0 1 1 1 1",
        "minecraft:overworld 0 0 0 1 one 1",
        "Not:A:Dimension 0 0 0 1 1 1",
        "minecraft:overworld 2 0 0 1 1 1",
        ""
      })
  void aScratchBoxThatIsNotABoxOrIsInvertedIsRefusedAndTheReasonNamesIt(String value)
      throws IOException {
    String reason = reasonOfRefusal("key=s3cret\nbackup_schedule=nightly\nscratch_box=" + value);

    assertTrue(reason.contains("scratch_box"), reason);
  }

  @Test
  void aConfigurationValueCannotBeBuiltWithoutASchedule() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new SyncConfig(
                "s3cret", 0, " ", false, org.assemblyengine.sync.protocol.ScratchBox.Absent.NONE));
  }

  @Test
  void aConfigurationValueCannotBeBuiltWithAKeyThatHoldsWhitespace() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new SyncConfig(
                "two words",
                0,
                "nightly",
                false,
                org.assemblyengine.sync.protocol.ScratchBox.Absent.NONE));
  }
}
