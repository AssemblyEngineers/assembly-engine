package fixture.transport.authoring;

import fixture.earthworks.authoring.profile.Profile;
import fixture.earthworks.grade.Slope;
import fixture.infrastructure.authoring.network.Link;
import fixture.transport.geometry.Curve;
import java.util.HashMap;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.extension.api.space.Position;

/// Names a class of each route with a class literal: the platform, outside the allow-list, one the
/// bootstrap loader defines, one the platform loader defines, and one the part also holds; the
/// extension and the authoring APIs; an authoring export of the component it requires, and of the
/// one that component requires; its own engine part's class in a package it does not export; an
/// engine export of a component in its closure; and its own part. The classes of other parts and of
/// the engine parts are compiled from stubs.
public final class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    Object[] reached = {
      HashMap.class,
      java.sql.Timestamp.class,
      org.w3c.dom.Node.class,
      Position.class,
      AuthoringRegistry.class,
      Link.class,
      Profile.class,
      Curve.class,
      Slope.class,
      fixture.transport.authoring.Planner.class
    };
  }
}
