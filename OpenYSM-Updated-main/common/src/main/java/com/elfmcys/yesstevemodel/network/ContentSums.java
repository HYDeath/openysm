package com.elfmcys.yesstevemodel.network;

import io.netty.buffer.ByteBuf;
import org.jetbrains.annotations.Nullable;
import rip.ysm.security.YSMByteBuf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The end of the model list that a server sends: the SHA-256 of what is really in each model, so that a file which another
 * server has put into the cache is noticed. Servers before 2026-12-29 do not send it, clients before that do not read it.
 */
public final class ContentSums {

    private static final byte[] MARKER = {0x59, 0x53, 0x4D, 0x48}; // YSMH
    private static final int VERSION = 1;
    private static final int LENGTH = 32;

    private ContentSums() {
    }

    /** {@code sums} in the order of the list; null for a model whose content is not known. */
    public static void write(YSMByteBuf buf, List<byte @Nullable []> sums) {
        buf.getRawBuf().writeBytes(MARKER);
        buf.writeVarInt(VERSION);
        buf.writeVarInt(sums.size());
        for (byte[] sum : sums) {
            buf.getRawBuf().writeBytes(sum != null && sum.length == LENGTH ? sum : new byte[LENGTH]);
        }
    }

    /** What {@link #write} wrote, from behind the packs on. Empty when the server says nothing, or not in a way this client knows. */
    public static List<byte @Nullable []> read(YSMByteBuf buf, int models) {
        try {
            ByteBuf raw = buf.getRawBuf();
            byte[] marker = new byte[MARKER.length];
            if (!raw.isReadable() || buf.readVarInt() != 0 || raw.readableBytes() < marker.length) {
                return List.of();
            }
            raw.readBytes(marker);
            if (!Arrays.equals(marker, MARKER) || buf.readVarInt() != VERSION || buf.readVarInt() != models || raw.readableBytes() < (long) models * LENGTH) {
                return List.of();
            }
            List<byte[]> sums = new ArrayList<>(models);
            for (int i = 0; i < models; i++) {
                byte[] sum = new byte[LENGTH];
                raw.readBytes(sum);
                boolean known = false;
                for (byte b : sum) {
                    known |= b != 0;
                }
                sums.add(known ? sum : null);
            }
            return sums;
        } catch (RuntimeException e) { // cut off in the middle of a number
            return List.of();
        }
    }
}
