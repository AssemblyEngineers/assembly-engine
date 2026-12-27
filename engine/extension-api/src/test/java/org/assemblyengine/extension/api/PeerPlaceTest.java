package org.assemblyengine.extension.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Checks the declaration before registration and the default method available to older registries.
class PeerPlaceTest {
  private static final Name PATH = new Name("path");
  private static final Name LIST = new Name("list");
  private static final Name ANCHOR = new Name("anchor");

  @Test
  void eachRoleIsAnImmutableCopyInDeclarationOrder() {
    var geometry = new ArrayList<>(List.of(PATH, new Name("pad")));
    var distances = new ArrayList<>(List.of(new Name("span"), LIST));
    var zero = new ArrayList<>(List.of(LIST));
    var references = new ArrayList<>(List.of(ANCHOR));
    var place = new PeerPlace(geometry, 1, 2, 3, distances, zero, references);
    for (var list : List.of(geometry, distances, zero, references)) list.clear();
    assertEquals(List.of(PATH, new Name("pad")), place.geometry());
    assertEquals(List.of(new Name("span"), LIST), place.distances());
    assertEquals(List.of(LIST), place.omittedAsZero());
    assertEquals(List.of(ANCHOR), place.coveredReferences());
    for (var role :
        List.of(
            place.geometry(),
            place.distances(),
            place.omittedAsZero(),
            place.coveredReferences())) {
      assertThrows(UnsupportedOperationException.class, role::clear);
    }
  }

  @Test
  void allListsAndEntriesAreRequired() {
    var path = List.of(PATH);
    for (List<Name> bad :
        java.util.Arrays.<List<Name>>asList(null, Collections.singletonList(null))) {
      assertThrows(NullPointerException.class, () -> new PeerPlace(bad, 0, 0, 0, path, path, path));
      assertThrows(NullPointerException.class, () -> new PeerPlace(path, 0, 0, 0, bad, path, path));
      assertThrows(NullPointerException.class, () -> new PeerPlace(path, 0, 0, 0, path, bad, path));
      assertThrows(NullPointerException.class, () -> new PeerPlace(path, 0, 0, 0, path, path, bad));
    }
  }

  @Test
  void emptyOrOverlappingRolesAndRepeatedNamesAreRefused() {
    var path = List.of(PATH);
    var list = List.of(LIST);
    var anchor = List.of(ANCHOR);
    assertThrows(
        IllegalArgumentException.class,
        () -> new PeerPlace(List.of(), 0, 0, 0, list, list, anchor));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PeerPlace(List.of(PATH, PATH), 0, 0, 0, list, list, anchor));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PeerPlace(path, 0, 0, 0, List.of(LIST, LIST), list, anchor));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PeerPlace(path, 0, 0, 0, list, List.of(LIST, LIST), anchor));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PeerPlace(path, 0, 0, 0, list, list, List.of(ANCHOR, ANCHOR)));
    assertThrows(
        IllegalArgumentException.class, () -> new PeerPlace(path, 0, 0, 0, path, path, anchor));
    assertThrows(
        IllegalArgumentException.class, () -> new PeerPlace(path, 0, 0, 0, list, list, path));
    assertThrows(
        IllegalArgumentException.class, () -> new PeerPlace(path, 0, 0, 0, list, list, list));
    assertThrows(
        IllegalArgumentException.class, () -> new PeerPlace(path, 0, 0, 0, list, anchor, anchor));
  }

  @Test
  void aNegativeConstantOnAnyAxisIsRefused() {
    var path = List.of(PATH);
    assertThrows(
        IllegalArgumentException.class,
        () -> new PeerPlace(path, -1, 0, 0, List.of(), List.of(), List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PeerPlace(path, 0, -1, 0, List.of(), List.of(), List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PeerPlace(path, 0, 0, -1, List.of(), List.of(), List.of()));
  }

  @Test
  void anOlderRegistryReceivesTheKindOnceThroughItsOriginalMethod() {
    var calls = new ArrayList<ElementKind>();
    var registry =
        (Registry)
            Proxy.newProxyInstance(
                Registry.class.getClassLoader(),
                new Class<?>[] {Registry.class},
                (proxy, method, arguments) -> {
                  if (method.isDefault())
                    return InvocationHandler.invokeDefault(proxy, method, arguments);
                  assertEquals("elementKind", method.getName());
                  calls.add((ElementKind) arguments[0]);
                  return null;
                });
    var kind =
        ElementKind.dataOnly(new Name("trace"), List.of(new Member(PATH, Member.Type.POSITIONS)));
    var place = new PeerPlace(List.of(PATH), 0, 0, 0, List.of(), List.of(), List.of());
    assertThrows(NullPointerException.class, () -> registry.elementKind(kind, null));
    assertTrue(calls.isEmpty());
    registry.elementKind(kind, place);
    assertEquals(List.of(kind), calls);
  }
}
