package org.assemblyengine.engine.plan.core;

import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.SettingReads;
import org.assemblyengine.extension.api.Member;

/// Elements for the tests of a lowerer, a rule or a contributor that read members alone.
public final class TestBlocks {
  private TestBlocks() {}

  /// The digest of an element's members and the data files they name, which a read of the element
  /// by name gives, over the elements of the site.
  public static byte[] namedDigest(
      List<Site.Extension> elements, Map<String, byte[]> data, String name) {
    return new Digests(elements, data).named(name);
  }

  /// The digest of an element's own members, which leaves out its data files, over the elements of
  /// the site.
  public static byte[] ownDigest(
      List<Site.Extension> elements, Map<String, byte[]> data, String name) {
    return new Digests(elements, data).own(name);
  }

  /// The element as a rule reads it when its kind declares no read and the site holds no other
  /// element.
  public static ElementBlock ofRule(
      Site.Extension extension, List<Member> members, Map<String, byte[]> data) {
    return ElementBlock.ofRule(
        extension, members, List.of(), new Digests(List.of(extension), data), data);
  }

  /// The element as a rule or a report contributor reads it when it also reads the settings of its
  /// component's group.
  public static ElementBlock ofRule(
      Site.Extension extension,
      List<Member> members,
      Map<String, byte[]> data,
      SettingReads settings) {
    return ElementBlock.ofRule(
        extension,
        members,
        List.of(),
        new Digests(List.of(extension), data),
        ElementData.raw(data),
        settings,
        List.of());
  }
}
