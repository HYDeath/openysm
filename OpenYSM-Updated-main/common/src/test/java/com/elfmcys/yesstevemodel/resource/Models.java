package com.elfmcys.yesstevemodel.resource;

import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import rip.ysm.security.YSMByteBuf;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;

/** Small models and pictures for the tests, good ones and hostile ones. */
public final class Models {
    private Models() {
    }

    static RawYsmModel.RawBone bone(String name, String parent) {
        RawYsmModel.RawBone bone = new RawYsmModel.RawBone();
        bone.name = name;
        bone.parentName = parent;
        bone.pivot = new float[3];
        bone.rotation = new float[3];
        return bone;
    }

    /** name, parent, name, parent, ... */
    public static RawYsmModel of(String... namesAndParents) {
        RawYsmModel model = new RawYsmModel();
        model.formatVersion = 32;
        model.properties.sha256 = "0123456789abcdef0123456789abcdef";
        RawYsmModel.RawGeometry geometry = new RawYsmModel.RawGeometry();
        geometry.modelType = 1;
        geometry.identifier = "x";
        geometry.visibleBoundsOffset = new float[3];
        for (int i = 0; i < namesAndParents.length; i += 2) geometry.bones.add(bone(namesAndParents[i], namesAndParents[i + 1]));
        model.mainEntity.mainModel = geometry;
        return model;
    }

    /** Every parent comes after its child. */
    static RawYsmModel chain(int bones) {
        String[] list = new String[bones * 2];
        for (int i = 0; i < bones; i++) {
            list[2 * i] = "b" + i;
            list[2 * i + 1] = i + 1 < bones ? "b" + (i + 1) : "";
        }
        return of(list);
    }

    static RawYsmModel flat(int bones) {
        String[] list = new String[bones * 2];
        for (int i = 0; i < bones; i++) {
            list[2 * i] = "b" + i;
            list[2 * i + 1] = "";
        }
        return of(list);
    }

    static byte[] bytes(RawYsmModel model) throws Exception {
        try (YSMByteBuf buf = YSMBinarySerializer.serialize(model, 32, true)) {
            return buf.toArray();
        }
    }

    static RawYsmModel read(byte[] bytes) throws Exception {
        try (YSMBinaryDeserializer reader = new YSMBinaryDeserializer(bytes, 32)) {
            return reader.deserializeKeepOpen();
        }
    }

    static byte[] png(int width, int height) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", out);
        return out.toByteArray();
    }

    /** One bit a pixel, all black: a few kilobytes for any size. */
    static byte[] flatPng(int width, int height) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10});
        chunk(out, "IHDR", ByteBuffer.allocate(13).putInt(width).putInt(height).put((byte) 1).put(new byte[4]).array());
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflate = new DeflaterOutputStream(packed)) {
            byte[] row = new byte[1 + (width + 7) / 8];
            for (int y = 0; y < height; y++) deflate.write(row);
        }
        chunk(out, "IDAT", packed.toByteArray());
        chunk(out, "IEND", new byte[0]);
        return bytes.toByteArray();
    }

    private static void chunk(DataOutputStream out, String type, byte[] data) throws Exception {
        CRC32 crc = new CRC32();
        crc.update(type.getBytes());
        crc.update(data);
        out.writeInt(data.length);
        out.write(type.getBytes());
        out.write(data);
        out.writeInt((int) crc.getValue());
    }

    static byte[] jpeg(int width, int height) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpg", out);
        return out.toByteArray();
    }
}
