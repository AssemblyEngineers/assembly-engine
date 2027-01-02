package org.assemblyengine.engine.solve;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.Function;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Offers;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.rule.WorldView;
import org.jspecify.annotations.Nullable;

/// A proxy of an API interface that stands between the engine and a component. The engine and the
/// component share the API's classes, so each calls the other's objects directly, and the proxy
/// settles the two things a direct call leaves open.
///
/// The proxy is equal only to itself, and its hash code and text are constants, so that a component
/// which reads them gets the same answer in every run, and a comparison runs none of the
/// component's code. A checked exception that the called method does not declare ends the call as
/// the cause of an [java.lang.reflect.UndeclaredThrowableException], since a class file can throw
/// one anyway, while an unchecked exception, an error and a declared exception propagate unchanged.
/// The engine's `Element`, `Setting`, `RecordValue`, `Facet`, `Kit`, `WorldView`, `Registry` and
/// `Offers` that cross the proxy, as an argument or a result, cross as proxies too, so that a
/// component holds none of the engine's own objects.
public final class Guarded implements InvocationHandler {
  /// The hash code of every proxy, a constant so that it does not depend on where the proxy is in
  /// memory.
  private static final int HASH = 0;

  private final Class<?> type;
  private final Object target;
  private final String text;
  private final @Nullable String offer;
  private final @Nullable ClassLoader provider;

  /// Keep the public dispatch type and, for an offered implementation, its attribution.
  private Guarded(
      Class<?> type,
      Object target,
      String text,
      @Nullable String offer,
      @Nullable ClassLoader provider) {
    this.type = type;
    this.target = target;
    this.text = text;
    this.offer = offer;
    this.provider = provider;
  }

  /// A proxy of an API interface over an object that implements it.
  ///
  /// @param type the interface, which the proxy implements
  /// @param target the object that answers the calls
  /// @param text what the proxy's `toString` gives
  public static <T> T over(Class<T> type, T target, String text) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            new Guarded(type, target, text, null, null)));
  }

  /// A provider crosses the boundary only as the owner's interface. Keep the attribution separate
  /// from the constant text a component can read from the proxy.
  public static Object offered(Class<?> type, Object target, String attribution) {
    return offered(type, target, attribution, null);
  }

  /// An authoring provider runs under its own part's context, even inside another part's solver.
  static Object offered(
      Class<?> type, Object target, String attribution, @Nullable ClassLoader provider) {
    return Proxy.newProxyInstance(
        type.getClassLoader(),
        new Class<?>[] {type},
        new Guarded(type, target, "offer", attribution, provider));
  }

  /// Answers a call on the proxy: `equals`, `hashCode` and `toString` itself, and any other method
  /// by the target, with the engine's objects among the arguments and the result proxied.
  @Override
  public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
    if (method.getDeclaringClass() != Object.class) {
      var arguments = args == null ? new Object[0] : args;
      if (offer != null) return callProvider(method, arguments, offer);
      return call(method, arguments);
    }
    return switch (method.getName()) {
      case "equals" -> same(args[0]);
      case "hashCode" -> HASH;
      case "toString" -> text;
      default -> throw new EngineFault("guarded-method", method.getName());
    };
  }

  /// Calls the target's method and gives what it threw as it threw it.
  private Object call(Method method, Object[] args) throws Throwable {
    // The implementation belongs to the component even when it also implements an API interface.
    // The registry needs the original value to check it and wrap it as the socket type.
    boolean registeringOffer = type == Registry.class && method.getName().equals("offer");
    try {
      return exposed(method.invoke(target, registeringOffer ? args : exposedAll(args)));
    } catch (InvocationTargetException e) {
      throw e.getCause();
    } catch (IllegalAccessException e) {
      // Each method is a public method of a public interface of an exported package.
      throw new EngineFault(
          "guarded-accessible", method + " of " + target.getClass().getName() + ": " + e, e);
    }
  }

  /// Keep a downstream provider's attribution when an offer calls another offer.
  private Object callProvider(Method method, Object[] args, String attribution) throws Throwable {
    var handle = providerMethod(method, attribution);
    var arguments = exposedAll(args);
    if (provider == null) return exposed(handle.invokeWithArguments(arguments));
    var thread = Thread.currentThread();
    var previous = thread.getContextClassLoader();
    try {
      thread.setContextClassLoader(provider);
      return exposed(handle.invokeWithArguments(arguments));
    } finally {
      thread.setContextClassLoader(previous);
    }
  }

  /// The handler always throws. Preserve a fault already attributed to a downstream provider.
  private static Object providerFailed(String attribution, RuntimeException failure) {
    if (failure instanceof EngineFault fault && fault.invariant().equals("socket-provider")) {
      throw fault;
    }
    throw new EngineFault("socket-provider", attribution, failure);
  }

  /// Resolve through the public socket type. A proxy may give a method declared on an inaccessible
  /// parent interface, even though the socket itself exposes that method to every caller.
  private MethodHandle providerMethod(Method method, String attribution) {
    var signature = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
    try {
      var handle =
          MethodHandles.publicLookup()
              .findVirtual(type, method.getName(), signature)
              .asFixedArity()
              .bindTo(target);
      // Attribute only exceptions from the implementation, outside argument and result conversion.
      Function<RuntimeException, Object> failureHandler =
          failure -> providerFailed(attribution, failure);
      var handler =
          MethodHandles.publicLookup()
              .findVirtual(
                  Function.class, "apply", MethodType.methodType(Object.class, Object.class))
              .bindTo(failureHandler)
              .asType(MethodType.methodType(method.getReturnType(), RuntimeException.class));
      return MethodHandles.catchException(handle, RuntimeException.class, handler);
    } catch (NoSuchMethodException | IllegalAccessException failure) {
      throw new EngineFault("guarded-accessible", method.toString(), failure);
    }
  }

  /// Whether the argument of `equals` is a proxy with this very handler, which makes a proxy equal
  /// only to itself.
  private boolean same(Object other) {
    return other != null
        && Proxy.isProxyClass(other.getClass())
        && Proxy.getInvocationHandler(other).equals(this);
  }

  /// The arguments of a call, each as [#exposed] gives it.
  private static Object[] exposedAll(Object[] values) {
    var exposed = new Object[values.length];
    for (int i = 0; i < values.length; i++) {
      exposed[i] = exposed(values[i]);
    }
    return exposed;
  }

  /// The proxy that stands for one of the engine's objects, which a component may hold, or the
  /// value itself.
  private static Object exposed(Object value) {
    return switch (value) {
      case Element element -> over(Element.class, element, "element");
      case RecordValue record -> over(RecordValue.class, record, "record");
      case Setting setting -> over(Setting.class, setting, "setting");
      case Facet facet -> over(Facet.class, facet, "facet");
      case Kit kit -> over(Kit.class, kit, "kit");
      case WorldView view -> over(WorldView.class, view, "view");
      case Registry registry -> over(Registry.class, registry, "registry");
      case Offers<?> offers -> over(Offers.class, offers, "offers");
      case null, default -> value;
    };
  }
}
