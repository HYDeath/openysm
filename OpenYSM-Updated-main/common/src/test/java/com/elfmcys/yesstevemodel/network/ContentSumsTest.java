package com.elfmcys.yesstevemodel.network;

import com.elfmcys.yesstevemodel.util.DigestUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;
import rip.ysm.security.YSMByteBuf;
import rip.ysm.security.YsmCrypt;

import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** C10: what the server says about the content of its models, and that nothing else is ever taken for it. */
class ContentSumsTest {

    private static byte[] random(int length, int seed) {
        byte[] bytes = new byte[length];
        new Random(seed).nextBytes(bytes);
        return bytes;
    }

    private static byte[] written(List<byte[]> sums) {
        try (YSMByteBuf buf = new YSMByteBuf(Unpooled.buffer())) {
            buf.writeVarInt(0); // both plugins have always ended the packet with this
            ContentSums.write(buf, sums);
            return buf.toArray();
        }
    }

    private static List<byte[]> read(byte[] bytes, int models) {
        try (YSMByteBuf buf = new YSMByteBuf(Unpooled.wrappedBuffer(bytes))) {
            return ContentSums.read(buf, models);
        }
    }

    @Test
    void whatIsWrittenIsRead() {
        List<byte[]> sums = Arrays.asList(random(32, 1), null, random(32, 2));
        List<byte[]> read = read(written(sums), 3);
        assertEquals(3, read.size());
        assertArrayEquals(sums.get(0), read.get(0));
        assertNull(read.get(1));
        assertArrayEquals(sums.get(2), read.get(2));
        assertEquals(1 + 4 + 1 + 1 + 3 * 32, written(sums).length); // the table in the orders file
        assertArrayEquals(new byte[]{0, 0x59, 0x53, 0x4D, 0x48, 1, 3}, Arrays.copyOf(written(sums), 7));
    }

    @Test
    void anythingElseIsAsBefore() {
        byte[] good = written(List.of(random(32, 1), random(32, 2)));
        for (int length = 0; length < good.length; length++) {
            assertEquals(List.of(), read(Arrays.copyOf(good, length), 2), "cut off after " + length);
        }
        assertEquals(List.of(), read(good, 3)); // the list of the packet has another length
        assertEquals(2, read(Arrays.copyOf(good, good.length + 9), 2).size()); // room for later
        byte[] newer = good.clone();
        newer[5] = 2;
        assertEquals(List.of(), read(newer, 2));
        for (int seed = 0; seed < 2000; seed++) {
            assertEquals(List.of(), read(random(seed % 200, seed), 2));
        }
    }

    @Test
    void serverAndClientUnpackTheSame() throws Exception {
        byte[] model = random(200_000, 3);
        byte[] serverKey = random(56, 4);
        byte[] clientKey = random(56, 5);
        byte[] sent = YsmCrypt.encryptServerCache(model, serverKey, 11, 22);
        byte[] cached = YsmCrypt.transcodeServerDataToClientCache(sent, serverKey, clientKey, 11, 22);
        assertArrayEquals(DigestUtil.sha256(model), DigestUtil.sha256(YsmCrypt.read(sent, serverKey)));
        assertArrayEquals(DigestUtil.sha256(model), DigestUtil.sha256(YsmCrypt.read(cached, clientKey)));
    }
}
