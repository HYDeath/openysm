package rip.ysm.velocity;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Random;

/**
 * Low-level YSM wire-format helpers. These are a byte-for-byte port of the helpers used by the
 * Folia bridge ({@code OpenYSMFoliaBridgePlugin}) so the encrypted handshake / model sync and the
 * plaintext relay packets are identical regardless of which side (Folia plugin or Velocity proxy)
 * produced them.
 */
final class YsmWire {

    private YsmWire() {
    }

    static byte[] wrap(byte[] inner) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, inner.length);
        out.writeBytes(inner);
        return out.toByteArray();
    }

    static byte[] unwrap(byte[] data) {
        int[] offset = {0};
        int length = readVarInt(data, offset);
        if (length < 0 || data.length - offset[0] < length) {
            return null;
        }
        return java.util.Arrays.copyOfRange(data, offset[0], offset[0] + length);
    }

    static int readVarInt(byte[] data, int[] offset) {
        int value = 0;
        int shift = 0;
        for (int i = 0; i < 5 && offset[0] < data.length; i++) {
            int b = data[offset[0]++] & 0xFF;
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
            shift += 7;
        }
        return -1;
    }

    static long readVarLong(byte[] data, int[] offset) {
        long value = 0L;
        int shift = 0;
        for (int i = 0; i < 10 && offset[0] < data.length; i++) {
            int b = data[offset[0]++] & 0xFF;
            value |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
            shift += 7;
        }
        return -1L;
    }

    static void skipGarbageHeader(byte[] data, int[] offset) {
        int garbageLen = data[offset[0]++] & 0x7F;
        offset[0]++;
        offset[0] += garbageLen;
    }

    static String readUtf(byte[] data, int[] offset) {
        int length = readVarInt(data, offset);
        if (length < 0 || data.length - offset[0] < length) {
            return null;
        }
        String value = new String(data, offset[0], length, StandardCharsets.UTF_8);
        offset[0] += length;
        return value;
    }

    static int readUnsignedByte(byte[] data, int[] offset) {
        if (offset[0] >= data.length) {
            return -1;
        }
        return data[offset[0]++] & 0xFF;
    }

    static int readInt(byte[] data, int[] offset) {
        if (data.length - offset[0] < 4) {
            return 0;
        }
        int value = ((data[offset[0]] & 0xFF) << 24)
                | ((data[offset[0] + 1] & 0xFF) << 16)
                | ((data[offset[0] + 2] & 0xFF) << 8)
                | (data[offset[0] + 3] & 0xFF);
        offset[0] += 4;
        return value;
    }

    static float readFloat(byte[] data, int[] offset) {
        return Float.intBitsToFloat(readInt(data, offset));
    }

    static void writeVarInt(ByteArrayOutputStream out, int value) {
        while ((value & -128) != 0) {
            out.write(value & 127 | 128);
            value >>>= 7;
        }
        out.write(value);
    }

    static void writeVarLong(ByteArrayOutputStream out, long value) {
        while ((value & -128L) != 0L) {
            out.write((int) (value & 127L) | 128);
            value >>>= 7;
        }
        out.write((int) value);
    }

    static void writeUtf(ByteArrayOutputStream out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, bytes.length);
        out.writeBytes(bytes);
    }

    static void writeByteArray(ByteArrayOutputStream out, byte[] data) {
        if (data == null || data.length == 0) {
            writeVarInt(out, 0);
            return;
        }
        writeVarInt(out, data.length);
        out.writeBytes(data);
    }

    static void writeShort(ByteArrayOutputStream out, int value) {
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    static void writeInt(ByteArrayOutputStream out, int value) {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    static void writeFloat(ByteArrayOutputStream out, float value) {
        writeInt(out, Float.floatToIntBits(value));
    }

    static void writeGarbageHeader(ByteArrayOutputStream out, int garbageLen, byte[] garbageData) {
        out.write(garbageLen | 0x80);
        out.write(0);
        out.writeBytes(garbageData);
    }

    static byte[] randomBytes(Random random, int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }

    static void writeModelCapabilityNbt(ByteArrayOutputStream out, String ownerModelId) {
        try {
            DataOutputStream data = new DataOutputStream(out);
            data.writeByte(10); // root compound
            data.writeByte(8);
            data.writeUTF("owner_model_id");
            data.writeUTF(ownerModelId);
            data.writeByte(1);
            data.writeUTF("initialized");
            data.writeByte(1);
            data.writeByte(10);
            data.writeUTF("molang_vars_server_bound");
            data.writeByte(0);
            data.writeByte(0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
