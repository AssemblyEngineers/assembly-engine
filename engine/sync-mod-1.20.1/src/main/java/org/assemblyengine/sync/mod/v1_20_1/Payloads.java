package org.assemblyengine.sync.mod.v1_20_1;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import org.assemblyengine.canonical.json.CodePointOrder;

/// Encodes a block entity's data as the payload of a content: one uncompressed binary NBT compound
/// with an empty root name, each compound's entries in ascending code point order of their names,
/// as base64 with padding. The game keeps a compound's entries in hash order, so its own writer
/// cannot be used.
final class Payloads {
  private Payloads() {}

  /// The base64 payload of the data. The data must not hold `id`, `x`, `y` or `z`.
  static String of(CompoundTag data) {
    var bytes = new ByteArrayOutputStream();
    try (var out = new DataOutputStream(bytes)) {
      out.writeByte(Tag.TAG_COMPOUND);
      out.writeUTF("");
      writeCompound(data, out);
    } catch (IOException e) {
      // A byte array stream does not fail, so this is a broken invariant.
      throw new UncheckedIOException(e);
    }
    return Base64.getEncoder().encodeToString(bytes.toByteArray());
  }

  /// The data of a block entity that a payload holds: the inverse of [#of]. The core checks every
  /// payload before it writes one, so one that does not read is a broken invariant.
  static CompoundTag decode(String payload) {
    byte[] bytes = Base64.getDecoder().decode(payload);
    try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
      return NbtIo.read(in);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// A compound's entries, ascending by name, then the end tag.
  private static void writeCompound(CompoundTag compound, DataOutputStream out) throws IOException {
    List<String> names = new ArrayList<>(compound.getAllKeys());
    names.sort(CodePointOrder.INSTANCE);
    for (String name : names) {
      Tag value = compound.get(name);
      if (value == null) {
        throw new IllegalStateException("the compound lost an entry while it was being written");
      }
      out.writeByte(value.getId());
      out.writeUTF(name);
      writeValue(value, out);
    }
    out.writeByte(Tag.TAG_END);
  }

  /// A value as the payload of its tag type. Compounds, which can sit inside lists, are written by
  /// this class; every other type has one order only, so the game's writer is used.
  private static void writeValue(Tag value, DataOutputStream out) throws IOException {
    if (value instanceof CompoundTag compound) {
      writeCompound(compound, out);
    } else if (value instanceof ListTag list) {
      // The game writes the type of the first element, and zero for an empty list.
      out.writeByte(list.isEmpty() ? Tag.TAG_END : list.get(0).getId());
      out.writeInt(list.size());
      for (Tag element : list) {
        writeValue(element, out);
      }
    } else {
      value.write(out);
    }
  }
}
