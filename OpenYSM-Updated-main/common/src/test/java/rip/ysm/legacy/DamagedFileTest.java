package rip.ysm.legacy;

import com.elfmcys.yesstevemodel.util.DigestUtil;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;

/** An old .ysm whose parts lie about their length: read to that point, and not once more for each of its bytes. */
class DamagedFileTest {
    @Test
    void readingEndsAtTheFirstPartThatIsNone() throws Exception {
        byte[] body = new byte[40_000];
        java.util.Arrays.fill(body, (byte) 0x7F);
        byte[] file = ByteBuffer.allocate(24 + body.length).putInt(YesModelUtils.HEAD).putInt(YesModelUtils.VERSION).put(DigestUtil.md5(body)).put(body).array();
        File at = File.createTempFile("damaged", ".ysm");
        Files.write(at.toPath(), file);
        PrintStream err = System.err;
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        System.setErr(new PrintStream(said));
        try {
            assertTrue(YesModelUtils.input(at).isEmpty());
        } finally {
            System.setErr(err);
            at.delete();
        }
        assertTrue(said.toString().contains("a part of"), said.toString());
        assertEquals(1, said.toString().split("a part of", -1).length - 1);
    }
}
