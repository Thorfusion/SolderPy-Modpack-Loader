package io.github.thorfusion.solderpyloader;

import com.juanmuscaria.relauncher.CommandLineProvider;
import com.juanmuscaria.relauncher.Relauncher;
import com.juanmuscaria.relauncher.jvm.JavaInstallation;
import com.juanmuscaria.relauncher.jvm.JavaInstallationDetector;
import com.juanmuscaria.relauncher.jvm.JavaRequirement;
import com.juanmuscaria.relauncher.jvm.JavaRuntimeProvider;
import com.juanmuscaria.relauncher.launch.Platform;
import com.juanmuscaria.relauncher.launch.Side;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

public final class SolderPyRelaunchProvider implements CommandLineProvider, JavaRuntimeProvider {
    @Override
    public int priority() {
        return -1000;
    }

    @Override
    public List<JavaRequirement> javaRequirements() {
        if (settings() == null) return Collections.emptyList();
        // Let Relauncher and the pack pick the game JVM independently of the updater.
        return Collections.singletonList(JavaRequirement.majors(IntStream.rangeClosed(8, 26).toArray()));
    }

    @Override
    public List<String> extraJvmArguments() {
        LoaderConfig config = settings();
        if (config == null) return Collections.emptyList();
        RuntimePaths paths = RuntimePaths.locate(getClass());
        LoaderException.require(!paths.jar.toString().contains("="), "Move the loader to a path without '='");
        List<String> args = new ArrayList<>();
        try {
            String arch = architecture(System.getProperty("os.arch"));
            JavaInstallationDetector.detect().stream()
                .filter(java -> java.version().getMajor() >= 8 && arch.equals(architecture(java.arch())))
                .sorted(Comparator.comparingInt((JavaInstallation java) ->
                    java.version().getMajor() == config.bootstrapJavaMajor ? 0 : 1)
                    .thenComparing(JavaInstallation::version, Comparator.reverseOrder()))
                .limit(8)
                .forEach(java -> args.add("-Dsolderpy.loader.java." + args.size() + "=" + java.home()));
        } catch (RuntimeException e) {
            System.err.println("[SolderPy] Could not scan installed runtimes. Using the game JVM for updates.");
        }

        String target = config.target;
        if ("auto".equals(target)) {
            try {
                Side side = Platform.current().side();
                target = side.name().toLowerCase(Locale.ROOT);
            } catch (IllegalStateException e) {
                target = "unknown";
            }
        }
        args.add("-javaagent:" + paths.jar + "=" + target);
        return args;
    }

    private LoaderConfig settings() {
        if (Relauncher.isRelaunched()) return null;
        RuntimePaths paths = RuntimePaths.locate(getClass());
        if (Files.notExists(paths.configFile())) return null;
        try {
            LoaderConfig config = LoaderConfig.load(PathSafety.resolve(paths.game, LoaderConfig.FILE));
            return config.enabled ? config : null;
        } catch (IOException | LoaderException invalid) {
            // The agent reports config errors before Minecraft starts.
            return new LoaderConfig();
        }
    }

    private String architecture(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT)
            .replace("amd64", "x86_64").replace("arm64", "aarch64");
    }
}
