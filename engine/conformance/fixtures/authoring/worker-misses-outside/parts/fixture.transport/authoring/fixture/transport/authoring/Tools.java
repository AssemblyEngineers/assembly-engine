package fixture.transport.authoring;

import fixture.outsider.authoring.gauge.Gauge;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// Names `Gauge`, which the authoring part of `fixture.outsider` exports, with a class literal.
/// This component requires nothing, so `fixture.outsider` is outside its closure though the lock
/// names both. The class is compiled from a stub.
public final class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    Object gauge = Gauge.class;
  }
}
