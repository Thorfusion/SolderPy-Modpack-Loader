package io.github.thorfusion.solderpyloader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

final class DiskSpace {
    static final long MINIMUM_HEADROOM_BYTES = 256L << 20;
    static final long MAXIMUM_HEADROOM_BYTES = 2L << 30;

    static long add(long a, long b) {
        return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b;
    }

    static long headroom(long bytes) {
        return Math.max(MINIMUM_HEADROOM_BYTES, Math.min(MAXIMUM_HEADROOM_BYTES, bytes / 10));
    }

    static void check(Path path, long bytes, String action) throws IOException {
        if (bytes > 0) require(Files.getFileStore(path).getUsableSpace(), bytes, path.toString(), action);
    }

    static void require(long available, long payload, String volume, String action) {
        long needed = add(payload, headroom(payload));
        if (available < needed) {
            throw new LoaderException("Not enough disk space to " + action + " on " + volume
                + ". Need " + size(needed) + ", available " + size(available)
                + ". Free at least " + size(needed - available) + ".");
        }
    }

    static String size(long n) {
        if (n < 1024) return n + " B";
        if (n < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KiB", n / 1024.0);
        return String.format(Locale.ROOT, "%.1f MiB", n / 1048576.0);
    }
}
