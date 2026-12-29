package org.assemblyengine.authoring.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins ordered cell data and the boundary between callers' lists and session input.
class GestureInputTest {
  @Test
  void previewCopiesItsMarksAndChecksTheSameTextAsARefusal() {
    var mark = new OverlayColumn(4, 3, 7, 7, OverlayStyle.GUIDE);
    var marks = new ArrayList<OverlayMark>(List.of(mark));
    var preview = new SequencePreview(marks, Optional.of("🟢".repeat(200)));
    marks.clear();
    assertEquals(List.of(mark), preview.overlay());
    assertThrows(UnsupportedOperationException.class, () -> preview.overlay().clear());
    assertThrows(NullPointerException.class, () -> new SequencePreview(null, Optional.empty()));
    assertThrows(NullPointerException.class, () -> new SequencePreview(List.of(), null));
    for (String text : List.of("", "🟢".repeat(201), "a\rb", "a\nb", "\ud800", "\udc00")) {
      assertThrows(
          IllegalArgumentException.class, () -> new SequencePreview(List.of(), Optional.of(text)));
    }
  }

  @Test
  void onlyASequenceCanOptIn() {
    var tool =
        new SequencePreviewTool() {
          @Override
          public Session begin(Element element) {
            throw new AssertionError();
          }

          @Override
          public Session scratch(Name kind, Name element) {
            throw new AssertionError();
          }
        };
    var name = new Name("draw");
    var kinds = List.of(new Name("shape"));
    assertThrows(
        IllegalArgumentException.class, () -> new ToolDeclaration(name, kinds, List.of(), tool));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ToolDeclaration(
                name, kinds, List.of(), tool, List.of(), List.of(), Optional.of(new BoxGesture())));
  }

  @Test
  void sequenceKeepsDuplicateAndNegativeCoordinatesInAnImmutableCopy() {
    var first = new Position(0, -1, 9);
    var second = new Position(Long.MAX_VALUE, -2, Long.MIN_VALUE);
    var points = new ArrayList<>(List.of(first, second, first));

    var input = new SequenceInput(points);
    points.clear();

    assertEquals(List.of(first, second, first), input.points());
    assertThrows(UnsupportedOperationException.class, () -> input.points().add(second));
  }

  @Test
  void neitherPlacementShapeAcceptsAbsentPoints() {
    var corner = new Position(0, 0, 0);
    int pointCount = 2;
    var pointsWithNull = Arrays.asList(Arrays.copyOf(new Position[] {corner}, pointCount));

    assertThrows(NullPointerException.class, () -> new BoxInput(null, corner));
    assertThrows(NullPointerException.class, () -> new BoxInput(corner, null));
    assertThrows(NullPointerException.class, () -> new SequenceInput(null));
    assertThrows(NullPointerException.class, () -> new SequenceInput(pointsWithNull));
  }
}
