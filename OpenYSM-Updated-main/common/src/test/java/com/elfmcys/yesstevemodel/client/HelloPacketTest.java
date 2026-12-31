package com.elfmcys.yesstevemodel.client;

import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;
import rip.ysm.security.YSMByteBuf;
import rip.ysm.security.YsmCrypt;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** C7: a new round is seen for what it is while the client still waits for the rest of the old one. */
class HelloPacketTest {

    private static byte[] packet(int garbage, int type, int more, byte[] key, boolean nextKey) throws Exception {
        byte[] noise = new byte[garbage];
        new Random(garbage).nextBytes(noise);
        try (YSMByteBuf buf = new YSMByteBuf(Unpooled.buffer())) {
            buf.writeGarbageHeader(garbage, noise);
            buf.writeByte((byte) type);
            buf.getRawBuf().writeBytes(new byte[more]);
            return YsmCrypt.encrypt(buf.toArray(), key, nextKey).data();
        }
    }

    @Test
    void everyHelloIsSeen() throws Exception {
        for (int garbage = 16; garbage < 64; garbage++) {
            assertNotNull(ClientModelManager.helloOf(packet(garbage, 1, 0, YsmCrypt.publicKey, true)), "garbage " + garbage);
        }
    }

    @Test
    void nothingElseIs() throws Exception {
        Random random = new Random(7);
        byte[] key = new byte[56];
        for (int i = 0; i < 20_000; i++) {
            random.nextBytes(key);
            assertNull(ClientModelManager.helloOf(packet(16 + random.nextInt(48), 5, random.nextInt(80), key, false)));
        }
        assertNull(ClientModelManager.helloOf(packet(20, 3, 30_000, key, false)));
    }
}
