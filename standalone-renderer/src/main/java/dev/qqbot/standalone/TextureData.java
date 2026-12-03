package dev.qqbot.standalone;

import java.awt.image.BufferedImage;

/**
 * Pre-extracted ARGB pixel buffer for fast lock-free, allocation-free triangle sampling.
 */
final class TextureData {
    final int[] argb;
    final int width;
    final int frameHeight;
    final boolean hasPartialAlpha;

    TextureData(BufferedImage image) {
        this.width = Math.max(1, image.getWidth());
        int fullHeight = Math.max(1, image.getHeight());
        this.frameHeight = fullHeight >= width && fullHeight % width == 0 ? width : fullHeight;
        this.argb = image.getRGB(0, 0, this.width, this.frameHeight, null, 0, this.width);
        boolean partial = false;
        for (int pixel : this.argb) {
            int alpha = pixel >>> 24;
            if (alpha >= 8 && alpha <= 249) {
                partial = true;
                break;
            }
        }
        this.hasPartialAlpha = partial;
    }

    int sample(double u, double v) {
        int x = (int) Math.floor((u / 16.0) * width);
        if (x < 0) x = 0;
        else if (x >= width) x = width - 1;
        int y = (int) Math.floor((v / 16.0) * frameHeight);
        if (y < 0) y = 0;
        else if (y >= frameHeight) y = frameHeight - 1;
        return argb[y * width + x];
    }
}
