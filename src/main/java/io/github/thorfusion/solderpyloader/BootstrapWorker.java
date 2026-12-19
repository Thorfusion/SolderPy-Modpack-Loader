package io.github.thorfusion.solderpyloader;

import java.nio.file.Files;
import java.nio.file.Path;

public final class BootstrapWorker {
    public static void main(String[] args) {
        RuntimePaths paths = RuntimePaths.locate(BootstrapWorker.class);
        Path data = null;
        try {
            data = PathSafety.resolve(paths.game, RuntimePaths.DATA);
            Files.createDirectories(data);
            Files.deleteIfExists(PathSafety.resolve(data, FailureReport.FILE_NAME));
            LoaderConfig config = LoaderConfig.load(PathSafety.resolve(paths.game, LoaderConfig.FILE));
            if (!config.enabled) return;
            config.resolveTarget(args.length == 1 ? args[0] : null);
            new BootstrapEngine(paths, config, message -> System.out.println("[SolderPy] " + message)).run();
        } catch (Exception error) {
            String message = FailureReport.describe(error);
            System.err.println("[SolderPy] " + message);
            if (data != null) FailureReport.write(data, message);
            System.exit(1);
        }
    }
}
