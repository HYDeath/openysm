package rip.ysm.folia;

import rip.ysm.algorithms.CityHash;
import rip.ysm.algorithms.MT19937;
import rip.ysm.algorithms.XChaCha20;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

final class YsmCrypto {
    static final long SEED_PACKET_VERIFICATION = 0xEE6FA63D570BD77BL;
    static final long SEED_KEY_DERIVATION = 0xD017CBBA7B5D3581L;
    static final long SEED_CACHE_DECRYPTION = 0xD1C3D1D13A99752BL;
    static final long SEED_CACHE_VERIFICATION = 0xF346451E53A22261L;

    static final byte[] PUBLIC_KEY = {
            0x0F, (byte) 0xC7, 0x7E, (byte) 0xF3, (byte) 0xF4, (byte) 0xB8, 0x35, 0x3A, (byte) 0xA2, (byte) 0xBA, 0x7F, (byte) 0xD3, 0x17, 0x79, 0x46, (byte) 0x8E,
            0x65, 0x42, (byte) 0xD0, (byte) 0x98, (byte) 0x8A, (byte) 0x9B, (byte) 0xB0, 0x19, (byte) 0x80, 0x4F, (byte) 0x81, 0x56, 0x36, 0x6A, 0x12, 0x62,
            (byte) 0xBE, 0x0E, (byte) 0xE5, (byte) 0xAD, 0x47, 0x01, (byte) 0xD4, 0x5E, (byte) 0xE4, (byte) 0xEB, (byte) 0xFB, 0x36, (byte) 0xCB, 0x47, 0x42, (byte) 0x98,
            (byte) 0xF9, (byte) 0xE5, 0x7A, 0x5C, 0x3C, (byte) 0xDB, 0x2C, 0x76
    };

    private static final SecureRandom RANDOM = new SecureRandom();

    private YsmCrypto() {
    }

    record EncryptedPacket(byte[] data, byte[] nextKey) {
    }

    static long[] calculateModelHashes(String modelHashStr, byte[] serverKey) {
        byte[] data = modelHashStr.getBytes(StandardCharsets.UTF_8);
        byte[] xored = mt19937Xor(data, serverKey, SEED_KEY_DERIVATION);
        CityHash ch = new CityHash();
        return new long[]{ch.hash64WithSeed(xored, SEED_CACHE_VERIFICATION), ch.hash64WithSeed(xored, SEED_CACHE_DECRYPTION)};
    }

    static byte[] decrypt(byte[] packet, byte[] key) throws Exception {
        if (packet.length <= 11) {
            throw new RuntimeException("Packet too short");
        }
        int payloadLen = packet.length - 8;
        long packetHash = ByteBuffer.wrap(packet, payloadLen, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
        long calculatedHash = new CityHash().hash64WithSeed(packet, 0, payloadLen, SEED_PACKET_VERIFICATION);
        if (calculatedHash != packetHash) {
            throw new RuntimeException("YSM packet integrity compromised");
        }
        byte[] xoredData = mt19937Xor(packet, 0, payloadLen, key, SEED_KEY_DERIVATION);
        byte[] chachaKey = Arrays.copyOfRange(key, 0, 32);
        byte[] chachaIv = Arrays.copyOfRange(key, 32, 56);
        new XChaCha20(chachaKey, chachaIv, 30).processBytes(xoredData, 0, xoredData, 0, xoredData.length);
        return xoredData;
    }

    static EncryptedPacket encrypt(byte[] payload, byte[] currentKeyIv, boolean appendNextKey) throws Exception {
        byte[] fullPlaintext;
        byte[] nextKeyIv = null;
        if (appendNextKey) {
            nextKeyIv = new byte[56];
            RANDOM.nextBytes(nextKeyIv);
            fullPlaintext = new byte[payload.length + 56];
            System.arraycopy(payload, 0, fullPlaintext, 0, payload.length);
            System.arraycopy(nextKeyIv, 0, fullPlaintext, payload.length, 56);
        } else {
            fullPlaintext = payload;
        }
        byte[] key = Arrays.copyOfRange(currentKeyIv, 0, 32);
        byte[] iv = Arrays.copyOfRange(currentKeyIv, 32, 56);
        byte[] step1Encrypted = new XChaCha20(key, iv, 30).processBytes(fullPlaintext, 0, fullPlaintext.length);
        byte[] step2Xorred = mt19937Xor(step1Encrypted, currentKeyIv, SEED_KEY_DERIVATION);
        long hash = new CityHash().hash64WithSeed(step2Xorred, SEED_PACKET_VERIFICATION);
        ByteBuffer finalPacket = ByteBuffer.allocate(step2Xorred.length + 8).order(ByteOrder.LITTLE_ENDIAN);
        finalPacket.put(step2Xorred);
        finalPacket.putLong(hash);
        return new EncryptedPacket(finalPacket.array(), nextKeyIv);
    }

    private static byte[] mt19937Xor(byte[] data, byte[] currentKeyIv, long seedDerivation) {
        return mt19937Xor(data, 0, data.length, currentKeyIv, seedDerivation);
    }

    private static byte[] mt19937Xor(byte[] data, int offset, int length, byte[] currentKeyIv, long seedDerivation) {
        long mtSeed = new CityHash().hash64WithSeed(currentKeyIv, seedDerivation);
        MT19937 mt = new MT19937(mtSeed);
        byte[] result = new byte[length];
        int i = 0;
        while (i < length) {
            long rnd = mt.extract_number();
            for (int j = 0; j < 8 && i < length; ++j) {
                result[i] = (byte) (data[offset + i] ^ (byte) ((rnd >>> (j * 8)) & 0xFF));
                i++;
            }
        }
        return result;
    }
}
