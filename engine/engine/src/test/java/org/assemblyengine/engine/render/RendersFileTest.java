package org.assemblyengine.engine.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.command.RenderCamera;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.render.raster.Frame;
import org.assemblyengine.engine.render.raster.Scene;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;

/// Pins the first refusal a broken `renders.json` gets, which names the first member the reader
/// finds wrong: each pair of the checks the reader makes on an entry is tried together, so a change
/// to the order the members are read in changes a reason.
class RendersFileTest {
  private static final String ASSETS =
      "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
  private static final String IMAGE =
      "sha256:fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";
  private static final String PLAN = "p-0123456789abcdef";

  // A rendered entry whose members are each wrong in one way that `RENDERED_DEFECTS` can give it.
  private static final String RENDERED =
      "{\"assets\":\""
          + ASSETS
          + "\",\"fallbacks\":3,"
          + "\"frame\":{\"max\":[1,2,3],\"min\":[4,5,6]},\"image\":\"after\","
          + "\"plan_fallbacks\":4,\"sha256\":\""
          + IMAGE
          + "\",\"unknown\":5,\"unknown_margin\":6,\"view\":\"top\"}";

  private static final String FAILED =
      "{\"failed\":{\"cause\":\"no_cells\",\"code\":\"AE7001\",\"column\":2,\"line\":1,"
          + "\"message\":\"m\",\"name\":\"n\",\"path\":\"p.ae\"},\"image\":\"after\","
          + "\"view\":\"top\"}";

  /// One way to break an entry, with the reason the reader refuses it with.
  private record Defect(String name, UnaryOperator<String> apply, String reason) {}

  // In the order the reader reads a rendered entry's members: the entry's own, the frame's own,
  // the four counts, the view, the image, the assets, the frame's corners and the image's
  // fingerprint.
  private static final List<Defect> RENDERED_DEFECTS =
      List.of(
          new Defect(
              "entry",
              json -> json.replace("{\"assets\"", "{\"a0\":1,\"assets\""),
              "/images/0/a0 is not a member of its object"),
          new Defect(
              "frame",
              json -> json.replace("\"frame\":{", "\"frame\":{\"a0\":1,"),
              "/images/0/frame/a0 is not a member of its object"),
          new Defect(
              "unknown",
              json -> json.replace("\"unknown\":5", "\"unknown\":-1"),
              "/images/0/unknown must be from 0 to 9223372036854775807"),
          new Defect(
              "unknown_margin",
              json -> json.replace("\"unknown_margin\":6", "\"unknown_margin\":-1"),
              "/images/0/unknown_margin must be from 0 to 9223372036854775807"),
          new Defect(
              "fallbacks",
              json -> json.replace("\"fallbacks\":3", "\"fallbacks\":-1"),
              "/images/0/fallbacks must be from 0 to 9223372036854775807"),
          new Defect(
              "plan_fallbacks",
              json -> json.replace("\"plan_fallbacks\":4", "\"plan_fallbacks\":-1"),
              "/images/0/plan_fallbacks must be from 0 to 9223372036854775807"),
          new Defect(
              "view",
              json -> json.replace("\"view\":\"top\"", "\"view\":\"Top\""),
              "/images/0/view must be a name"),
          new Defect(
              "image",
              json -> json.replace("\"image\":\"after\"", "\"image\":\"later\""),
              "/images/0/image must be after, before or change"),
          new Defect(
              "assets",
              json -> json.replace(ASSETS, "sha256:xyz"),
              "/images/0/assets must be a fingerprint"),
          new Defect(
              "min",
              json -> json.replace("\"min\":[4,5,6]", "\"min\":[4,5]"),
              "/images/0/frame/min must be a position of three integers"),
          new Defect(
              "max",
              json -> json.replace("\"max\":[1,2,3]", "\"max\":[1,2,\"3\"]"),
              "/images/0/frame/max/2 must be an integer"),
          new Defect(
              "sha256",
              json -> json.replace(IMAGE, "sha256:xyz"),
              "/images/0/sha256 must be a fingerprint"));

  // In the order the reader reads a failed entry's members that no other defect depends on: the
  // entry's own, the finding's own, its cause, code, message, name, path, and then the entry's view
  // and image. The finding's position members are pinned by their own tests below.
  private static final List<Defect> FAILED_DEFECTS =
      List.of(
          new Defect(
              "entry",
              json -> json.replace("{\"failed\"", "{\"a0\":1,\"failed\""),
              "/images/0/a0 is not a member of its object"),
          new Defect(
              "finding",
              json -> json.replace("\"failed\":{", "\"failed\":{\"a0\":1,"),
              "/images/0/failed/a0 is not a member of its object"),
          new Defect(
              "cause",
              json -> json.replace("\"cause\":\"no_cells\"", "\"cause\":\"No\""),
              "/images/0/failed/cause must be a cause kind"),
          new Defect(
              "code",
              json -> json.replace("\"code\":\"AE7001\"", "\"code\":\"AE9001\""),
              "/images/0/failed/code must be a finding code"),
          new Defect(
              "message",
              json -> json.replace("\"message\":\"m\"", "\"message\":\"\""),
              "/images/0/failed/message must not be empty"),
          new Defect(
              "name",
              json -> json.replace("\"name\":\"n\"", "\"name\":\"\""),
              "/images/0/failed/name must not be empty"),
          new Defect(
              "path",
              json -> json.replace("\"path\":\"p.ae\"", "\"path\":\"\""),
              "/images/0/failed/path must not be empty"),
          new Defect(
              "view",
              json -> json.replace("\"view\":\"top\"", "\"view\":\"Top\""),
              "/images/0/view must be a name"),
          new Defect(
              "image",
              json -> json.replace("\"image\":\"after\"", "\"image\":\"later\""),
              "/images/0/image must be after, before or change"));

  private static String record(String... entries) {
    return "{\"images\":[" + String.join(",", entries) + "],\"plan_id\":\"" + PLAN + "\"}";
  }

  private static RendersFile.Manifest read(String json) {
    var read = CanonicalJson.read(json.getBytes(StandardCharsets.UTF_8));

    return ((Reading.Accepted<RendersFile.Manifest>)
            RendersFile.read(((ReadResult.Accepted) read).value()))
        .value();
  }

  private static String refusal(String json) {
    var read = CanonicalJson.read(json.getBytes(StandardCharsets.UTF_8));

    var refused =
        (Reading.Refused<RendersFile.Manifest>)
            RendersFile.read(((ReadResult.Accepted) read).value());

    return refused.refusal().reason().substring((RendersFile.NAME + " ").length());
  }

  private static String refusalOf(String entry, List<Defect> defects) {
    String broken = entry;
    for (Defect defect : defects) {
      broken = defect.apply().apply(broken);
    }

    return refusal(record(broken));
  }

  @Test
  void readsARenderedEntryAndAFailedOne() {
    var manifest = read(record(FAILED.replace("\"view\":\"top\"", "\"view\":\"iso\""), RENDERED));

    assertEquals(PLAN, manifest.planId());
    assertEquals(2, manifest.entries().size());

    var failed = assertInstanceOf(RendersFile.Entry.Failed.class, manifest.entries().get(0));
    assertEquals("iso", failed.view());
    assertEquals(ImageKind.AFTER, failed.image());
    assertEquals(
        "{\"cause\":\"no_cells\",\"code\":\"AE7001\",\"column\":2,\"line\":1,\"message\":\"m\","
            + "\"name\":\"n\",\"path\":\"p.ae\"}",
        new String(CanonicalJson.write(failed.failed()), StandardCharsets.UTF_8));

    assertEquals(
        new RendersFile.Entry.Rendered(
            "top",
            ImageKind.AFTER,
            Optional.empty(),
            ASSETS,
            new Frame(new Position(4, 5, 6), new Position(1, 2, 3)),
            new Scene.Counts(5, 6, 3, 4),
            IMAGE),
        manifest.entries().get(1));
  }

  @Test
  void readsAFindingWithoutItsOptionalMembers() {
    String bare =
        FAILED
            .replace(",\"column\":2,\"line\":1", "")
            .replace(",\"name\":\"n\"", "")
            .replace(",\"path\":\"p.ae\"", "");

    var manifest = read(record(bare));

    var failed = assertInstanceOf(RendersFile.Entry.Failed.class, manifest.entries().getFirst());
    assertEquals(
        "{\"cause\":\"no_cells\",\"code\":\"AE7001\",\"message\":\"m\"}",
        new String(CanonicalJson.write(failed.failed()), StandardCharsets.UTF_8));
  }

  @Test
  void readsAFindingWithAPathAndNoPosition() {
    String wholeFile = FAILED.replace(",\"column\":2,\"line\":1", "");

    assertEquals(1, read(record(wholeFile)).entries().size());
  }

  private static final String CAMERA =
      "\"camera\":{\"distance\":60,\"orbit\":90,\"shift\":[1,0,-2],\"tilt\":15},";

  private static String withCamera(String entry, String camera) {
    return entry
        .replace("\"fallbacks\"", camera + "\"fallbacks\"")
        .replace("\"failed\"", camera + "\"failed\"");
  }

  @Test
  void readsAndWritesAMovedCameraOfARenderedEntryAndAFailedOne() {
    String rendered = withCamera(RENDERED, CAMERA);
    String failed = withCamera(FAILED.replace("\"view\":\"top\"", "\"view\":\"iso\""), CAMERA);
    String json = record(rendered, failed.replace("\"image\":\"after\"", "\"image\":\"before\""));

    var manifest = read(json);

    var camera = new RenderCamera(90, 15, 60, 1, 0, -2);
    assertEquals(Optional.of(camera), manifest.entries().get(0).camera());
    assertEquals("top.after.camera.png", manifest.entries().get(0).imageName());
    assertEquals(Optional.of(camera), manifest.entries().get(1).camera());
    assertArrayEquals(json.getBytes(StandardCharsets.UTF_8), RendersFile.write(manifest));
  }

  @Test
  void refusesACameraThatIsTheDefault() {
    String camera = "\"camera\":{\"distance\":100,\"orbit\":0,\"shift\":[0,0,0],\"tilt\":0},";

    assertEquals(
        "/images/0/camera must not be the default camera",
        refusal(record(withCamera(RENDERED, camera))));
  }

  @Test
  void refusesACameraOutOfRange() {
    String camera = CAMERA.replace("\"orbit\":90", "\"orbit\":360");

    assertEquals(
        "/images/0/camera/orbit must be from 0 to 359",
        refusal(record(withCamera(RENDERED, camera))));
  }

  @Test
  void refusesAnUnknownMemberOfACamera() {
    String camera = CAMERA.replace("{\"distance\"", "{\"a0\":1,\"distance\"");

    assertEquals(
        "/images/0/camera/a0 is not a member of its object",
        refusal(record(withCamera(RENDERED, camera))));
  }

  @Test
  void ordersTheDefaultPoseBeforeTheMovedCameraOfAViewAndImage() {
    var plain = read(record(RENDERED)).entries().getFirst();
    var moved = read(record(withCamera(RENDERED, CAMERA))).entries().getFirst();

    assertEquals(-1, Integer.signum(RendersFile.Entry.ORDER.compare(plain, moved)));
    assertEquals(1, Integer.signum(RendersFile.Entry.ORDER.compare(moved, plain)));
    assertEquals(false, plain.sameSlot(moved));
  }

  @Test
  void writesWhatItReads() {
    String json = record(FAILED.replace("\"view\":\"top\"", "\"view\":\"iso\""), RENDERED);

    assertArrayEquals(json.getBytes(StandardCharsets.UTF_8), RendersFile.write(read(json)));
  }

  @Test
  void refusesAMemberOfTheRecordThatIsMissingOrNotListed() {
    String extra = record(RENDERED).replace(PLAN + "\"}", PLAN + "\",\"z\":1}");
    String missing = "{\"images\":[" + RENDERED + "]}";

    assertEquals("/z is not a member of its object", refusal(extra));
    assertEquals("the file must have the member plan_id", refusal(missing));
  }

  @Test
  void checksTheMembersOfTheRecordBeforeReadingThePlanId() {
    String json = "{\"images\":[" + RENDERED + "],\"plan_id\":\"p-1\",\"z\":1}";

    assertEquals("/z is not a member of its object", refusal(json));
  }

  @Test
  void readsThePlanIdBeforeTheImages() {
    String json = "{\"images\":[],\"plan_id\":\"p-1\"}";

    assertEquals("/plan_id must be a plan id", refusal(json));
  }

  @Test
  void refusesARecordWithNoEntry() {
    String json = "{\"images\":[],\"plan_id\":\"" + PLAN + "\"}";

    assertEquals("/images must hold at least 1 elements", refusal(json));
  }

  @Test
  void reportsSchemaRefusalContext() {
    var json = CanonicalJson.read(record().getBytes(StandardCharsets.UTF_8));

    var result = RendersFile.read(((ReadResult.Accepted) json).value());

    var refused = assertInstanceOf(Reading.Refused.class, result);
    assertEquals(Cause.INVALID_MEMBERS, refused.refusal().cause());
    assertEquals("renders.json /images must hold at least 1 elements", refused.refusal().reason());
    assertEquals(Optional.empty(), refused.refusal().file());
  }

  @Test
  void refusesAnEntryThatIsNoObject() {
    assertEquals("/images/0 must be an object", refusal(record("1")));
  }

  @Test
  void refusesTheEarlierEntryWhenTwoAreBroken() {
    String second = RENDERED.replace("\"view\":\"top\"", "\"view\":\"Top\"");
    String first = RENDERED.replace("\"image\":\"after\"", "\"image\":\"later\"");

    assertEquals("/images/0/image must be after, before or change", refusal(record(first, second)));
    assertEquals("/images/1/view must be a name", refusal(record(RENDERED, second)));
  }

  @Test
  void refusesARenderedEntryThatLacksAMember() {
    String lacking = RENDERED.replace("\"assets\":\"" + ASSETS + "\",", "");

    assertEquals("/images/0 must have the member assets", refusal(record(lacking)));
  }

  @Test
  void refusesARenderedEntryThatLacksTheFingerprintOfItsImage() {
    String lacking = RENDERED.replace("\"sha256\":\"" + IMAGE + "\",", "");

    assertEquals("/images/0 must have the member sha256", refusal(record(lacking)));
  }

  @Test
  void refusesAFailedEntryThatLacksAMember() {
    String lacking = FAILED.replace(",\"message\":\"m\"", "");

    assertEquals("/images/0/failed must have the member message", refusal(record(lacking)));
  }

  @Test
  void refusesAFailedEntryThatHoldsRenderedMembers() {
    String mixed = FAILED.replace("{\"failed\"", "{\"assets\":\"" + ASSETS + "\",\"failed\"");

    assertEquals("/images/0/assets is not a member of its object", refusal(record(mixed)));
  }

  @Test
  void refusesEachMemberOfARenderedEntryAlone() {
    for (Defect defect : RENDERED_DEFECTS) {
      assertEquals(defect.reason(), refusal(record(defect.apply().apply(RENDERED))), defect.name());
    }
  }

  @Test
  void readsARenderedEntrysMembersInTheOrderOfTheDefectsList() {
    for (int first = 0; first < RENDERED_DEFECTS.size(); first++) {
      for (int second = first + 1; second < RENDERED_DEFECTS.size(); second++) {
        Defect earlier = RENDERED_DEFECTS.get(first);
        Defect later = RENDERED_DEFECTS.get(second);

        String reason = refusalOf(RENDERED, List.of(earlier, later));

        assertEquals(earlier.reason(), reason, earlier.name() + " before " + later.name());
      }
    }
  }

  @Test
  void refusesEachMemberOfAFailedEntryAlone() {
    for (Defect defect : FAILED_DEFECTS) {
      assertEquals(defect.reason(), refusal(record(defect.apply().apply(FAILED))), defect.name());
    }
  }

  @Test
  void readsAFailedEntrysMembersInTheOrderOfTheDefectsList() {
    for (int first = 0; first < FAILED_DEFECTS.size(); first++) {
      for (int second = first + 1; second < FAILED_DEFECTS.size(); second++) {
        Defect earlier = FAILED_DEFECTS.get(first);
        Defect later = FAILED_DEFECTS.get(second);

        String reason = refusalOf(FAILED, List.of(earlier, later));

        assertEquals(earlier.reason(), reason, earlier.name() + " before " + later.name());
      }
    }
  }

  // A failed entry whose finding has the members given, which are written in code point order.
  private static String findingWith(String position, String path) {
    return "{\"failed\":{\"cause\":\"no_cells\",\"code\":\"AE7001\""
        + position
        + ",\"message\":\"m\""
        + path
        + "},\"image\":\"after\",\"view\":\"top\"}";
  }

  @Test
  void refusesALineWithoutAColumnAndAColumnWithoutALine() {
    String lineOnly = findingWith(",\"line\":1", ",\"path\":\"p.ae\"");
    String columnOnly = findingWith(",\"column\":2", ",\"path\":\"p.ae\"");

    assertEquals(
        "/images/0/failed must have a line exactly when it has a column",
        refusal(record(lineOnly)));
    assertEquals(
        "/images/0/failed must have a line exactly when it has a column",
        refusal(record(columnOnly)));
  }

  @Test
  void refusesAPositionWithNoPath() {
    String unplaced = findingWith(",\"column\":2,\"line\":1", "");

    assertEquals(
        "/images/0/failed must have a path when it has a position", refusal(record(unplaced)));
  }

  @Test
  void refusesAColumnOrALineBelowOne() {
    String column = findingWith(",\"column\":0,\"line\":1", ",\"path\":\"p.ae\"");
    String line = findingWith(",\"column\":1,\"line\":0", ",\"path\":\"p.ae\"");

    assertEquals(
        "/images/0/failed/column must be from 1 to 9223372036854775807", refusal(record(column)));
    assertEquals(
        "/images/0/failed/line must be from 1 to 9223372036854775807", refusal(record(line)));
  }

  @Test
  void readsAPathBeforeCheckingThatLineAndColumnGoTogether() {
    String json = findingWith(",\"line\":1", ",\"path\":\"\"");

    assertEquals("/images/0/failed/path must not be empty", refusal(record(json)));
  }

  @Test
  void checksThatLineAndColumnGoTogetherBeforeThatAPositionHasAPath() {
    String json = findingWith(",\"line\":1", "");

    assertEquals(
        "/images/0/failed must have a line exactly when it has a column", refusal(record(json)));
  }

  @Test
  void checksThatLineAndColumnGoTogetherBeforeThatAColumnHasAPath() {
    String json = findingWith(",\"column\":2", "");

    assertEquals(
        "/images/0/failed must have a line exactly when it has a column", refusal(record(json)));
  }

  @Test
  void checksThatLineAndColumnGoTogetherBeforeTheirRange() {
    String json = findingWith(",\"column\":0", ",\"path\":\"p.ae\"");

    assertEquals(
        "/images/0/failed must have a line exactly when it has a column", refusal(record(json)));
  }

  @Test
  void checksThatAPositionHasAPathBeforeTheRangeOfItsColumnAndLine() {
    String json = findingWith(",\"column\":0,\"line\":0", "");

    assertEquals("/images/0/failed must have a path when it has a position", refusal(record(json)));
  }

  @Test
  void readsTheColumnBeforeTheLine() {
    String json = findingWith(",\"column\":0,\"line\":0", ",\"path\":\"p.ae\"");

    assertEquals(
        "/images/0/failed/column must be from 1 to 9223372036854775807", refusal(record(json)));
  }

  @Test
  void readsAFailedEntrysFindingBeforeItsViewAndImage() {
    String json =
        findingWith(",\"column\":1,\"line\":0", ",\"path\":\"p.ae\"")
            .replace("\"view\":\"top\"", "\"view\":\"Top\"");

    assertEquals(
        "/images/0/failed/line must be from 1 to 9223372036854775807", refusal(record(json)));
  }
}
