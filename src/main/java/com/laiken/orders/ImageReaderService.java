package com.laiken.orders;

import org.springframework.stereotype.Component;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;

@Component
class ImageReaderService {
    private static final int MAX_PIXELS = 16_000_000;
    private static final int MAX_OUTPUT = 12 * 1024 * 1024;

    String dataUrl(byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw invalid();
        var data = ByteBuffer.wrap(bytes);
        String format;
        if (bytes.length >= 8 && data.getLong(0) == 0x89504e470d0a1a0aL) {
            format = "png";
            if (data.getLong(bytes.length - 8) != 0x49454e44ae426082L) throw invalid(); // IEND
        } else if (bytes.length >= 2 && data.getChar(0) == 0xffd8) {
            format = "jpeg";
            if (data.getChar(bytes.length - 2) != 0xffd9) throw invalid(); // EOI
        } else {
            throw new ApiException(415, "UNSUPPORTED_IMAGE", "图片仅支持 JPEG 或 PNG。");
        }

        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var reader = ImageIO.getImageReadersByFormatName(format).next();
            BufferedImage image;
            try {
                reader.setInput(input, true, true);
                reader.addIIOReadWarningListener((source, warning) -> { throw invalid(); });
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width <= 0 || height <= 0) throw invalid();
                if ((long) width * height > MAX_PIXELS) {
                    throw new ApiException(413, "IMAGE_TOO_LARGE", "单张图片最多 1600 万像素，请缩小后上传。");
                }
                image = reader.read(0);
            } finally {
                reader.dispose();
            }
            if (format.equals("jpeg")) image = orient(image, orientation(data));
            return "data:image/" + format + ";base64," + encode(image, format);
        } catch (ApiException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw invalid();
        }
    }

    // Encode pixels only. Do not forward embedded thumbnails, comments or GPS data.
    private static String encode(BufferedImage image, String format) throws IOException {
        var bytes = new ByteArrayOutputStream() {
            @Override
            public void write(byte[] b, int off, int len) {
                if (len > MAX_OUTPUT - count) {
                    throw new ApiException(413, "IMAGE_TOO_LARGE", "处理后图片过大，请缩小后上传。");
                }
                super.write(b, off, len);
            }
        };
        var writer = ImageIO.getImageWritersByFormatName(format).next();
        try (var stream = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(stream);
            var params = writer.getDefaultWriteParam();
            if (format.equals("jpeg")) {
                params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                params.setCompressionQuality(0.95f);
            }
            writer.write(null, new IIOImage(image, null, null), params);
        } finally {
            writer.dispose();
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    // Read only the orientation tag in the first EXIF directory, bounded to its APP1 segment.
    private static int orientation(ByteBuffer data) {
        for (int pos = 2; pos + 4 <= data.limit() && data.get(pos) == (byte) 0xff; ) {
            int marker = Byte.toUnsignedInt(data.get(pos + 1));
            if (marker == 0xda) break; // start of compressed scan
            int length = data.getChar(pos + 2);
            if (length < 2 || pos + 2 + length > data.limit()) break;
            if (marker == 0xe1 && length >= 16 && data.getInt(pos + 4) == 0x45786966
                    && data.getShort(pos + 8) == 0) {
                var tiff = data.slice(pos + 10, length - 8);
                if (tiff.getChar(0) == 0x4949) tiff.order(ByteOrder.LITTLE_ENDIAN);
                else if (tiff.getChar(0) != 0x4d4d) break;
                int directory = tiff.getInt(4);
                if (tiff.getChar(2) != 42 || directory < 8 || directory > tiff.limit() - 2) break;
                int entries = tiff.getChar(directory);
                for (int i = directory + 2; entries-- > 0 && i + 12 <= tiff.limit(); i += 12) {
                    if (tiff.getChar(i) == 0x0112 && tiff.getChar(i + 2) == 3 && tiff.getInt(i + 4) == 1) {
                        return tiff.getChar(i + 8);
                    }
                }
            }
            pos += 2 + length;
        }
        return 1;
    }

    private static BufferedImage orient(BufferedImage image, int orientation) {
        int w = image.getWidth(), h = image.getHeight();
        var transform = switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, w, h);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, h);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, h, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, w);
            default -> null;
        };
        if (transform == null) return image;
        var result = new BufferedImage(orientation >= 5 ? h : w, orientation >= 5 ? w : h,
                BufferedImage.TYPE_INT_RGB);
        var graphics = result.createGraphics();
        try {
            graphics.drawImage(image, transform, null);
        } finally {
            graphics.dispose();
        }
        return result;
    }

    private static ApiException invalid() {
        return new ApiException(422, "INVALID_IMAGE", "图片为空、损坏或无法解码，请重新上传。");
    }
}
