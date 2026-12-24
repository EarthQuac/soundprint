package digital.anchorstudio.soundprint;

import digital.anchorstudio.soundprint.TwinSenseCandidates.Entry;
import digital.anchorstudio.soundprint.TwinSenseCandidates.Row;
import digital.anchorstudio.soundprint.TwinSenseCandidates.Pages;
import java.io.File;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CancellationException;

/** Runnable unchanged on a JVM with -Xmx16m as well as from the JUnit suite. */
public final class TwinSenseStress {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    // Dense groups cross both 100-row query boundaries and group boundaries.
    // Only the current page of synthetic tracks exists in memory.
    static void stress(int tracks) {
        final int group = 125;
        final int pageSize = 100;
        Pages source = (audio, cursor) -> {
            check(!audio);
            ArrayList<Entry> entries = new ArrayList<>();
            int start = cursor == null ? 0 : Integer.parseInt(cursor.row.id) + 1;
            for (int i = start; i < Math.min(tracks, start + pageSize); i++) {
                String id = Integer.toString(i);
                String title = "group" + (i / group);
                entries.add(new Entry("n" + title, new Row(id, null, null, null, title, "", 0, null)));
            }
            return entries;
        };
        int expected = tracks * (group - 1) / 2;
        check(TwinSenseCandidates.walk(source, false, () -> {}, null) == expected);
        // Test oracle only, one bit per unique expected pair.
        BitSet seen = new BitSet(expected);
        long actual = TwinSenseCandidates.walk(source, false, () -> {}, (a, b, sampled) -> {
            int left = Integer.parseInt(a), right = Integer.parseInt(b);
            check(left / group == right / group && left != right && !sampled);
            int first = Math.min(left, right) % group, second = Math.max(left, right) % group;
            int slot = (left / group) * (group * (group - 1) / 2) + second * (second - 1) / 2 + first;
            check(!seen.get(slot));
            seen.set(slot);
        });
        check(actual == expected && seen.cardinality() == expected);
        System.out.println(tracks + " tracks / " + actual + " unique pairs, all present");
    }

    static void overlap() {
        List<Entry> keys = new ArrayList<>(), durations = new ArrayList<>();
        double[] same = {1, 2};
        Row[] rows = {
            new Row("a", null, "s", "h", "one", "two", 940, same),
            new Row("b", "a", "s", "h", "one", "two", 1000, same),
            new Row("c", "a", null, null, "", "", 0, null),
            new Row("d", null, null, null, "", "", 1000, same),
            new Row("e", null, null, null, "two", "", 1000, new double[]{-1,-2}),
            new Row("f", null, null, null, "", "", 1500, same)
        };
        for (Row row : rows) {
            for (String key : row.keys) keys.add(new Entry(key, row));
            if (row.duration > 0) durations.add(new Entry(Long.toString(row.duration), row));
        }
        keys.sort(Comparator.comparing((Entry e) -> e.key).thenComparing(e -> e.row.id));
        Pages source = (audio, after) -> {
            List<Entry> list = audio ? durations : keys;
            int start = after == null ? 0 : list.indexOf(after) + 1;
            return list.subList(start, Math.min(start + 2, list.size()));
        };
        List<String> expected = new ArrayList<>(List.of("ab", "ac", "ae", "be", "ad", "bd"));
        check(TwinSenseCandidates.walk(source, true, () -> {}, (a,b,s) -> {
            check(expected.remove(a+b));
            check(s == (a+b).equals("ab"));
        }) == 6);
        check(expected.isEmpty());
        int[] checks = {0};
        try {
            TwinSenseCandidates.walk(source, true, () -> {
                if (++checks[0] == 5) throw new CancellationException();
            }, null);
            throw new AssertionError("Cancellation was ignored");
        } catch (CancellationException expectedCancel) {
            check(checks[0] == 5);
        }
    }

    static void spill() throws Exception {
        File scratch = File.createTempFile("twinsense", ".tmp");
        try (TwinSenseComponents forest = new TwinSenseComponents(scratch)) {
            for (int i = 1; i <= 100_000; i++) forest.union(i, i + 2);
            for (int i = 1; i <= 100_000; i++) check(forest.root(i) == (i % 2 == 0 ? 2 : 1));
            forest.union(5, 6);
            check(forest.root(100_002) == forest.root(1));
        } finally {
            check(scratch.delete());
        }
    }

    // Synthetic duration index only. No decoder, SQLite or device performance claims.
    static void benchmarkAdvanced(int tracks) {
        final double[][] bands = new double[8][16];
        for (int i = 0; i < bands.length; i++) bands[i][i] = 1.0;
        Pages source = (audio, cursor) -> {
            if (!audio) return List.of();
            int start = cursor == null ? 0 : Integer.parseInt(cursor.row.id) + 1;
            List<Entry> page = new ArrayList<>(100);
            for (int i = start; i < Math.min(start + 100, tracks); i++) {
                long duration = 60_000L + i * 30L;
                Row row = new Row(Integer.toString(i), null, null, null, "", "", duration, bands[i % bands.length]);
                page.add(new Entry(Long.toString(duration), row));
            }
            return page;
        };
        long start = System.nanoTime();
        long count = TwinSenseCandidates.walk(source, true, () -> {}, null);
        long counted = System.nanoTime();
        long emitted = TwinSenseCandidates.walk(source, true, () -> {}, (a, b, sampled) -> {
            int i = Integer.parseInt(a), j = Integer.parseInt(b);
            check(!sampled && i != j && i % bands.length == j % bands.length);
        });
        long end = System.nanoTime();
        check(count == emitted && count > 0);
        System.out.printf("Advanced %d tracks / %d pairs: count %.1f ms, emit %.1f ms%n",
                tracks, count, (counted - start) / 1e6, (end - counted) / 1e6);
    }

    public static void main(String[] args) throws Exception {
        benchmarkAdvanced(1_000);
        for (int run = 0; run < 3; run++) benchmarkAdvanced(10_000);
        stress(10_000);
        stress(50_000);
        overlap();
        spill();
        System.out.println("Overlapping sources, audio thresholds, cancellation and component spill passed");
    }
}
