package org.assemblyengine.engine.plan.element;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.read.Read.OfFacet;
import org.junit.jupiter.api.Test;

/// Pins which facet reads count toward an element's causes once a read has refused it, and which
/// refusal stands, whether the refusal was a read through an absent element member or of a required
/// setting.
class ReadLogTest {
  private static final OfFacet BEFORE = new OfFacet(new Name("on"), new RoleName("shapes:frame"));
  private static final OfFacet AFTER = new OfFacet(new Name("by"), new RoleName("shapes:frame"));
  private static final String NAMED = "min_radius in settings transport";

  @Test
  void aFacetReadBeforeTheRefusalByASettingCountsAndOneAfterItDoesNot() {
    var log = new ReadLog();
    log.facet(BEFORE, 0);
    log.refuseSetting(NAMED);
    log.facet(AFTER, 0);

    assertTrue(log.counts(BEFORE, 0), "the read before the refusal counts");
    assertFalse(log.counts(AFTER, 0), "the read after it does not");
    assertEquals(Optional.of(NAMED), log.setting());
  }

  @Test
  void aFacetReadBeforeTheRefusalByAMemberCountsAndOneAfterItDoesNot() {
    var log = new ReadLog();
    log.facet(BEFORE, 0);
    log.refuse();
    log.facet(AFTER, 0);

    assertTrue(log.counts(BEFORE, 0));
    assertFalse(log.counts(AFTER, 0));
    assertEquals(Optional.empty(), log.setting());
  }

  @Test
  void everyFacetReadCountsWhileNoReadHasRefusedTheElement() {
    var log = new ReadLog();
    log.facet(BEFORE, 0);
    log.facet(AFTER, 1);

    assertFalse(log.refused());
    assertTrue(log.counts(BEFORE, 0));
    assertTrue(log.counts(AFTER, 1));
  }

  @Test
  void aFacetReadOfAnotherIndexThanTheOneReadBeforeTheRefusalDoesNotCount() {
    var log = new ReadLog();
    log.facet(BEFORE, 0);
    log.refuseSetting(NAMED);

    assertFalse(log.counts(BEFORE, 1));
  }

  @Test
  void theFirstRefusalStandsWhichKindMadeIt() {
    var settingFirst = new ReadLog();
    settingFirst.refuseSetting(NAMED);
    settingFirst.refuse();
    assertEquals(Optional.of(NAMED), settingFirst.setting());

    var memberFirst = new ReadLog();
    memberFirst.refuse();
    memberFirst.refuseSetting(NAMED);
    assertEquals(Optional.empty(), memberFirst.setting());
    assertTrue(memberFirst.refused());
  }
}
