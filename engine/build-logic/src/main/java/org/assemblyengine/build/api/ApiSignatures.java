package org.assemblyengine.build.api;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassSignature;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodSignature;
import java.lang.classfile.Signature;
import java.lang.classfile.attribute.RecordComponentInfo;
import java.util.List;
import java.util.stream.Stream;

/// The declared types of classes and members. A class file has a generic signature only where the
/// source uses generics, so these fall back to the plain types.
final class ApiSignatures {
  private ApiSignatures() {}

  static ClassSignature of(ClassModel model) {
    return model
        .findAttribute(Attributes.signature())
        .map(attribute -> attribute.asClassSignature())
        .orElseGet(() -> plain(model));
  }

  static Signature of(FieldModel field) {
    return field
        .findAttribute(Attributes.signature())
        .map(attribute -> attribute.asTypeSignature())
        .orElseGet(() -> Signature.of(field.fieldTypeSymbol()));
  }

  static Signature of(RecordComponentInfo component) {
    return component
        .findAttribute(Attributes.signature())
        .map(attribute -> attribute.asTypeSignature())
        .orElseGet(() -> Signature.of(component.descriptorSymbol()));
  }

  static MethodSignature of(MethodModel method) {
    return method
        .findAttribute(Attributes.signature())
        .map(attribute -> attribute.asMethodSignature())
        .orElseGet(() -> MethodSignature.of(method.methodTypeSymbol()));
  }

  /// The exceptions a method declares. Its signature names them only when one is a type variable.
  static Stream<Signature> thrown(MethodModel method) {
    List<? extends Signature> generic = of(method).throwableSignatures();
    if (!generic.isEmpty()) return generic.stream().map(type -> type);

    return method.findAttribute(Attributes.exceptions()).stream()
        .flatMap(attribute -> attribute.exceptions().stream())
        .map(exception -> Signature.of(exception.asSymbol()));
  }

  /// The internal names of the classes that the declaration of a class names, without its members.
  static Stream<String> classes(ClassModel model) {
    ClassSignature signature = of(model);
    return Stream.of(
            bounds(signature.typeParameters()),
            classes(signature.superclassSignature()),
            signature.superinterfaceSignatures().stream().flatMap(ApiSignatures::classes))
        .flatMap(names -> names);
  }

  /// The internal names of the classes that the declaration of a method names.
  static Stream<String> classes(MethodModel method) {
    MethodSignature signature = of(method);
    return Stream.of(
            bounds(signature.typeParameters()),
            classes(signature.result()),
            signature.arguments().stream().flatMap(ApiSignatures::classes),
            thrown(method).flatMap(ApiSignatures::classes))
        .flatMap(names -> names);
  }

  /// The internal names of the classes in a type, its type arguments included.
  static Stream<String> classes(Signature signature) {
    return switch (signature) {
      case Signature.BaseTypeSig _, Signature.TypeVarSig _ -> Stream.empty();
      case Signature.ArrayTypeSig array -> classes(array.componentSignature());
      case Signature.ClassTypeSig named ->
          Stream.of(
                  Stream.of(internalName(named)),
                  named.outerType().stream().flatMap(ApiSignatures::classes),
                  named.typeArgs().stream().flatMap(ApiSignatures::classes))
              .flatMap(names -> names);
    };
  }

  private static Stream<String> classes(Signature.TypeArg argument) {
    return argument instanceof Signature.TypeArg.Bounded bounded
        ? classes(bounded.boundType())
        : Stream.empty();
  }

  private static Stream<String> bounds(List<Signature.TypeParam> parameters) {
    return parameters.stream()
        .flatMap(parameter ->
            Stream.concat(parameter.classBound().stream(), parameter.interfaceBounds().stream()))
        .flatMap(ApiSignatures::classes);
  }

  private static String internalName(Signature.ClassTypeSig named) {
    return named.outerType().map(outer -> internalName(outer) + "$").orElse("") + named.className();
  }

  private static ClassSignature plain(ClassModel model) {
    return ClassSignature.of(
        (Signature.ClassTypeSig) Signature.of(model.superclass().orElseThrow().asSymbol()),
        model.interfaces().stream()
            .map(parent -> (Signature.ClassTypeSig) Signature.of(parent.asSymbol()))
            .toArray(Signature.ClassTypeSig[]::new));
  }
}
