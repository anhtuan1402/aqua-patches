package dev.coloros17.gboard.extension.stickers;

import java.util.Arrays;

/** Image-specific foreground/background Gaussian mixtures with edge-aware label propagation. */
final class SubjectMask {
    private static final int K = 6;
    private final double[][] means = new double[K][3], variance = new double[K][3];
    private final double[] cost = new double[K];
    private final int[] counts = new int[K];

    private static int channel(int color, int d) { return (color >>> (8*d)) & 255; }

    private double distance(int color, int k) {
        double total = 0;
        for (int d = 0; d < 3; d++) {
            double diff = channel(color, d) - means[k][d];
            total += diff * diff;
        }
        return total;
    }

    private void fit(int[] pixels, boolean[] mask, boolean foreground) {
        int[] samples = new int[pixels.length];
        int n = 0;
        for (int i = 0; i < pixels.length; i++)
            if (mask[i] == foreground) samples[n++] = pixels[i];
        if (n == 0) return;
        double[] closest = new double[n];
        Arrays.fill(closest, Double.MAX_VALUE);
        int seed = n / 2;
        for (int k = 0; k < K; k++) {
            for (int d = 0; d < 3; d++) means[k][d] = channel(samples[seed], d);
            seed = 0;
            for (int i = 0; i < n; i++) {
                closest[i] = Math.min(closest[i], distance(samples[i], k));
                if (closest[i] > closest[seed]) seed = i;
            }
        }
        for (int step = 0; step < 5; step++) {
            double[][] sum = new double[K][3], square = new double[K][3];
            Arrays.fill(counts, 0);
            for (int i = 0; i < n; i++) {
                int k = 0;
                double best = Double.MAX_VALUE;
                for (int j = 0; j < K; j++) {
                    double score = distance(samples[i], j);
                    if (score < best) { k = j; best = score; }
                }
                counts[k]++;
                for (int d = 0; d < 3; d++) {
                    int v = channel(samples[i], d);
                    sum[k][d] += v;
                    square[k][d] += v * v;
                }
            }
            for (int k = 0; k < K; k++) {
                if (counts[k] == 0) continue;
                cost[k] = -2 * Math.log((double) counts[k] / n);
                for (int d = 0; d < 3; d++) {
                    double m = means[k][d] = sum[k][d] / counts[k];
                    variance[k][d] = Math.max(100, square[k][d] / counts[k] - m * m);
                    cost[k] += Math.log(variance[k][d]);
                }
            }
        }
    }

    private double score(int color) {
        double best = Double.MAX_VALUE;
        for (int k = 0; k < K; k++) {
            if (counts[k] == 0) continue;
            double value = cost[k];
            for (int d = 0; d < 3; d++) {
                double delta = channel(color, d) - means[k][d];
                value += delta * delta / variance[k][d];
            }
            best = Math.min(value, best);
        }
        return best;
    }

    private static float link(int a, int b) {
        int sum = 0;
        for (int d = 0; d < 3; d++) {
            int diff = channel(a, d) - channel(b, d);
            sum += diff * diff;
        }
        return (float) (1.35 * Math.exp(-sum / 1650.0));
    }

    // Caller supplies a thumbnail at most 192 pixels on the long side.
    static byte[] classify(int[] pixels, int w, int h) {
        int n = pixels.length;
        if (w < 4 || h < 4 || n != w*h) return null;
        SubjectMask fg = new SubjectMask(), bg = new SubjectMask();
        boolean[] mask = new boolean[n];
        float[] right = new float[n], down = new float[n], prior = new float[n], unary = new float[n];
        for (int i = 0; i < n; i++) {
            int x = i % w, y = i / w;
            double dx = (2.0 * x + 1) / w - 1, dy = (2.0 * y + 1) / h - 1;
            double r = dx*dx + dy*dy;
            mask[i] = r < 0.58;
            prior[i] = (float) (1.25 - 3.5*r);
            if (x + 1 < w) right[i] = link(pixels[i], pixels[i+1]);
            if (y + 1 < h) down[i] = link(pixels[i], pixels[i+w]);
        }
        for (int pass = 0; pass < 3; pass++) {
            fg.fit(pixels, mask, true);
            bg.fit(pixels, mask, false);
            int distinct = 0;
            for (int i = 0; i < n; i++) {
                double evidence = (bg.score(pixels[i]) - fg.score(pixels[i])) / 2;
                if (evidence > 2) distinct++;
                unary[i] = prior[i] + (float) Math.max(-12, Math.min(12, evidence));
                mask[i] = unary[i] > 0;
            }
            if (distinct < Math.max(3, n / 200)) return null;
            for (int scan = 0; scan < 6; scan++) {
                for (int j = 0; j < n; j++) {
                    int i = scan % 2 == 0 ? j : n - 1 - j;
                    float value = unary[i];
                    if (i % w != 0) value += mask[i-1] ? right[i-1] : -right[i-1];
                    if (i % w != w-1) value += mask[i+1] ? right[i] : -right[i];
                    if (i >= w) value += mask[i-w] ? down[i-w] : -down[i-w];
                    if (i+w < n) value += mask[i+w] ? down[i] : -down[i];
                    mask[i] = value > 0;
                }
            }
            int kept = 0;
            for (boolean b : mask) if (b) kept++;
            if (kept < n * .01 || kept > n * .98) return null;
        }
        byte[] result = new byte[n];
        for (int i = 0; i < n; i++) if (mask[i]) result[i] = (byte)255;
        return result;
    }
}
