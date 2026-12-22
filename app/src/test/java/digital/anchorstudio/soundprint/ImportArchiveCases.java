package digital.anchorstudio.soundprint;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Runs unchanged in the Android unit suite and on a stock JVM. */
final class ImportArchiveCases {
    private static final long MIB = 1024L * 1024;

    private static byte[] zip(String[] names, long... sizes) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] block = new byte[64 * 1024];
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            for (int i = 0; i < names.length; i++) {
                out.putNextEntry(new ZipEntry(names[i]));
                long remaining = sizes[i];
                while (remaining > 0) {
                    int count = (int) Math.min(block.length, remaining);
                    out.write(block, 0, count);
                    remaining -= count;
                }
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static long expand(byte[] zip) throws IOException {
        long actual = 0;
        try (BoundedZipReader in = new BoundedZipReader(new ByteArrayInputStream(zip), () -> {})) {
            ZipEntry entry;
            while ((entry = in.nextEntry()) != null) {
                actual += in.copyEntry(entry.getName().endsWith(".mp3")
                        ? java.io.OutputStream.nullOutputStream() : null);
            }
        }
        return actual;
    }

    private static void rejects(byte[] zip, String reason) throws IOException {
        try {
            expand(zip);
            throw new AssertionError("Accepted archive exceeding " + reason);
        } catch (IOException expected) {
            if (!expected.getMessage().contains(reason)) throw expected;
        }
    }

    static void expansionLimits() throws IOException {
        rejects(zip(new String[]{"unknown.bin"}, 250 * MIB + 1), "250 MiB");
        rejects(zip(new String[]{"album/"}, 250 * MIB + 1), "250 MiB");
        rejects(zip(new String[]{"music.mp3"}, 250 * MIB + 1), "250 MiB");
        rejects(zip(new String[]{"extra.dat", "a.mp3", "b.mp3"}, 1, 250 * MIB, 250 * MIB), "500 MiB");
        if (expand(zip(new String[]{"a.mp3", "b.bin"}, 250 * MIB, 250 * MIB)) != 500 * MIB)
            throw new AssertionError("Exact limits should be accepted");
    }

    static void entryCount() throws IOException {
        String[] names = new String[1001];
        for (int i = 0; i < names.length; i++) names[i] = i + (i % 2 == 0 ? ".bin" : "/");
        rejects(zip(names, new long[names.length]), "1,000");
        expand(zip(java.util.Arrays.copyOf(names, 1000), new long[1000]));
    }

    static void interruption() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            out.putNextEntry(new ZipEntry("unwanted.dat"));
            byte[] block = new byte[1024 * 1024];
            new Random(42).nextBytes(block);
            out.write(block);
        }
        ByteArrayInputStream source = new ByteArrayInputStream(bytes.toByteArray());
        AtomicInteger polls = new AtomicInteger();
        try (BoundedZipReader in = new BoundedZipReader(source, () -> {
            if (polls.incrementAndGet() == 4) throw new CancellationException();
        })) {
            in.nextEntry();
            try {
                in.nextEntry();
                throw new AssertionError("Advancing drained an unmetered entry");
            } catch (IllegalStateException expected) {
                if (!expected.getMessage().contains("Unfinished")) throw expected;
            }
            in.copyEntry(null);
            throw new AssertionError("Ignored cancellation");
        } catch (CancellationException expected) {
            if (source.available() < MIB / 2) throw new AssertionError("Drained after cancellation");
        }
    }

    public static void main(String[] args) throws IOException {
        expansionLimits();
        entryCount();
        interruption();
        System.out.println("ZIP expansion, entry count and interruption passed");
    }
}
