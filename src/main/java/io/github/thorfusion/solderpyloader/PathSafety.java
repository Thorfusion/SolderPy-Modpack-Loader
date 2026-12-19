package io.github.thorfusion.solderpyloader;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;
import java.util.regex.Pattern;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class PathSafety {
    private static final Pattern DEVICE = Pattern.compile(
        "(?i)(?:con|prn|aux|nul|conin\\$|conout\\$|com[0-9¹²³]|lpt[0-9¹²³]) *(?:\\..*)?");
    private static final Pattern FORBIDDEN = Pattern.compile("[\\p{Cntrl}:*?\"<>|]");

    static String normalizeRelative(String input, boolean allowRoot) {
        require(input != null, "Missing file path");
        if (allowRoot && (input.isEmpty() || input.equals("."))) return "";
        String path = input.replace('\\', '/');
        require(path.length() <= 4096 && !FORBIDDEN.matcher(path).find(), "Invalid file path");
        for (String part : path.split("/", -1)) {
            require(!part.isEmpty() && part.length() <= 255 && !part.endsWith(".")
                && !part.endsWith(" ") && !DEVICE.matcher(part).matches(), "Unsafe path " + path);
        }
        return path;
    }

    static String key(String path) {
        return path.toLowerCase(Locale.ROOT);
    }

    // Check existing parents too. A normalized path can still cross a directory link.
    static Path resolve(Path root, String relative) throws IOException {
        Path file = root;
        for (String part : normalizeRelative(relative, false).split("/")) {
            file = file.resolve(part);
            try {
                BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
                require(!attrs.isSymbolicLink() && !attrs.isOther(), "Unsupported link at " + relative);
            } catch (NoSuchFileException absent) {
                return root.resolve(relative.replace('\\', '/'));
            }
        }
        return file;
    }

    static URI url(String value) {
        try {
            URI uri = new URI(value == null ? "" : value);
            String host = uri.getHost();
            require(host != null && uri.getUserInfo() == null && uri.getFragment() == null,
                "Expected an absolute URL without credentials or fragments");
            boolean local = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host)
                || "[::1]".equals(host) || "[0:0:0:0:0:0:0:1]".equals(host);
            require("https".equalsIgnoreCase(uri.getScheme())
                || (local && "http".equalsIgnoreCase(uri.getScheme())), "HTTPS is required outside loopback");
            return uri;
        } catch (URISyntaxException e) {
            throw new LoaderException("Invalid URL");
        }
    }
}
