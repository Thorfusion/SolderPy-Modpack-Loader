package io.github.thorfusion.solderpyloader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

final class FailureReport {
    static final String FILE_NAME = "last-error.txt";

    static String describe(Throwable error) {
        String message = error instanceof LoaderException ? error.getMessage()
            : "Could not start the modpack (" + error.getClass().getSimpleName() + ")";
        // HTTP and JSON exceptions can include signed URLs or launcher identifiers.
        return message.replaceAll("(?i)https?://\\S+", "[URL]")
            .replaceAll("(?i)(cid|token|clientId)=[^\\s&]+", "$1=[redacted]");
    }

    static void write(Path directory, String message) {
        try {
            Files.write(PathSafety.resolve(directory, FILE_NAME), message.getBytes(StandardCharsets.UTF_8));
        } catch (IOException | LoaderException ignored) {
            System.err.println("[SolderPy] Could not write " + FILE_NAME);
        }
    }

    static String read(Path directory) {
        try {
            Path report = PathSafety.resolve(directory, FILE_NAME);
            if (Files.isRegularFile(report) && Files.size(report) <= 65536) {
                return new String(Files.readAllBytes(report), StandardCharsets.UTF_8);
            }
        } catch (IOException | LoaderException ignored) {
            // The parent can still report the exit code.
        }
        return null;
    }
}
