package dev.qqbot.standalone;

import java.util.stream.IntStream;

/**
 * Post-processes an ARGB silhouette mask (0 = empty, non-zero = 0xFFRRGGBB) into a
 * two-layer luminous contour glow (anti-aliased Euclidean boundary core + tunable
 * 2-iteration sliding-window outer halo) and composites it over the destination ARGB framebuffer.
 */
final class BlockOutlineCompositor {
    static final float DEFAULT_THICKNESS = 1.0f;
    static final float MIN_THICKNESS = 0.5f;
    static final float MAX_THICKNESS = 5.0f;
    static final float DEFAULT_SPREAD = 3.0f;
    static final float MIN_SPREAD = 0.0f;
    static final float MAX_SPREAD = 20.0f;
    private static final int PARALLEL_PIXEL_THRESHOLD = 65_536;

    private BlockOutlineCompositor() {
    }

    static float clampThickness(float value) {
        if (!Float.isFinite(value)) {
            return DEFAULT_THICKNESS;
        }
        return Math.max(MIN_THICKNESS, Math.min(MAX_THICKNESS, value));
    }

    static float clampSpread(float value) {
        if (!Float.isFinite(value)) {
            return DEFAULT_SPREAD;
        }
        return Math.max(MIN_SPREAD, Math.min(MAX_SPREAD, value));
    }

    static void composite(int[] pixels, int[] silhouette, int width, int height, boolean transparentBackground) {
        composite(pixels, silhouette, width, height, transparentBackground, false, DEFAULT_THICKNESS, DEFAULT_SPREAD);
    }

    static void composite(int[] pixels, int[] silhouette, int width, int height,
                          boolean transparentBackground, boolean wholeSilhouette) {
        composite(pixels, silhouette, width, height, transparentBackground, wholeSilhouette, DEFAULT_THICKNESS, DEFAULT_SPREAD);
    }

    static void composite(int[] pixels, int[] silhouette, int width, int height,
                          boolean transparentBackground, boolean wholeSilhouette,
                          float thickness, float spread) {
        if (pixels == null || silhouette == null || width <= 0 || height <= 0) {
            return;
        }
        int total = width * height;
        if (pixels.length < total || silhouette.length < total) {
            return;
        }

        int[] effectiveSilhouette = wholeSilhouette
                ? fillEnclosedHolesCopy(silhouette, width, height)
                : silhouette;

        // Step 1: 1px outer boundary extraction (keeps interior schematic pixels untouched),
        // plus color-divide boundary when adjacent rule colors meet, and canvas-border fallback.
        int[] edgeColor = new int[total];
        boolean[] anyEdge = {false};
        boolean parallel = total >= PARALLEL_PIXEL_THRESHOLD;

        runBands(height, parallel, (yStart, yEnd) -> {
            boolean localHit = false;
            for (int y = yStart; y < yEnd; y++) {
                int row = y * width;
                for (int x = 0; x < width; x++) {
                    int idx = row + x;
                    int center = effectiveSilhouette[idx];
                    int left = x > 0 ? effectiveSilhouette[idx - 1] : 0;
                    int right = x + 1 < width ? effectiveSilhouette[idx + 1] : 0;
                    int up = y > 0 ? effectiveSilhouette[idx - width] : 0;
                    int down = y + 1 < height ? effectiveSilhouette[idx + width] : 0;

                    if (center != 0) {
                        boolean colorDivide = (left != 0 && left != center)
                                || (right != 0 && right != center)
                                || (up != 0 && up != center)
                                || (down != 0 && down != center);
                        boolean canvasBorder = x == 0 || x == width - 1 || y == 0 || y == height - 1;
                        if (colorDivide || canvasBorder) {
                            edgeColor[idx] = 0xFF000000 | (center & 0xFFFFFF);
                            localHit = true;
                        }
                    } else if (left != 0 || right != 0 || up != 0 || down != 0) {
                        int sumR = 0;
                        int sumG = 0;
                        int sumB = 0;
                        int count = 0;
                        if (left != 0) {
                            sumR += (left >>> 16) & 0xFF;
                            sumG += (left >>> 8) & 0xFF;
                            sumB += left & 0xFF;
                            count++;
                        }
                        if (right != 0) {
                            sumR += (right >>> 16) & 0xFF;
                            sumG += (right >>> 8) & 0xFF;
                            sumB += right & 0xFF;
                            count++;
                        }
                        if (up != 0) {
                            sumR += (up >>> 16) & 0xFF;
                            sumG += (up >>> 8) & 0xFF;
                            sumB += up & 0xFF;
                            count++;
                        }
                        if (down != 0) {
                            sumR += (down >>> 16) & 0xFF;
                            sumG += (down >>> 8) & 0xFF;
                            sumB += down & 0xFF;
                            count++;
                        }
                        edgeColor[idx] = 0xFF000000 | ((sumR / count) << 16) | ((sumG / count) << 8) | (sumB / count);
                        localHit = true;
                    }
                }
            }
            if (localHit) {
                anyEdge[0] = true;
            }
        });

        if (!anyEdge[0]) {
            return;
        }

        // Step 2: Layer 1 - Anti-aliased Euclidean boundary core via 8SSEDT.
        float resScale = Math.max(1.0f, Math.min(width, height) / 1024.0f);
        float corePx = Math.max(0.5f, Math.min(24.0f, clampThickness(thickness) * resScale));
        int[] nearest = computeNearestEdgeSeeds(edgeColor, width, height, corePx);

        // Step 3: Layer 2 - Tight tunable outer halo (2-iteration O(N) sliding-window Gaussian approx).
        float effectiveSpread = clampSpread(spread);
        int glowRadius = effectiveSpread > 0.01f
                ? Math.max(1, Math.min(48, Math.round(effectiveSpread * resScale)))
                : 0;
        float[] haloR = null;
        float[] haloG = null;
        float[] haloB = null;
        float[] haloA = null;
        if (glowRadius > 0) {
            float[] edgeR = new float[total];
            float[] edgeG = new float[total];
            float[] edgeB = new float[total];
            float[] edgeA = new float[total];
            runBands(height, parallel, (yStart, yEnd) -> {
                for (int y = yStart; y < yEnd; y++) {
                    int row = y * width;
                    for (int x = 0; x < width; x++) {
                        int idx = row + x;
                        int c = edgeColor[idx];
                        if (c != 0) {
                            edgeR[idx] = (c >>> 16) & 0xFF;
                            edgeG[idx] = (c >>> 8) & 0xFF;
                            edgeB[idx] = c & 0xFF;
                            edgeA[idx] = 1.0f;
                        }
                    }
                }
            });

            float[] tmpR = new float[total];
            float[] tmpG = new float[total];
            float[] tmpB = new float[total];
            float[] tmpA = new float[total];
            haloR = new float[total];
            haloG = new float[total];
            haloB = new float[total];
            haloA = new float[total];
            boxBlurHorizontal(edgeR, edgeG, edgeB, edgeA, tmpR, tmpG, tmpB, tmpA, width, height, glowRadius, parallel);
            boxBlurVertical(tmpR, tmpG, tmpB, tmpA, haloR, haloG, haloB, haloA, width, height, glowRadius, parallel);
            boxBlurHorizontal(haloR, haloG, haloB, haloA, tmpR, tmpG, tmpB, tmpA, width, height, glowRadius, parallel);
            boxBlurVertical(tmpR, tmpG, tmpB, tmpA, haloR, haloG, haloB, haloA, width, height, glowRadius, parallel);
        }

        float haloDensityScale = glowRadius > 0 ? (2 * glowRadius + 1) : 0.0f;
        float innerHaloBias = wholeSilhouette ? 0.08f : 0.16f;
        float[] finalHaloR = haloR;
        float[] finalHaloG = haloG;
        float[] finalHaloB = haloB;
        float[] finalHaloA = haloA;

        // Step 4: Composite luminous halo first (screen blend on opaque bg), then crisp pure-color core on top.
        runBands(height, parallel, (yStart, yEnd) -> {
            for (int y = yStart; y < yEnd; y++) {
                int row = y * width;
                for (int x = 0; x < width; x++) {
                    int idx = row + x;
                    int rawEdge = edgeColor[idx];
                    float hA = finalHaloA != null ? finalHaloA[idx] : 0.0f;
                    int seedIdx = nearest != null ? nearest[idx] : -1;
                    if (rawEdge == 0 && hA <= 1e-4f && seedIdx < 0) {
                        continue;
                    }

                    int dst = pixels[idx];

                    if (hA > 1e-4f) {
                        float density = Math.min(1.0f, Math.max(0.0f, hA * haloDensityScale));
                        float shaped = (float) Math.pow(density, 1.45);
                        float bias = effectiveSilhouette[idx] == 0 ? 0.72f : innerHaloBias;
                        float haloAlphaF = Math.min(1.0f, shaped * bias);
                        int hAlpha = Math.min(255, Math.max(0, Math.round(haloAlphaF * 255.0f)));
                        if (hAlpha > 0) {
                            int hr = Math.min(255, Math.max(0, Math.round(finalHaloR[idx])));
                            int hg = Math.min(255, Math.max(0, Math.round(finalHaloG[idx])));
                            int hb = Math.min(255, Math.max(0, Math.round(finalHaloB[idx])));
                            if (!transparentBackground) {
                                dst = screenBlendOpaque(dst, hr, hg, hb, haloAlphaF);
                            } else {
                                int fg = (hAlpha << 24) | (hr << 16) | (hg << 8) | hb;
                                dst = compositeOver(fg, dst, hAlpha, true);
                            }
                        }
                    }

                    float coreAlphaF = 0.0f;
                    int coreColor = 0;
                    if (wholeSilhouette && effectiveSilhouette[idx] != 0 && rawEdge == 0) {
                        coreAlphaF = 0.0f;
                    } else if (corePx <= 1.0f) {
                        if (rawEdge != 0) {
                            coreAlphaF = corePx;
                            coreColor = rawEdge;
                        }
                    } else if (seedIdx >= 0) {
                        int sx = seedIdx % width;
                        int sy = seedIdx / width;
                        int dx = x - sx;
                        int dy = y - sy;
                        double dist = Math.sqrt((double) dx * dx + (double) dy * dy);
                        if (dist <= corePx - 1.0) {
                            coreAlphaF = 1.0f;
                        } else if (dist < corePx) {
                            coreAlphaF = (float) (corePx - dist);
                        }
                        if (coreAlphaF > 0.0f) {
                            coreColor = edgeColor[seedIdx];
                        }
                    }

                    int cAlpha = Math.min(255, Math.max(0, Math.round(coreAlphaF * 255.0f)));
                    if (cAlpha > 0 && coreColor != 0) {
                        int fg = (cAlpha << 24) | (coreColor & 0xFFFFFF);
                        dst = compositeOver(fg, dst, cAlpha, transparentBackground);
                    }

                    pixels[idx] = dst;
                }
            }
        });
    }

    private static int[] computeNearestEdgeSeeds(int[] edgeColor, int width, int height, float corePx) {
        if (corePx <= 1.0f) {
            return null;
        }
        int total = width * height;
        int[] nearest = new int[total];
        int maxDistSq = (int) Math.ceil((corePx + 1.0f) * (corePx + 1.0f));
        for (int i = 0; i < total; i++) {
            nearest[i] = edgeColor[i] != 0 ? i : -1;
        }
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                int idx = row + x;
                int best = nearest[idx];
                int bestDist = best >= 0 ? distSq(x, y, best, width) : Integer.MAX_VALUE;
                if (bestDist == 0) {
                    continue;
                }
                if (x > 0) {
                    int c = nearest[idx - 1];
                    if (c >= 0) {
                        int d = distSq(x, y, c, width);
                        if (d <= maxDistSq && d < bestDist) {
                            best = c;
                            bestDist = d;
                        }
                    }
                }
                if (y > 0) {
                    int upRow = row - width;
                    int c = nearest[upRow + x];
                    if (c >= 0) {
                        int d = distSq(x, y, c, width);
                        if (d <= maxDistSq && d < bestDist) {
                            best = c;
                            bestDist = d;
                        }
                    }
                    if (x > 0) {
                        c = nearest[upRow + x - 1];
                        if (c >= 0) {
                            int d = distSq(x, y, c, width);
                            if (d <= maxDistSq && d < bestDist) {
                                best = c;
                                bestDist = d;
                            }
                        }
                    }
                    if (x + 1 < width) {
                        c = nearest[upRow + x + 1];
                        if (c >= 0) {
                            int d = distSq(x, y, c, width);
                            if (d <= maxDistSq && d < bestDist) {
                                best = c;
                                bestDist = d;
                            }
                        }
                    }
                }
                nearest[idx] = best;
            }
        }
        for (int y = height - 1; y >= 0; y--) {
            int row = y * width;
            for (int x = width - 1; x >= 0; x--) {
                int idx = row + x;
                int best = nearest[idx];
                int bestDist = best >= 0 ? distSq(x, y, best, width) : Integer.MAX_VALUE;
                if (bestDist == 0) {
                    continue;
                }
                if (x + 1 < width) {
                    int c = nearest[idx + 1];
                    if (c >= 0) {
                        int d = distSq(x, y, c, width);
                        if (d <= maxDistSq && d < bestDist) {
                            best = c;
                            bestDist = d;
                        }
                    }
                }
                if (y + 1 < height) {
                    int downRow = row + width;
                    int c = nearest[downRow + x];
                    if (c >= 0) {
                        int d = distSq(x, y, c, width);
                        if (d <= maxDistSq && d < bestDist) {
                            best = c;
                            bestDist = d;
                        }
                    }
                    if (x + 1 < width) {
                        c = nearest[downRow + x + 1];
                        if (c >= 0) {
                            int d = distSq(x, y, c, width);
                            if (d <= maxDistSq && d < bestDist) {
                                best = c;
                                bestDist = d;
                            }
                        }
                    }
                    if (x > 0) {
                        c = nearest[downRow + x - 1];
                        if (c >= 0) {
                            int d = distSq(x, y, c, width);
                            if (d <= maxDistSq && d < bestDist) {
                                best = c;
                                bestDist = d;
                            }
                        }
                    }
                }
                nearest[idx] = best;
            }
        }
        return nearest;
    }

    private static int[] fillEnclosedHolesCopy(int[] silhouette, int width, int height) {
        int total = width * height;
        int[] filled = silhouette.clone();
        int fillColor = 0;
        for (int i = 0; i < total; i++) {
            if (filled[i] != 0) {
                fillColor = 0xFF000000 | (filled[i] & 0xFFFFFF);
                break;
            }
        }
        if (fillColor == 0) {
            return filled;
        }
        boolean[] exterior = new boolean[total];
        int[] queue = new int[total];
        int head = 0;
        int tail = 0;
        for (int x = 0; x < width; x++) {
            int top = x;
            if (filled[top] == 0 && !exterior[top]) {
                exterior[top] = true;
                queue[tail++] = top;
            }
            int bottom = (height - 1) * width + x;
            if (filled[bottom] == 0 && !exterior[bottom]) {
                exterior[bottom] = true;
                queue[tail++] = bottom;
            }
        }
        for (int y = 1; y < height - 1; y++) {
            int left = y * width;
            if (filled[left] == 0 && !exterior[left]) {
                exterior[left] = true;
                queue[tail++] = left;
            }
            int right = left + width - 1;
            if (filled[right] == 0 && !exterior[right]) {
                exterior[right] = true;
                queue[tail++] = right;
            }
        }
        while (head < tail) {
            int idx = queue[head++];
            int x = idx % width;
            int y = idx / width;
            if (x > 0) {
                int n = idx - 1;
                if (!exterior[n] && filled[n] == 0 && !isSinglePixelPinhole(filled, n, x - 1, y, width, height)) {
                    exterior[n] = true;
                    queue[tail++] = n;
                }
            }
            if (x + 1 < width) {
                int n = idx + 1;
                if (!exterior[n] && filled[n] == 0 && !isSinglePixelPinhole(filled, n, x + 1, y, width, height)) {
                    exterior[n] = true;
                    queue[tail++] = n;
                }
            }
            if (y > 0) {
                int n = idx - width;
                if (!exterior[n] && filled[n] == 0 && !isSinglePixelPinhole(filled, n, x, y - 1, width, height)) {
                    exterior[n] = true;
                    queue[tail++] = n;
                }
            }
            if (y + 1 < height) {
                int n = idx + width;
                if (!exterior[n] && filled[n] == 0 && !isSinglePixelPinhole(filled, n, x, y + 1, width, height)) {
                    exterior[n] = true;
                    queue[tail++] = n;
                }
            }
        }
        for (int i = 0; i < total; i++) {
            if (!exterior[i] && filled[i] == 0) {
                filled[i] = fillColor;
            }
        }
        return filled;
    }

    private static boolean isSinglePixelPinhole(int[] silhouette, int idx, int x, int y, int width, int height) {
        return (x > 0 && x + 1 < width && silhouette[idx - 1] != 0 && silhouette[idx + 1] != 0)
                || (y > 0 && y + 1 < height && silhouette[idx - width] != 0 && silhouette[idx + width] != 0);
    }

    private static int distSq(int x, int y, int seedIdx, int width) {
        int sx = seedIdx % width;
        int sy = seedIdx / width;
        int dx = x - sx;
        int dy = y - sy;
        return dx * dx + dy * dy;
    }

    private static void boxBlurHorizontal(float[] inR, float[] inG, float[] inB, float[] inA,
                                          float[] outR, float[] outG, float[] outB, float[] outA,
                                          int width, int height, int radius, boolean parallel) {
        double invWindow = 1.0 / (2 * radius + 1);
        runBands(height, parallel, (yStart, yEnd) -> {
            for (int y = yStart; y < yEnd; y++) {
                int row = y * width;
                double sumR = 0.0;
                double sumG = 0.0;
                double sumB = 0.0;
                double sumA = 0.0;
                int initEnd = Math.min(width - 1, radius);
                for (int x = 0; x <= initEnd; x++) {
                    int idx = row + x;
                    double a = inA[idx];
                    if (a > 0.0) {
                        sumR += inR[idx] * a;
                        sumG += inG[idx] * a;
                        sumB += inB[idx] * a;
                        sumA += a;
                    }
                }
                for (int x = 0; x < width; x++) {
                    int outIdx = row + x;
                    if (sumA > 1e-6) {
                        outR[outIdx] = (float) (sumR / sumA);
                        outG[outIdx] = (float) (sumG / sumA);
                        outB[outIdx] = (float) (sumB / sumA);
                        outA[outIdx] = (float) (sumA * invWindow);
                    } else {
                        outR[outIdx] = 0.0f;
                        outG[outIdx] = 0.0f;
                        outB[outIdx] = 0.0f;
                        outA[outIdx] = 0.0f;
                    }
                    int removeX = x - radius;
                    if (removeX >= 0) {
                        int rIdx = row + removeX;
                        double ra = inA[rIdx];
                        if (ra > 0.0) {
                            sumR -= inR[rIdx] * ra;
                            sumG -= inG[rIdx] * ra;
                            sumB -= inB[rIdx] * ra;
                            sumA -= ra;
                        }
                    }
                    int addX = x + radius + 1;
                    if (addX < width) {
                        int aIdx = row + addX;
                        double aa = inA[aIdx];
                        if (aa > 0.0) {
                            sumR += inR[aIdx] * aa;
                            sumG += inG[aIdx] * aa;
                            sumB += inB[aIdx] * aa;
                            sumA += aa;
                        }
                    }
                }
            }
        });
    }

    private static void boxBlurVertical(float[] inR, float[] inG, float[] inB, float[] inA,
                                        float[] outR, float[] outG, float[] outB, float[] outA,
                                        int width, int height, int radius, boolean parallel) {
        double invWindow = 1.0 / (2 * radius + 1);
        runBands(width, parallel, (xStart, xEnd) -> {
            for (int x = xStart; x < xEnd; x++) {
                double sumR = 0.0;
                double sumG = 0.0;
                double sumB = 0.0;
                double sumA = 0.0;
                int initEnd = Math.min(height - 1, radius);
                for (int y = 0; y <= initEnd; y++) {
                    int idx = y * width + x;
                    double a = inA[idx];
                    if (a > 0.0) {
                        sumR += inR[idx] * a;
                        sumG += inG[idx] * a;
                        sumB += inB[idx] * a;
                        sumA += a;
                    }
                }
                for (int y = 0; y < height; y++) {
                    int outIdx = y * width + x;
                    if (sumA > 1e-6) {
                        outR[outIdx] = (float) (sumR / sumA);
                        outG[outIdx] = (float) (sumG / sumA);
                        outB[outIdx] = (float) (sumB / sumA);
                        outA[outIdx] = (float) (sumA * invWindow);
                    } else {
                        outR[outIdx] = 0.0f;
                        outG[outIdx] = 0.0f;
                        outB[outIdx] = 0.0f;
                        outA[outIdx] = 0.0f;
                    }
                    int removeY = y - radius;
                    if (removeY >= 0) {
                        int rIdx = removeY * width + x;
                        double ra = inA[rIdx];
                        if (ra > 0.0) {
                            sumR -= inR[rIdx] * ra;
                            sumG -= inG[rIdx] * ra;
                            sumB -= inB[rIdx] * ra;
                            sumA -= ra;
                        }
                    }
                    int addY = y + radius + 1;
                    if (addY < height) {
                        int aIdx = addY * width + x;
                        double aa = inA[aIdx];
                        if (aa > 0.0) {
                            sumR += inR[aIdx] * aa;
                            sumG += inG[aIdx] * aa;
                            sumB += inB[aIdx] * aa;
                            sumA += aa;
                        }
                    }
                }
            }
        });
    }

    private static int screenBlendOpaque(int bg, int fgR, int fgG, int fgB, float strength) {
        int bgR = (bg >>> 16) & 0xFF;
        int bgG = (bg >>> 8) & 0xFF;
        int bgB = bg & 0xFF;
        int sr = Math.min(255, bgR + Math.round((255 - bgR) * (fgR / 255.0f) * strength));
        int sg = Math.min(255, bgG + Math.round((255 - bgG) * (fgG / 255.0f) * strength));
        int sb = Math.min(255, bgB + Math.round((255 - bgB) * (fgB / 255.0f) * strength));
        return 0xFF000000 | (sr << 16) | (sg << 8) | sb;
    }

    private static int compositeOver(int fg, int bg, int alpha, boolean transparentBackground) {
        if (alpha >= 254) {
            return 0xFF000000 | (fg & 0xFFFFFF);
        }
        int bgAlpha = bg >>> 24;
        if (bgAlpha == 0) {
            return transparentBackground ? fg : 0xFF000000 | (fg & 0xFFFFFF);
        }
        int inv = 255 - alpha;
        if (!transparentBackground || bgAlpha >= 254) {
            int r = (((fg >>> 16) & 0xFF) * alpha + ((bg >>> 16) & 0xFF) * inv + 127) / 255;
            int g = (((fg >>> 8) & 0xFF) * alpha + ((bg >>> 8) & 0xFF) * inv + 127) / 255;
            int b = ((fg & 0xFF) * alpha + (bg & 0xFF) * inv + 127) / 255;
            return 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        int numAlpha = alpha * 255 + bgAlpha * inv;
        int outAlpha = (numAlpha + 127) / 255;
        if (outAlpha <= 0 || numAlpha <= 0) {
            return 0;
        }
        int half = numAlpha / 2;
        int r = (((fg >>> 16) & 0xFF) * alpha * 255 + ((bg >>> 16) & 0xFF) * bgAlpha * inv + half) / numAlpha;
        int g = (((fg >>> 8) & 0xFF) * alpha * 255 + ((bg >>> 8) & 0xFF) * bgAlpha * inv + half) / numAlpha;
        int b = ((fg & 0xFF) * alpha * 255 + (bg & 0xFF) * bgAlpha * inv + half) / numAlpha;
        return (Math.min(255, outAlpha) << 24)
                | (Math.min(255, r) << 16)
                | (Math.min(255, g) << 8)
                | Math.min(255, b);
    }

    @FunctionalInterface
    private interface RunnableIntRange {
        void run(int start, int end);
    }

    private static void runBands(int length, boolean parallel, RunnableIntRange task) {
        if (!parallel || length < 2) {
            task.run(0, length);
            return;
        }
        int bands = Math.min(length, Math.max(2, Runtime.getRuntime().availableProcessors() * 2));
        IntStream.range(0, bands).parallel().forEach(band -> {
            int start = band * length / bands;
            int end = (band + 1) * length / bands;
            if (start < end) {
                task.run(start, end);
            }
        });
    }
}
