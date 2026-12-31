package com.elfmcys.yesstevemodel.resource;

import com.elfmcys.yesstevemodel.client.ClientModelInfo;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import rip.ysm.security.YSMByteBuf;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/** C8, C9 and the size part of C2: a file may cost itself, never the game. */
class HostileModelTest {

    private static ClientModelInfo build(RawYsmModel model) throws Exception {
        return YSMClientMapper.buildParsedBundle(Models.read(Models.bytes(model)), "test");
    }

    private static void refused(Executable what) {
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            Throwable error = assertThrows(Throwable.class, what);
            assertInstanceOf(Exception.class, error, "an Error would take other threads along: " + error);
        });
    }

    @Test
    void anOrdinaryModelIsBuilt() throws Exception {
        assertNotNull(build(Models.of("Root", "", "Body", "Root", "Head", "Body", "Lost", "nobody")));
    }

    @Test
    void aModelAtTheLimitsIsBuilt() throws Exception {
        assertNotNull(build(Models.chain(512)));
        assertNotNull(build(Models.flat(4096)));
    }

    @Test
    void twoBonesThatAreEachOthersParentAreRefused() {
        refused(() -> build(Models.of("Body", "Head", "Head", "Body")));
        refused(() -> build(Models.of("Root", "", "a", "b", "b", "c", "c", "a")));
        refused(() -> build(Models.of("Head", "Head")));
    }

    @Test
    void tooManyBonesOrLevelsAreRefused() {
        refused(() -> build(Models.chain(20_000)));
        refused(() -> build(Models.chain(513)));
        refused(() -> build(Models.flat(4097)));
    }

    @Test
    void aLoopInAVehicleIsRefusedToo() {
        RawYsmModel model = Models.of("Root", "");
        RawYsmModel.RawSubEntity boat = new RawYsmModel.RawSubEntity();
        boat.identifier = "minecraft:boat";
        boat.matchIds = new String[]{"minecraft:boat"};
        boat.model = Models.of("Body", "Head", "Head", "Body").mainEntity.mainModel;
        boat.model.sha256 = "";
        RawYsmModel.RawTexture texture = new RawYsmModel.RawTexture();
        texture.name = "t";
        texture.data = new byte[0];
        texture.imageFormat = 2;
        boat.textures.put("t", texture);
        model.vehicles.put(boat.identifier, boat);
        refused(() -> build(model));
    }

    @Test
    void aCountWithoutTheBytesForItReservesNothing() throws Exception {
        try (YSMByteBuf buf = new YSMByteBuf(io.netty.buffer.Unpooled.buffer())) { // no sounds, functions, languages, vehicles; one projectile ...
            byte[] good = Models.bytes(Models.of("Root", ""));
            // the size of visibleBoundsOffset (3) sits right before three zero floats; claim two thousand million
            int at = -1;
            for (int i = 0; i + 13 < good.length; i++) if (good[i] == 3 && allZero(good, i + 1, 12) && good[i - 1] == 0) at = i;
            assertTrue(at > 0);
            buf.getRawBuf().writeBytes(good, 0, at);
            buf.writeVarInt(Integer.MAX_VALUE);
            buf.getRawBuf().writeBytes(good, at + 1, good.length - at - 1);
            byte[] bad = buf.toArray();
            refused(() -> Models.read(bad));
        }
    }

    private static boolean allZero(byte[] data, int from, int length) {
        for (int i = from; i < from + length; i++) if (data[i] != 0) return false;
        return true;
    }

    @Test
    void aSmallFileCannotUnfoldIntoMillionsOfParts() throws Exception {
        try (YSMByteBuf buf = new YSMByteBuf(io.netty.buffer.Unpooled.buffer())) {
            for (int i = 0; i < 3; i++) buf.writeVarInt(0); // sounds, functions, languages
            buf.writeVarInt(0); // vehicles
            buf.writeVarInt(0); // projectiles
            buf.writeVarInt(1);
            buf.writeVarInt(0); // animations
            buf.writeVarInt(0); // controllers
            buf.writeVarInt(0); // textures
            buf.writeVarInt(1); // one geometry
            buf.writeVarInt(1);
            buf.writeString("");
            buf.writeVarInt(1); // one bone
            buf.writeString("");
            buf.writeVarInt(12_000_000); // cubes without faces, four bytes each
            byte[] head = buf.toArray();
            byte[] all = java.util.Arrays.copyOf(head, head.length + 48_000_000);
            var threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
            long before = threads.getCurrentThreadAllocatedBytes();
            assertThrows(Exception.class, () -> Models.read(all));
            long used = threads.getCurrentThreadAllocatedBytes() - before;
            assertTrue(used < 300_000_000L, "used " + used);
        }
    }

    @Test
    void picturesOverTheLimitAreNotDecoded() throws Exception {
        byte[] wide = Models.flatPng(30_000, 9_000);
        assertTrue(wide.length < 200_000);
        assertNull(YSMClientMapper.decodePicture(wide, 2, 0, 0));
        assertNull(YSMClientMapper.decodePicture(new byte[64], -1, 32768, 32768)); // 32768 * 32768 * 4 is 0 as an int
        assertNull(YSMClientMapper.decodePicture(new byte[64], -1, 65536, 1 << 14));
        assertNotNull(YSMClientMapper.decodePicture(Models.png(64, 32), 2, 0, 0));
    }

    @Test
    void manyLargePicturesTogetherAreRefused() throws Exception {
        RawYsmModel model = Models.of("a", "");
        byte[] large = Models.flatPng(8192, 8192);
        for (int i = 0; i < 2; i++) addPicture(model.mainEntity.textures, "p" + i, large);
        ModelLimits.check(model); // exactly at the limit
        addPicture(model.mainEntity.textures, "p2", Models.png(64, 32));
        refused(() -> ModelLimits.check(model));
        model.mainEntity.textures.remove("p2");
        RawYsmModel.RawSubEntity arrow = new RawYsmModel.RawSubEntity();
        model.projectiles.put("arrow", arrow);
        addPicture(arrow.textures, "a", Models.png(64, 32));
        refused(() -> ModelLimits.check(model));
    }

    @Test
    void onePictureForThousandsOfAuthorsIsRefusedBeforeAnythingIsDecoded() throws Exception {
        byte[] large = Models.flatPng(8192, 8192);
        RawYsmModel model = Models.of("a", "");
        for (int i = 0; i < 7_645; i++) model.metadata.authors.add(author(large));
        long start = System.nanoTime();
        assertThrows(ModelLimits.RefusedException.class, () -> YSMClientMapper.buildParsedBundle(model, "m"));
        assertTrue(System.nanoTime() - start < 2_000_000_000L);

        RawYsmModel usual = Models.of("a", "");
        for (int i = 0; i < 12; i++) usual.metadata.authors.add(author(Models.png(256, 256)));
        assertEquals(12L * 256 * 256, ModelLimits.check(usual));
    }

    private static RawYsmModel.RawMetadata.Author author(byte[] picture) {
        RawYsmModel.RawMetadata.Author author = new RawYsmModel.RawMetadata.Author();
        author.avatarImage = image(picture);
        return author;
    }

    private static RawYsmModel.RawImage image(byte[] picture) {
        RawYsmModel.RawImage image = new RawYsmModel.RawImage();
        image.name = "i";
        image.data = picture;
        image.format = 2;
        return image;
    }

    @Test
    void backgroundsAndAdditionalTexturesCountToo() throws Exception {
        byte[] large = Models.flatPng(8192, 8192);
        RawYsmModel model = Models.of("a", "");
        for (int i = 0; i < 2; i++) model.properties.backgroundImages.add(image(large));
        assertEquals(1L << 27, ModelLimits.check(model)); // exactly at the limit
        addPicture(model.mainEntity.textures, "p", Models.png(64, 32));
        refused(() -> ModelLimits.check(model));

        RawYsmModel shaders = Models.of("a", "");
        addPicture(shaders.mainEntity.textures, "p", Models.png(64, 32));
        for (int i = 0; i < 2; i++) {
            RawYsmModel.RawTexture.SubTexture sub = new RawYsmModel.RawTexture.SubTexture();
            sub.data = large;
            sub.imageFormat = 2;
            shaders.mainEntity.textures.get("p").subTextures.add(sub);
        }
        refused(() -> ModelLimits.check(shaders));
    }

    private static void addPicture(java.util.Map<String, RawYsmModel.RawTexture> textures, String name, byte[] data) {
        RawYsmModel.RawTexture texture = new RawYsmModel.RawTexture();
        texture.name = name;
        texture.data = data;
        texture.imageFormat = 2;
        textures.put(name, texture);
    }

    @Test
    void theSizeIsReadFromTheHead() throws Exception {
        assertArrayEquals(new int[]{64, 32}, PictureSize.of(Models.png(64, 32)));
        assertArrayEquals(new int[]{30_000, 9_000}, PictureSize.of(Models.flatPng(30_000, 9_000)));
        byte[] webp = new byte[30]; // extended: canvas size minus one, three bytes each
        System.arraycopy("RIFF".getBytes(), 0, webp, 0, 4);
        System.arraycopy("WEBPVP8X".getBytes(), 0, webp, 8, 8);
        webp[24] = (byte) 0xFF; webp[25] = 0x3F; webp[27] = 0x0F;
        assertNull(PictureSize.of(webp)); // no picture inside
        assertNull(PictureSize.of(new byte[3]));
        assertNull(PictureSize.of("no picture at all, only text".getBytes()));
        var jpeg = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(40, 24, java.awt.image.BufferedImage.TYPE_INT_RGB), "jpg", jpeg);
        assertArrayEquals(new int[]{40, 24}, PictureSize.of(jpeg.toByteArray()));
        assertArrayEquals(new int[]{40, 24}, PictureSize.of(written("bmp", 40, 24)));
    }

    private static byte[] written(String format, int width, int height) throws Exception {
        var out = new java.io.ByteArrayOutputStream();
        var image = new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_BYTE_BINARY);
        assertTrue(javax.imageio.ImageIO.write(image, format, out), format);
        return out.toByteArray();
    }

    @Test
    void aPictureOfUnknownFormatOrSizeIsNotDecoded() throws Exception {
        for (String format : new String[]{"gif", "tiff", "wbmp"}) {
            byte[] picture = written(format, 64, 32);
            assertNotNull(javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(picture)), format);
            for (int told = 0; told <= 5; told++) {
                assertNull(YSMClientMapper.decodePicture(picture, told, 0, 0), format + " told as " + told);
            }
        }
        byte[] bmp = written("bmp", 64, 32);
        assertNotNull(YSMClientMapper.decodePicture(bmp, 1, 0, 0));
        bmp[30] = 5; // says that a PNG is inside
        assertNull(PictureSize.of(bmp));
    }

    private static byte[] jpegOfAnAuthor() throws Exception {
        try (var in = HostileModelTest.class.getResourceAsStream("/assets/yes_steve_model/builtin/wine_fox/01_taisho_maid/avatar/bfxm.jpg")) {
            return in.readAllBytes();
        }
    }

    private static void assertColours(java.awt.image.BufferedImage picture) {
        int[][] known = {{10, 60, 0x2f2422}, {64, 60, 0x835650}, {64, 20, 0x7d4844}, {100, 100, 0x261714}, {40, 110, 0xceb7bd}};
        for (int[] k : known) {
            for (int shift = 0; shift < 24; shift += 8) {
                assertEquals(k[2] >> shift & 0xFF, picture.getRGB(k[0], k[1]) >> shift & 0xFF, 6, k[0] + "," + k[1]);
            }
        }
    }

    @Test
    void aJpegKeepsItsColoursWhicheverReaderIsFirst() throws Exception {
        javax.imageio.ImageIO.scanForPlugins(); // puts the reader of ImageStream in front
        assertColours(YSMClientMapper.decodePicture(jpegOfAnAuthor(), 3, 0, 0));
        assertArrayEquals(new int[]{128, 128}, PictureSize.of(jpegOfAnAuthor()));
    }

    /** What a Java without its JPEG library does: the reader is in the list and cannot be made. */
    private static final class NoLibrary extends javax.imageio.spi.ImageReaderSpi {
        int asked;

        NoLibrary() {
            super("test", "1", new String[]{"jpeg"}, null, null, "none", new Class<?>[]{javax.imageio.stream.ImageInputStream.class},
                    null, false, null, null, null, null, false, null, null, null, null);
        }

        @Override
        public boolean canDecodeInput(Object source) {
            return true;
        }

        @Override
        public javax.imageio.ImageReader createReaderInstance(Object extension) {
            asked++;
            throw new UnsatisfiedLinkError("no javajpeg in java.library.path");
        }

        @Override
        public String getDescription(java.util.Locale locale) {
            return "a reader that cannot be made";
        }
    }

    @Test
    void aJpegIsReadByAJavaThatCannotReadIt() throws Exception {
        var registry = javax.imageio.spi.IIORegistry.getDefaultInstance();
        var kind = javax.imageio.spi.ImageReaderSpi.class;
        var javas = new java.util.ArrayList<javax.imageio.spi.ImageReaderSpi>();
        registry.getServiceProviders(kind, spi -> ((javax.imageio.spi.ImageReaderSpi) spi).getPluginClassName().endsWith("JPEGImageReader"), true).forEachRemaining(javas::add);
        assertFalse(javas.isEmpty());
        var broken = new NoLibrary();
        registry.registerServiceProvider(broken, kind);
        try {
            javas.forEach(spi -> registry.setOrdering(kind, broken, spi));
            assertColours(YSMClientMapper.decodePicture(jpegOfAnAuthor(), 3, 0, 0)); // the next reader is asked
            javas.forEach(spi -> registry.deregisterServiceProvider(spi, kind));
            var picture = YSMClientMapper.decodePicture(jpegOfAnAuthor(), 3, 0, 0);
            assertNotNull(picture); // wrong colours are better than no model
            assertEquals(128, picture.getWidth());
            assertEquals(2, broken.asked);
        } finally {
            registry.deregisterServiceProvider(broken, kind);
            javas.forEach(spi -> registry.registerServiceProvider(spi, kind));
        }
    }

    @Test
    void theSizeOfAJpegIsKnownWithoutDecodingIt() throws Exception {
        byte[] jpeg = Models.jpeg(64, 32);
        assertNotNull(YSMClientMapper.decodePicture(jpeg, 3, 0, 0));
        int frame = 2;
        while ((jpeg[frame] & 0xFF) != 0xFF || (jpeg[frame + 1] & 0xFF) != 0xC0) frame++;
        for (int i = 5; i < 9; i++) jpeg[frame + i] = (byte) 0xF0;
        var threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long before = threads.getCurrentThreadAllocatedBytes();
        assertArrayEquals(new int[]{0xF0F0, 0xF0F0}, PictureSize.of(jpeg));
        assertNull(YSMClientMapper.decodePicture(jpeg, 3, 0, 0));
        assertTrue(threads.getCurrentThreadAllocatedBytes() - before < 5_000_000);
    }

    @Test
    void aWebpCannotLieAboutItsSize() throws Exception {
        var out = new java.io.ByteArrayOutputStream();
        assertTrue(javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(240, 200, java.awt.image.BufferedImage.TYPE_INT_RGB), "webp", out));
        byte[] plain = out.toByteArray();
        assertArrayEquals(new int[]{240, 200}, PictureSize.of(plain));
        assertArrayEquals(new int[]{240, 200}, PictureSize.of(inHead(plain, 16, 8)));
        assertArrayEquals(new int[]{9000, 200}, PictureSize.of(inHead(plain, 9000, 8)));
        assertEquals(240, YSMClientMapper.decodePicture(inHead(plain, 16, 8), 4, 0, 0).getWidth());
    }

    @Test
    void aWebpWhoseLengthLeadsBackIsNotReadForEver() throws Exception {
        var out = new java.io.ByteArrayOutputStream();
        assertTrue(javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_RGB), "webp", out));
        for (byte[] webp : new byte[][]{new byte[84], out.toByteArray()}) { // with and without a real picture behind it
            System.arraycopy("RIFF".getBytes(), 0, webp, 0, 4);
            System.arraycopy("WEBPJUNK".getBytes(), 0, webp, 8, 8);
            webp[16] = (byte) 0xF8; // eight less than nothing
            webp[17] = webp[18] = webp[19] = (byte) 0xFF;
            assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> assertNull(YSMClientMapper.decodePicture(webp, 4, 0, 0)));
        }
    }

    @Test
    void aJpegThatIsDrawnThousandsOfTimesIsRefused() throws Exception {
        byte[] jpeg = Models.jpeg(64, 32);
        int scan = jpeg.length - 2;
        while (jpeg[scan] != (byte) 0xFF || jpeg[scan + 1] != (byte) 0xDA) scan--;
        for (int times : new int[]{12, 5000}) {
            var out = new java.io.ByteArrayOutputStream();
            out.write(jpeg, 0, scan);
            for (int i = 0; i < times; i++) out.write(jpeg, scan, jpeg.length - 2 - scan);
            out.write(jpeg, jpeg.length - 2, 2);
            assertArrayEquals(times < 100 ? new int[]{64, 32} : null, PictureSize.of(out.toByteArray()));
        }
    }

    /** The same picture behind a head (VP8X) that tells another size. */
    private static byte[] inHead(byte[] webp, int width, int height) {
        byte[] all = new byte[webp.length + 18];
        System.arraycopy(webp, 0, all, 0, 12);
        System.arraycopy("VP8X".getBytes(), 0, all, 12, 4);
        all[4] += 18;
        all[16] = 10;
        for (int i = 0; i < 3; i++) {
            all[24 + i] = (byte) (width - 1 >> 8 * i);
            all[27 + i] = (byte) (height - 1 >> 8 * i);
        }
        System.arraycopy(webp, 12, all, 30, webp.length - 12);
        return all;
    }

    @Test
    void anAvifCannotLieAboutItsSize() throws Exception {
        var out = new java.io.ByteArrayOutputStream();
        assertTrue(javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(128, 64, java.awt.image.BufferedImage.TYPE_INT_RGB), "avif", out));
        byte[] avif = out.toByteArray();
        var decoded = YSMClientMapper.decodePicture(avif, 5, 0, 0);
        assertArrayEquals(new int[]{decoded.getWidth(), decoded.getHeight()}, PictureSize.of(avif));
        for (int i = 0; i + 16 < avif.length; i++) {
            if (new String(avif, i, 4, java.nio.charset.StandardCharsets.ISO_8859_1).equals("ispe")) avif[i + 11] = avif[i + 15] = 8;
        }
        assertArrayEquals(new int[]{decoded.getWidth(), decoded.getHeight()}, PictureSize.of(avif));
        assertNull(PictureSize.of(java.util.Arrays.copyOf(avif, 40)));
    }

    @Test
    void rawPixelsCountByTheSizeBesideThem() {
        RawYsmModel model = Models.of("a", "");
        for (int i = 0; i < 3; i++) {
            addPicture(model.mainEntity.textures, "p" + i, new byte[]{'B', 'M', 0, 0});
            var texture = model.mainEntity.textures.get("p" + i);
            texture.imageFormat = -1;
            texture.width = texture.height = 8192;
        }
        refused(() -> ModelLimits.check(model));
    }

    @Test
    void onlyOneVeryLargeModelIsReadAtATime() throws Exception {
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            RawYsmModel large = Models.of("a", ""), small = Models.of("a", "");
            byte[] picture = java.util.Arrays.copyOf(Models.flatPng(8192, 4097), 64); // cut off: its size counts, nothing is decoded
            addPicture(large.mainEntity.textures, "p", picture);
            addPicture(small.mainEntity.textures, "p", Models.png(64, 32));
            java.util.concurrent.Future<?> waits;
            synchronized (YSMClientMapper.LARGE_MODEL) {
                waits = executor.submit(() -> read(large));
                executor.submit(() -> read(small)).get(20, java.util.concurrent.TimeUnit.SECONDS);
                Thread.sleep(300);
                assertFalse(waits.isDone());
            }
            waits.get(20, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }

    /** What comes after the pictures needs a game. */
    private static void read(RawYsmModel model) {
        try {
            YSMClientMapper.buildParsedBundle(model, "m");
        } catch (Throwable ignored) {
        }
    }
}
