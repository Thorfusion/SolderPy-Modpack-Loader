package io.github.thorfusion.solderpyloader;

import com.juanmuscaria.relauncher.CommandLineProvider;
import com.juanmuscaria.relauncher.Relauncher;
import com.juanmuscaria.relauncher.launch.Platform;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class SolderPyRelaunchProvider implements CommandLineProvider {
    @Override
    public int priority() {
        return -1000;
    }

    @Override
    public List<String> extraJvmArguments() {
        if (Relauncher.isRelaunched()) return Collections.emptyList();
        RuntimePaths paths = RuntimePaths.locate(getClass());
        if (Files.notExists(paths.configFile())) return Collections.emptyList();
        try {
            if (!LoaderConfig.load(PathSafety.resolve(paths.game, LoaderConfig.FILE)).enabled) {
                return Collections.emptyList();
            }
        } catch (IOException | LoaderException invalid) {
            // The agent reports config errors before Minecraft starts.
        }
        LoaderException.require(!paths.jar.toString().contains("="), "Move the loader to a path without '='");
        String side;
        try {
            side = Platform.current().side().name().toLowerCase(Locale.ROOT);
        } catch (IllegalStateException e) {
            side = "unknown";
        }
        return Collections.singletonList("-javaagent:" + paths.jar + "=" + side);
    }
}
