package io.github.thorfusion.solderpyloader;

// Each worker publishes one step at a time. Swing samples it without queuing an event per buffer or file.
final class PackageProgress {
    final String name;
    volatile Step current;
    volatile boolean complete;

    PackageProgress(String name) {
        this.name = name;
    }

    Step download(long total, long offset) {
        return current = new Step("Downloading " + name, total, offset, new Rate(offset));
    }

    Step verify(long size) {
        return current = new Step("Verifying " + name, size, 0, null);
    }

    Step extract(int files) {
        return current = new Step("Extracting " + name, files, 0, null);
    }

    void copy() {
        current = new Step("Copying " + name, -1, 0, null);
    }

    static final class Step {
        final String title;
        final long total;
        volatile long done;
        final Rate rate;

        Step(String title, long total, long offset, Rate rate) {
            this.title = title;
            this.total = total;
            done = offset;
            this.rate = rate;
        }
    }

    static final class Rate {
        private long bytes;
        private long time = System.nanoTime();

        Rate(long bytes) {
            this.bytes = bytes;
        }

        long sample(long current) {
            long now = System.nanoTime();
            if (now - time < 10_000_000L) return 0;
            long speed = (long) ((current - bytes) * 1e9 / (now - time));
            time = now;
            bytes = current;
            return speed;
        }
    }
}
