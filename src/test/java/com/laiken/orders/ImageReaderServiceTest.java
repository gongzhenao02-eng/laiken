package com.laiken.orders;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

class ImageReaderServiceTest {
    private final ImageReaderService service = new ImageReaderService();

    @Test
    void pngRetainsSmallDetails() throws IOException {
        String url = service.dataUrl(sample("png"));
        assertTrue(url.startsWith("data:image/png;base64,"));
        BufferedImage image = decode(url);
        assertEquals(0xff000000, image.getRGB(15, 2));
        assertEquals(0xffffffff, image.getRGB(16, 2));
    }

    @Test
    void appliesExifRotationBeforeRemovingMetadata() throws IOException {
        byte[] jpeg = sample("jpeg");
        int afterJfif = 4 + ByteBuffer.wrap(jpeg).getChar(4);
        byte[] app1 = HexFormat.of().parseHex(
                "ffe1002245786966000049492a0008000000010012010300010000000600000000000000");
        var bytes = new ByteArrayOutputStream();
        bytes.write(jpeg, 0, afterJfif);
        bytes.write(app1);
        bytes.write(jpeg, afterJfif, jpeg.length - afterJfif);
        String url = service.dataUrl(bytes.toByteArray());
        assertTrue(url.startsWith("data:image/jpeg;base64,"));
        assertFalse(new String(pixels(url), java.nio.charset.StandardCharsets.ISO_8859_1).contains("Exif"));
        BufferedImage image = decode(url);
        assertEquals(16, image.getWidth());
        assertEquals(32, image.getHeight());
        assertTrue((image.getRGB(8, 4) & 255) < 10);
        assertTrue((image.getRGB(8, 24) & 255) > 245);
    }

    @Test
    void rejectsEmptyOtherFormatsAndTruncatedImages() throws IOException {
        assertEquals(422, assertThrows(ApiException.class, () -> service.dataUrl(new byte[0])).status);
        assertEquals(415, assertThrows(ApiException.class, () -> service.dataUrl(sample("gif"))).status);
        for (String format : new String[]{"png", "jpeg"}) {
            byte[] bytes = sample(format);
            byte[] cut = Arrays.copyOf(bytes, bytes.length - 1);
            assertEquals(422, assertThrows(ApiException.class, () -> service.dataUrl(cut)).status);
        }
    }

    @Test
    void checksDeclaredPixelCountBeforeDecoding() throws IOException {
        byte[] png = sample("png");
        var header = ByteBuffer.wrap(png);
        header.putInt(16, 100_000).putInt(20, 100_000);
        var crc = new CRC32();
        crc.update(png, 12, 17);
        header.putInt(29, (int) crc.getValue());
        assertEquals(413, assertThrows(ApiException.class, () -> service.dataUrl(png)).status);
    }

    private static byte[] sample(String format) throws IOException {
        var image = new BufferedImage(32, 16, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 16; x < 32; x++) image.setRGB(x, y, 0xffffffff);
        }
        var bytes = new ByteArrayOutputStream();
        try (var stream = new MemoryCacheImageOutputStream(bytes)) {
            assertTrue(ImageIO.write(image, format, stream));
        }
        return bytes.toByteArray();
    }

    private static BufferedImage decode(String url) throws IOException {
        var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(pixels(url)));
        return ImageIO.read(input);
    }

    private static byte[] pixels(String url) {
        return Base64.getDecoder().decode(url.substring(url.indexOf(',') + 1));
    }
}
