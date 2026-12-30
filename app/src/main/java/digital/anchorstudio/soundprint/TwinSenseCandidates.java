package digital.anchorstudio.soundprint;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Walk two sorted pages at a time. A repeated key (including an entire library
 * with the same title) never becomes a list of pairs or even a list of members.
 * The first shared index key owns the pair. Audio emits only unowned pairs.
 */
final class TwinSenseCandidates {
    static final class Row {
        final String id, parent, sample, hash, title, file;
        final Set<String> keys = new LinkedHashSet<>(6);
        final long duration;
        final double[] bands;

        Row(String id, String parent, String sample, String hash, String title, String file,
            long duration, double[] bands) {
            this.id = id;
            this.parent = parent;
            this.sample = sample;
            this.hash = hash; this.title = title; this.file = file;
            this.duration = duration;
            this.bands = bands;
            if (sample != null) keys.add("s" + sample);
            if (hash != null) keys.add("h" + hash);
            keys.add("d" + id);
            if (parent != null) keys.add("d" + parent);
            if (!title.isEmpty()) keys.add("n" + title);
            if (!file.isEmpty()) keys.add("n" + file);
        }

        private String owner(Row other) {
            for (String key : keys) {
                if (key.charAt(0) == 'd' && !id.equals(other.parent) && !other.id.equals(parent)) continue;
                if (other.keys.contains(key)) return key;
            }
            return null;
        }
    }

    static final class Entry {
        final String key;
        final Row row;
        Entry(String key, Row row) { this.key = key; this.row = row; }
    }

    interface Pages {
        // Ordered by (key,id), strictly after cursor, numeric duration as key for audio.
        List<Entry> read(boolean audio, Entry cursor);
    }

    interface Sink { void accept(String first, String second, boolean sameSample); }

    static long walk(Pages source, boolean advanced, Runnable checkpoint, Sink sink) {
        long count = walkIndex(source, false, checkpoint, sink);
        if (advanced) count += walkIndex(source, true, checkpoint, sink);
        return count;
    }

    private static long walkIndex(Pages source, boolean audio, Runnable checkpoint, Sink sink) {
        long count = 0L;
        Entry after = null;
        while (true) {
            checkpoint.run();
            List<Entry> left = source.read(audio, after);
            if (left.isEmpty()) return count;
            after = left.get(left.size() - 1);
            List<Entry> right = left;
            while (true) {
                for (int i = 0; i < left.size(); i++) {
                    checkpoint.run();
                    Entry a = left.get(i);
                    for (int j = right == left ? i + 1 : 0; j < right.size(); j++) {
                        Entry b = right.get(j);
                        if (!compatible(a, b, audio)) break;
                        Row first = a.row, second = b.row;
                        if (first.id.compareTo(second.id) > 0) { first = b.row; second = a.row; }
                        if (first.id.equals(second.id)) continue;
                        String owner = first.owner(second);
                        if (audio) {
                            if (owner != null || coarseSimilarity(first.bands, second.bands) < 0.72) continue;
                        } else if (!a.key.equals(owner)) continue;
                        if (sink != null) {
                            sink.accept(first.id, second.id, first.sample != null && first.sample.equals(second.sample));
                        }
                        count++;
                    }
                }
                Entry last = right.get(right.size() - 1);
                if (!compatible(after, last, audio)) break;
                right = source.read(audio, last);
                if (right.isEmpty() || !compatible(after, right.get(0), audio)) break;
            }
        }
    }

    private static boolean compatible(Entry first, Entry second, boolean audio) {
        if (!audio) return first.key.equals(second.key);
        return compatibleDuration(first.row.duration, second.row.duration);
    }

    static final long MAX_INTRO_MS = 20_000L;

    // Keep the sorted index and the detailed comparison on the same duration window.
    static boolean compatibleDuration(long a, long b) {
        long longer = Math.max(a, b), shorter = Math.min(a, b);
        if (shorter <= 0) return false;
        return longer - shorter <= Math.max(longer * 0.06, Math.min(MAX_INTRO_MS, longer / 5));
    }

    static double coarseSimilarity(double[] first, double[] second) {
        if (first.length != second.length) return 0.0;
        double dot = 0, normA = 0, normB = 0;
        for (int i = 0; i < first.length; i++) {
            dot += first[i] * second[i];
            normA += first[i] * first[i];
            normB += second[i] * second[i];
        }
        if (normA <= 1e-9 || normB <= 1e-9) return 0.0;
        return Math.max(-1, Math.min(1, dot / Math.sqrt(normA * normB)));
    }
}
