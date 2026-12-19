package io.github.thorfusion.solderpyloader;

import java.io.IOException;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class SolderPyAgent {
    public static void premain(String side, Instrumentation instrumentation) {
        RuntimePaths paths = RuntimePaths.locate(SolderPyAgent.class);
        int code;
        try {
            LoaderConfig config = LoaderConfig.load(PathSafety.resolve(paths.game, LoaderConfig.FILE));
            if (!config.enabled) return;
            config.resolveTarget(side);
            code = launch(paths, config);
            if (code == 0) return;
            String report = FailureReport.read(PathSafety.resolve(paths.game, RuntimePaths.DATA));
            if (code == 2) System.err.println("[SolderPy] Launch cancelled");
            else System.err.println("[SolderPy] " + (report == null ? "Updater exited with code " + code : report));
        } catch (Exception e) {
            System.err.println("[SolderPy] " + FailureReport.describe(e));
            code = 1;
        }
        // Throwing out of premain aborts the VM and produces a native crash report.
        System.exit(code);
    }

    private static int launch(RuntimePaths paths, LoaderConfig config) throws InterruptedException {
        for (Path java : javaExecutables(config.bootstrapJava, config.bootstrapJavaMajor)) {
            List<String> args = new ArrayList<>();
            args.add(java.toString());
            if ("server".equals(config.target) || Boolean.getBoolean("java.awt.headless")) {
                args.add("-Djava.awt.headless=true");
            }
            args.add("-cp");
            args.add(paths.jar.toString());
            args.add(BootstrapWorker.class.getName());
            args.add(config.target);
            Process process;
            try {
                process = new ProcessBuilder(args).directory(paths.game.toFile()).inheritIO().start();
            } catch (IOException unavailable) {
                continue;
            }
            try {
                return process.waitFor();
            } catch (InterruptedException e) {
                process.destroy();
                Thread.currentThread().interrupt();
                throw e;
            }
        }
        throw new LoaderException("Cannot start the updater. Check bootstrapJava in " + LoaderConfig.FILE);
    }

    static List<Path> javaExecutables(String explicit, Integer preferred) {
        Set<Path> result = new LinkedHashSet<>();
        add(result, explicit);
        add(result, System.getProperty("solderpy.loader.java"));
        for (int i = 0; i < 8; i++) add(result, System.getProperty("solderpy.loader.java." + i));
        try {
            for (Path home : new InstalledJava().find(preferred)) add(result, home.toString());
        } catch (RuntimeException e) {
            System.err.println("[SolderPy] Could not scan installed Java runtimes");
        }
        add(result, System.getProperty("java.home"));
        return new ArrayList<>(result);
    }

    private static void add(Set<Path> candidates, String value) {
        if (LoaderConfig.trim(value) == null) return;
        Path path;
        try {
            path = Paths.get(value).toAbsolutePath().normalize();
        } catch (InvalidPathException invalid) {
            return;
        }
        if (Files.isDirectory(path.resolve("Contents/Home/bin"))) path = path.resolve("Contents/Home");
        if (Files.isDirectory(path.resolve("bin"))) path = path.resolve("bin");
        if (Files.isDirectory(path)) {
            boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
            if (windows && Files.isRegularFile(path.resolve("javaw.exe"))) path = path.resolve("javaw.exe");
            else path = path.resolve(windows ? "java.exe" : "java");
        }
        if (Files.isRegularFile(path)) candidates.add(path);
    }
}
