package digital.anchorstudio.soundprint;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One-based union-find for duplicate and cleanup groups. Keep at most 256 KiB
 * of parents per graph, even for a single connected component of any size.
 * This is disposable scratch data. No track names, URIs or IDs leave SQLite.
 */
final class TwinSenseComponents implements Closeable {
    private static final int PAGE = 4096;
    private final Map<Integer, ByteBuffer> pages = new LinkedHashMap<>(64, .75f, true);
    private final RandomAccessFile disk;

    TwinSenseComponents(File scratch) throws IOException {
        disk = new RandomAccessFile(scratch, "rw");
        disk.setLength(0);
    }

    private ByteBuffer page(int id) throws IOException {
        if (id <= 0) throw new IllegalArgumentException("Invalid TwinSense node");
        int number = id / (PAGE / 4);
        ByteBuffer page = pages.get(number);
        if (page != null) return page;
        if (pages.size() == 64) {
            int victim = pages.keySet().iterator().next();
            disk.seek((long) victim * PAGE);
            disk.write(pages.remove(victim).array());
        }
        page = ByteBuffer.allocate(PAGE);
        long offset = (long) number * PAGE;
        if (offset < disk.length()) {
            disk.seek(offset);
            disk.readFully(page.array());
        }
        pages.put(number, page);
        return page;
    }

    private int get(int id) throws IOException { return page(id).getInt((id % (PAGE / 4)) * 4); }

    private void set(int id, int parent) throws IOException {
        page(id).putInt((id % (PAGE / 4)) * 4, parent);
    }

    int root(int id) throws IOException {
        int current = id;
        while (get(current) > 0) current = get(current);
        if (id != current) set(id, current);
        return current;
    }

    void union(int first, int second) throws IOException {
        int a = root(first), b = root(second);
        if (a == b) return;
        // Roots encode 1 - size. Zero-filled pages are already valid singleton sets.
        int sizeA = get(a), sizeB = get(b);
        int root = sizeA <= sizeB ? a : b;
        set(root, sizeA + sizeB - 1);
        set(root == a ? b : a, root);
    }

    @Override public void close() throws IOException { disk.close(); }
}
