package io.github.thorfusion.solderpyloader;

import java.nio.file.Files;
import java.nio.file.Path;

public final class BootstrapWorker {
    public static void main(String[] args) {
        RuntimePaths paths = RuntimePaths.locate(BootstrapWorker.class);
        Path data = null;
        BootstrapWindow window = null;
        int code = 0;
        try {
            data = PathSafety.resolve(paths.game, RuntimePaths.DATA);
            Files.createDirectories(data);
            Files.deleteIfExists(PathSafety.resolve(data, FailureReport.FILE_NAME));
            LoaderConfig config = LoaderConfig.load(PathSafety.resolve(paths.game, LoaderConfig.FILE));
            if (!config.enabled) return;
            config.resolveTarget(args.length == 1 ? args[0] : null);
            System.out.println("[SolderPy] Updater Java " + System.getProperty("java.version"));
            window = new BootstrapWindow("client".equals(config.target));
            new BootstrapEngine(paths, config, window).run();
        } catch (OptionalSelectionScreen.Cancelled cancel) {
            code = 2;
        } catch (Exception error) {
            String message = FailureReport.describe(error);
            System.err.println("[SolderPy] " + message);
            if (data != null) FailureReport.write(data, message);
            if (window != null) window.error(message);
            code = 1;
        } finally {
            if (window != null) window.close();
        }
        if (code != 0) System.exit(code);
    }
}
