package digital.anchorstudio.soundprint;

import java.util.Arrays;
import java.util.List;

/** Per-window evidence only. No waveform survives the decoder callback. */
final class ClapSectionWeight {
    final boolean edge;
    final double levelDb;
    final float music, noise;

    ClapSectionWeight(boolean edge, float[] pcm, float music, float noise) {
        this.edge = edge;
        this.music = music;
        this.noise = noise;
        double sum = 0, squares = 0;
        for (double value : pcm) {
            sum += value;
            squares += value * value;
        }
        double mean = sum / pcm.length;
        levelDb = 10 * Math.log10(Math.max(1e-12, squares / pcm.length - mean * mean));
    }

    // Use two or more convincing interior passages. A lone loud passage,
    // silence, or a track made entirely of noise cannot establish a baseline.
    static double reference(List<ClapSectionWeight> sections, float threshold) {
        double[] levels = new double[sections.size()];
        int n = 0;
        for (ClapSectionWeight s : sections) {
            if (!s.edge && s.music >= threshold && s.music - s.noise > .02f) levels[n++] = s.levelDb;
        }
        if (n < 2) return Double.NaN;
        Arrays.sort(levels, 0, n);
        return (levels[(n - 1) / 2] + levels[n / 2]) / 2;
    }

    int effectiveSamples(int samples, double reference, float threshold) {
        if (!edge || !Double.isFinite(reference)) return samples;
        // A quiet passage alone is not evidence of non-music. Require a
        // competing noise control or weak music affinity and a large level drop.
        boolean weak = music < threshold && music - noise < .04f && levelDb <= reference - 9;
        return noise >= music || weak ? Math.max(1, samples / 10) : samples;
    }
}
