package digital.anchorstudio.soundprint;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * One expansion budget per archive. ZipInputStream.closeEntry() and getNextEntry()
 * can silently inflate the rest of the current entry. Only permit advancing after
 * a metered read to EOF, including directory bodies and unsupported file types.
 */
final class BoundedZipReader implements Closeable {
    static final int MAX_ENTRIES = 1_000;
    static final long MAX_ENTRY_BYTES = 250L * 1024 * 1024;
    static final long MAX_TOTAL_BYTES = 500L * 1024 * 1024;

    private final ZipInputStream stream;
    private final byte[] buffer = new byte[64 * 1024];
    private final Runnable checkActive;
    private int entries;
    private long total;
    private boolean reading;

    BoundedZipReader(InputStream source, Runnable checkActive) {
        this.stream = new ZipInputStream(source);
        this.checkActive = checkActive;
    }

    ZipEntry nextEntry() throws IOException {
        if (reading) throw new IllegalStateException("Unfinished ZIP entry.");
        checkActive.run();
        ZipEntry entry = stream.getNextEntry();
        if (entry != null) {
            reading = true;
            if (++entries > MAX_ENTRIES) {
                throw new IOException("This ZIP contains more than 1,000 entries.");
            }
            // Declared sizes are only a fast rejection. Streaming entries may omit
            // them entirely, so every expanded byte is also checked below.
            if (entry.getSize() >= 0) checkSize(entry.getSize());
        }
        return entry;
    }

    /** A null destination discards bytes through the exact same guarded path. */
    long copyEntry(OutputStream destination) throws IOException {
        if (!reading) throw new IllegalStateException("No open ZIP entry.");
        long bytes = 0;
        long available = Math.min(MAX_ENTRY_BYTES, MAX_TOTAL_BYTES - total);
        for (;;) {
            checkActive.run();
            // One extra byte distinguishes EOF at the exact limit from overflow.
            int length = (int) Math.min(buffer.length, available - bytes + 1);
            int count = stream.read(buffer, 0, length);
            if (count == -1) {
                total += bytes;
                reading = false;
                return bytes;
            }
            bytes += count;
            checkSize(bytes);
            if (destination != null) destination.write(buffer, 0, count);
        }
    }

    private void checkSize(long bytes) throws IOException {
        if (bytes > MAX_ENTRY_BYTES) throw new IOException("A ZIP entry exceeds 250 MiB expanded.");
        if (bytes > MAX_TOTAL_BYTES - total) throw new IOException("This ZIP exceeds 500 MiB expanded.");
    }

    @Override public void close() throws IOException {
        // Aborting must never closeEntry() first. That would resume an oversized
        // or cancelled inflation outside the budget.
        stream.close();
    }
}
