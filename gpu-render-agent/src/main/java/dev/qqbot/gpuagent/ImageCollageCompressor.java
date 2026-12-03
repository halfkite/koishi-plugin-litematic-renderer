package dev.qqbot.gpuagent;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;

/**
 * Compresses oversized stitched collage images so they fit within platform limits
 * (e.g. Official QQ's 10 MB upload cap -> strictly below 9.8 MiB).
 */
final class ImageCollageCompressor {
    /** 9.8 MiB trigger threshold (10,276,044 bytes); output target is strictly < 9.8 MiB. */
    static final int OFFICIAL_QQ_TRIGGER_BYTES = (int) Math.floor(9.8 * 1024 * 1024);
    static final int OFFICIAL_QQ_TARGET_BYTES = OFFICIAL_QQ_TRIGGER_BYTES - 1;
    private static final float[] OPAQUE_JPEG_QUALITIES = {0.95f, 0.90f, 0.85f, 0.78f, 0.70f, 0.60f};
    private static final float[] SCALED_JPEG_QUALITIES = {0.85f, 0.75f, 0.65f, 0.55f};
    private static final int MIN_SCALED_DIMENSION = 64;

    private ImageCollageCompressor() {}

    record CompressedImage(byte[] bytes, String format, boolean compressed, int width, int height) {}

    /**
     * Compresses {@code originalBytes} below {@code targetMaxBytes} for direct QQ / OneBot upload.
     * Opaque images try high-quality JPEG first before iterative downscaling; transparent images
     * try deflate-9 / downscaled PNG first, falling back to JPEG over black only if PNG scaling cannot fit.
     */
    static CompressedImage compressForQq(byte[] originalBytes, int targetMaxBytes) throws IOException {
        if (originalBytes == null || originalBytes.length <= targetMaxBytes || targetMaxBytes <= 0) {
            return new CompressedImage(originalBytes, "png", false, 0, 0);
        }
        BufferedImage source = decode(originalBytes);
        boolean transparent = hasTransparency(source);
        if (!transparent) {
            return compressOpaqueToJpeg(source, targetMaxBytes);
        }

        CompressedImage pngAttempt = compressPngImageToLimit(source, originalBytes, targetMaxBytes, 0.45);
        if (pngAttempt != null && pngAttempt.bytes().length <= targetMaxBytes) {
            return pngAttempt;
        }
        return compressOpaqueToJpeg(flattenOverBlack(source), targetMaxBytes);
    }

    /**
     * Compresses {@code originalBytes} into a valid PNG strictly {@code <= targetMaxBytes}
     * (used by CloudConnection / Koishi protocol where consumers expect PNG magic bytes).
     */
    static CompressedImage compressPngToLimit(byte[] originalBytes, int targetMaxBytes) throws IOException {
        if (originalBytes == null || originalBytes.length <= targetMaxBytes || targetMaxBytes <= 0) {
            return new CompressedImage(originalBytes, "png", false, 0, 0);
        }
        BufferedImage source = decode(originalBytes);
        CompressedImage result = compressPngImageToLimit(source, originalBytes, targetMaxBytes, 0.05);
        if (result == null) {
            throw new IOException("无法将 PNG 拼图压缩至 " + targetMaxBytes + " 字节以内");
        }
        return result;
    }

    private static CompressedImage compressOpaqueToJpeg(BufferedImage source, int targetMaxBytes) throws IOException {
        BufferedImage rgb = toRgb(source);
        for (float quality : OPAQUE_JPEG_QUALITIES) {
            byte[] encoded = encodeJpeg(rgb, quality);
            if (encoded.length <= targetMaxBytes) {
                return new CompressedImage(encoded, "jpg", true, rgb.getWidth(), rgb.getHeight());
            }
        }

        BufferedImage current = rgb;
        byte[] best = encodeJpeg(current, SCALED_JPEG_QUALITIES[SCALED_JPEG_QUALITIES.length - 1]);
        for (int step = 0; step < 10; step++) {
            double nextScale = 0.85;
            int nextW = Math.max(MIN_SCALED_DIMENSION, (int) Math.round(current.getWidth() * nextScale));
            int nextH = Math.max(MIN_SCALED_DIMENSION, (int) Math.round(current.getHeight() * nextScale));
            if (nextW == current.getWidth() && nextH == current.getHeight()) {
                break;
            }
            BufferedImage scaled = resize(current, nextW, nextH, BufferedImage.TYPE_INT_RGB);
            if (current != rgb && current != source) {
                current.flush();
            }
            current = scaled;
            for (float quality : SCALED_JPEG_QUALITIES) {
                byte[] encoded = encodeJpeg(current, quality);
                if (encoded.length < best.length) {
                    best = encoded;
                }
                if (encoded.length <= targetMaxBytes) {
                    return new CompressedImage(encoded, "jpg", true, current.getWidth(), current.getHeight());
                }
            }
            if (nextW <= MIN_SCALED_DIMENSION && nextH <= MIN_SCALED_DIMENSION) {
                break;
            }
        }
        if (best.length <= targetMaxBytes) {
            return new CompressedImage(best, "jpg", true, current.getWidth(), current.getHeight());
        }
        throw new IOException("无法将拼图压缩至 " + targetMaxBytes + " 字节以内（当前 " + best.length + " 字节）");
    }

    private static CompressedImage compressPngImageToLimit(
            BufferedImage source, byte[] originalBytes, int targetMaxBytes, double minScale) throws IOException {
        byte[] best = encodePngMaxCompression(source);
        if (best.length <= targetMaxBytes) {
            return new CompressedImage(best, "png", true, source.getWidth(), source.getHeight());
        }
        int bestW = source.getWidth();
        int bestH = source.getHeight();
        BufferedImage current = source;
        double cumulativeScale = 1.0;
        int currentBytes = Math.min(originalBytes.length, best.length);
        int type = hasTransparency(source) ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;

        for (int step = 0; step < 10; step++) {
            double ratio = Math.sqrt((double) targetMaxBytes / Math.max(1, currentBytes)) * 0.94;
            double factor = Math.max(0.45, Math.min(0.90, ratio));
            if (cumulativeScale * factor < minScale) {
                if (minScale > 0.1 && cumulativeScale > minScale) {
                    factor = minScale / cumulativeScale;
                } else if (minScale > 0.1) {
                    break;
                }
            }
            int nextW = Math.max(MIN_SCALED_DIMENSION, (int) Math.round(current.getWidth() * factor));
            int nextH = Math.max(MIN_SCALED_DIMENSION, (int) Math.round(current.getHeight() * factor));
            if (nextW == current.getWidth() && nextH == current.getHeight()) {
                break;
            }
            cumulativeScale *= factor;
            BufferedImage scaled = resize(current, nextW, nextH, type);
            if (current != source) {
                current.flush();
            }
            current = scaled;
            byte[] encoded = encodePngMaxCompression(current);
            currentBytes = encoded.length;
            if (encoded.length < best.length) {
                best = encoded;
                bestW = current.getWidth();
                bestH = current.getHeight();
            }
            if (encoded.length <= targetMaxBytes) {
                return new CompressedImage(encoded, "png", true, current.getWidth(), current.getHeight());
            }
            if (nextW <= MIN_SCALED_DIMENSION && nextH <= MIN_SCALED_DIMENSION) {
                break;
            }
        }
        return best.length <= targetMaxBytes
                ? new CompressedImage(best, "png", true, bestW, bestH)
                : null;
    }

    private static BufferedImage decode(byte[] bytes) throws IOException {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        if (image == null) {
            throw new IOException("无法解码待压缩拼图");
        }
        return image;
    }

    private static boolean hasTransparency(BufferedImage image) {
        if (!image.getColorModel().hasAlpha()) {
            return false;
        }
        int width = image.getWidth();
        int height = image.getHeight();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if ((image.getRGB(x, y) >>> 24) < 250) {
                    return true;
                }
            }
        }
        return false;
    }

    private static BufferedImage toRgb(BufferedImage source) {
        if (source.getType() == BufferedImage.TYPE_INT_RGB) {
            return source;
        }
        return flattenOverBlack(source);
    }

    private static BufferedImage flattenOverBlack(BufferedImage source) {
        BufferedImage rgb = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = rgb.createGraphics();
        try {
            g.setColor(Color.BLACK);
            g.fillRect(0, 0, rgb.getWidth(), rgb.getHeight());
            g.drawImage(source, 0, 0, null);
        } finally {
            g.dispose();
        }
        return rgb;
    }

    private static BufferedImage resize(BufferedImage source, int width, int height, int type) {
        BufferedImage out = new BufferedImage(width, height, type);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(source, 0, 0, width, height, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static byte[] encodeJpeg(BufferedImage rgb, float quality) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        if (!writers.hasNext()) {
            throw new IOException("未找到 JPEG 图像编码器");
        }
        ImageWriter writer = writers.next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(Math.max(0.1f, Math.min(1.0f, quality)));
            }
            writer.write(null, new IIOImage(rgb, null, null), param);
            ios.flush();
            return out.toByteArray();
        } finally {
            writer.dispose();
        }
    }

    private static byte[] encodePngMaxCompression(BufferedImage image) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("png");
        if (!writers.hasNext()) {
            throw new IOException("未找到 PNG 图像编码器");
        }
        ImageWriter writer = writers.next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(0.0f);
            }
            writer.write(null, new IIOImage(image, null, null), param);
            ios.flush();
            return out.toByteArray();
        } finally {
            writer.dispose();
        }
    }
}
