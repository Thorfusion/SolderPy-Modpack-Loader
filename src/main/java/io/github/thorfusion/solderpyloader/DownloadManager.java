package io.github.thorfusion.solderpyloader;

import io.github.thorfusion.solderpyloader.BootstrapManifest.Download;
import io.github.thorfusion.solderpyloader.BootstrapManifest.DownloadSource;
import io.github.thorfusion.solderpyloader.BootstrapManifest.Package;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class DownloadManager {
    static final class DownloadFailure extends LoaderException {
        DownloadFailure(String message) {
            super(message);
        }
    }

    private static final Pattern RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");
    private final long limit;
    private final Path cache;
    final LongAdder received = new LongAdder();

    DownloadManager(long limit, Path cache) {
        this.limit = limit;
        this.cache = cache;
    }

    long additionalBytesRequired(Collection<Package> items) {
        long total = 0;
        for (Package item : items) {
            Download file = item.download;
            long size = file.filesize == null ? limit : file.filesize;
            try {
                Path artifact = PathSafety.resolve(cache, file.md5 + ".artifact");
                if (Files.isRegularFile(artifact)) size = Math.max(0, size - Files.size(artifact));
            } catch (IOException ignored) {
                // Reserve the full size if a previous download can't be inspected.
            }
            total = DiskSpace.add(total, size);
        }
        return total;
    }

    Path download(Package item, PackageProgress progress) throws IOException {
        Download file = item.download;
        file.validate(item.name);
        require(file.filesize == null || file.filesize <= limit, item.label() + " exceeds the download limit");
        Files.createDirectories(cache);
        Path artifact = PathSafety.resolve(cache, file.md5 + ".artifact");
        if (Files.isRegularFile(artifact)) {
            long size = Files.size(artifact);
            if (size <= limit && (file.filesize == null || size == file.filesize)
                && verified(artifact, file, progress)) return artifact;
            Files.delete(artifact);
        }

        Map<String, String> sources = new LinkedHashMap<>();
        if (file.sources != null) {
            for (DownloadSource source : file.sources) {
                if (source != null && source.url != null && !source.url.equals(file.url)) {
                    sources.putIfAbsent(source.url, source.provider);
                }
            }
        }
        sources.put(file.url, "solder");
        String reason = "No valid download URL";
        for (Map.Entry<String, String> source : sources.entrySet()) {
            boolean canonical = source.getKey() != null && source.getKey().equals(file.url);
            URI uri;
            try {
                uri = PathSafety.url(source.getKey());
            } catch (LoaderException e) {
                if (canonical) throw e;
                continue;
            }
            String key = Hashes.sha256(source.getKey().getBytes(StandardCharsets.UTF_8)).substring(0, 20);
            Path partial = PathSafety.resolve(cache, file.md5 + "-" + key + ".part");
            int attempts = canonical ? 3 : 1;
            for (int attempt = 1; attempt <= attempts; attempt++) {
                if (attempt > 1) backoff(attempt);
                try {
                    transfer(uri, file, partial, progress);
                    if (!verified(partial, file, progress)) {
                        Files.delete(partial);
                        throw new LoaderException("MD5 mismatch");
                    }
                    return Files.move(partial, artifact);
                } catch (IOException | LoaderException e) {
                    String problem = e instanceof LoaderException ? e.getMessage() : e.getClass().getSimpleName();
                    reason = source.getValue() + " (" + uri.getHost() + "), attempt " + attempt + " / "
                        + attempts + ", " + problem;
                }
            }
        }
        throw new DownloadFailure("Download failed for " + item.label() + " from " + reason);
    }

    private static boolean verified(Path path, Download file, PackageProgress progress) throws IOException {
        PackageProgress.Step step = progress.verify(file.filesize == null ? Files.size(path) : file.filesize);
        return file.md5.equals(Hashes.md5(path, n -> step.done += n));
    }

    private void transfer(URI uri, Download file, Path partial, PackageProgress progress) throws IOException {
        long total = file.filesize == null ? -1 : file.filesize;
        long expected = total < 0 ? limit : total;
        long offset = Files.exists(partial) ? Files.size(partial) : 0;
        if (offset >= expected) {
            Files.deleteIfExists(partial);
            offset = 0;
        }
        progress.download(total, offset);
        HttpURLConnection connection = connect(uri, offset);
        try {
            int status = connection.getResponseCode();
            if (status == 200) {
                offset = 0;
            } else if (status == 206 || status == 416) {
                String header = connection.getHeaderField("Content-Range");
                Matcher range = RANGE.matcher(header == null ? "" : header);
                long size = range.matches() ? rangeSize(range.group(3)) : -1;
                if (status == 416 || offset == 0 || size <= offset || size > limit
                        || !String.valueOf(offset).equals(range.group(1)) || (total >= 0 && total != size)) {
                    Files.deleteIfExists(partial);
                    throw new LoaderException("Invalid download range");
                }
                total = size;
                expected = size;
            } else {
                throw new LoaderException("HTTP " + status);
            }

            long length = connection.getContentLengthLong();
            require(length < 0 || length <= expected - offset, "Download is larger than expected");
            if (total < 0 && length >= 0) total = offset + length;
            PackageProgress.Step step = progress.download(total, offset);
            long written = offset;
            try (InputStream input = connection.getInputStream();
                 OutputStream output = Files.newOutputStream(partial, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                     offset == 0 ? StandardOpenOption.TRUNCATE_EXISTING : StandardOpenOption.APPEND)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = input.read(buffer)) != -1) {
                    require(n <= expected - written, "Download exceeded the size limit");
                    output.write(buffer, 0, n);
                    written += n;
                    step.done = written;
                    received.add(n);
                }
            }
            require((length < 0 || written - offset == length) && (file.filesize == null || written == expected),
                "Incomplete download");
        } catch (LoaderException | IOException e) {
            connection.disconnect();
            throw e;
        }
    }

    private static long rangeSize(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private HttpURLConnection connect(URI uri, long offset) throws IOException {
        for (int redirects = 0; redirects <= 5; redirects++) {
            HttpURLConnection http = Http.open(uri);
            if (offset > 0) http.setRequestProperty("Range", "bytes=" + offset + "-");
            int code = http.getResponseCode();
            if (code != 301 && code != 302 && code != 303 && code != 307 && code != 308) return http;
            String location = http.getHeaderField("Location");
            http.disconnect();
            require(location != null, "Missing redirect destination");
            try {
                URI next = PathSafety.url(uri.resolve(location).toString());
                require(!"https".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(next.getScheme()),
                    "Insecure download redirect");
                uri = next;
            } catch (IllegalArgumentException e) {
                throw new LoaderException("Invalid redirect");
            }
        }
        throw new LoaderException("Too many redirects");
    }

    private static void backoff(int attempt) throws IOException {
        try {
            Thread.sleep(250L * (attempt - 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Download interrupted");
        }
    }

    void prune(Collection<Package> selected) throws IOException {
        Set<String> keep = new HashSet<>();
        for (Package item : selected) keep.add(item.download.md5 + ".artifact");
        if (Files.notExists(cache)) return;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(cache)) {
            for (Path path : files) {
                String name = path.getFileName().toString();
                if (!keep.contains(name) && name.matches("[0-9a-f]{32}(?:\\.artifact|-[0-9a-f]{20}\\.part)")
                        && Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }
}
