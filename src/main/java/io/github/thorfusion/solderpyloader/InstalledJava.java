package io.github.thorfusion.solderpyloader;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

// The agent also runs without Relauncher. Read release files instead of starting every Java we find.
final class InstalledJava {
    private final Map<Path, int[]> versions = new LinkedHashMap<>();

    List<Path> find(Integer preferred) {
        Path current = Paths.get(System.getProperty("java.home"));
        Path user = Paths.get(System.getProperty("user.home"));
        remember(current, System.getProperty("java.version"));
        inspect(absolute(System.getenv("JAVA_HOME"), current));
        String path = System.getenv("PATH");
        if (path != null) {
            for (String item : path.split(File.pathSeparator)) {
                Path bin = absolute(item, null);
                if (bin != null && bin.endsWith("bin")) inspect(bin.getParent());
            }
        }
        launcherRuntimes(current);
        scan(user.resolve(".jdks"));
        scan(user.resolve(".gradle/jdks"));
        Path data;
        if (System.getProperty("os.name").startsWith("Windows")) {
            Path programs = absolute(System.getenv("ProgramFiles"), Paths.get("C:\\Program Files"));
            for (String vendor : new String[]{"Java", "Eclipse Adoptium", "Microsoft", "Zulu", "BellSoft",
                    "AdoptOpenJDK", "Amazon Corretto", "GraalVM"}) scan(programs.resolve(vendor));
            data = absolute(System.getenv("LOCALAPPDATA"), user.resolve("AppData/Local"));
            scan(data.resolve("Programs/Eclipse Adoptium"));
        } else {
            scan(user.resolve(".sdkman/candidates/java"));
            if (RuntimePaths.MAC) {
                scan(Paths.get("/Library/Java/JavaVirtualMachines"));
                scan(user.resolve("Library/Java/JavaVirtualMachines"));
                data = user.resolve("Library/Application Support");
            } else {
                for (String root : new String[]{"/usr/lib/jvm", "/usr/lib32/jvm", "/usr/java", "/opt/jdk", "/opt/jdks"}) {
                    scan(Paths.get(root));
                }
                data = absolute(System.getenv("XDG_DATA_HOME"), user.resolve(".local/share"));
            }
        }
        scan(absolute(System.getProperty("relauncher.java.downloadDir"), data.resolve("relauncher/jdks")));
        List<Path> homes = new ArrayList<>(versions.keySet());
        homes.sort((a, b) -> compare(versions.get(a), versions.get(b), preferred));
        return homes;
    }

    private void launcherRuntimes(Path home) {
        if (home.endsWith("Contents/Home")) home = home.getParent().getParent();
        Path parent = home.getParent();
        if (parent == null) return;
        if (parent.endsWith("runtimes") || parent.endsWith("java") || parent.endsWith("jdks")) scan(parent);
        // The official launcher uses runtime/<component>/<platform>/<component>.
        Path component = parent.getParent();
        if (home.getNameCount() >= 4 && component.endsWith(home.getFileName())
                && component.getParent().endsWith("runtime")) {
            scan(component.getParent(), parent.getFileName());
        }
    }

    private static Path absolute(String value, Path fallback) {
        if (value != null) {
            try {
                Path path = Paths.get(value.trim());
                if (path.isAbsolute()) return path;
            } catch (InvalidPathException ignored) {
                // An invalid environment variable should not disable the other locations.
            }
        }
        return fallback;
    }

    private void scan(Path root) {
        scan(root, null);
    }

    private void scan(Path root, Path platform) {
        if (!root.isAbsolute() || !Files.isDirectory(root)) return;
        try (DirectoryStream<Path> children = Files.newDirectoryStream(root)) {
            for (Path child : children) {
                inspect(platform == null ? child : child.resolve(platform).resolve(child.getFileName()));
            }
        } catch (IOException | DirectoryIteratorException ignored) {
            // Skip inaccessible installation directories.
        }
    }

    private void inspect(Path home) {
        if (RuntimePaths.MAC && Files.isDirectory(home.resolve("Contents/Home"))) home = home.resolve("Contents/Home");
        if (versions.containsKey(home) || !Files.isRegularFile(home.resolve("release"))
                || !Files.isDirectory(home.resolve("bin"))) return;
        Properties release = new Properties();
        try (InputStream in = Files.newInputStream(home.resolve("release"))) {
            release.load(in);
            String arch = release.getProperty("OS_ARCH");
            if (arch != null && !architecture(arch).equals(architecture(System.getProperty("os.arch")))) return;
            String modules = release.getProperty("MODULES");
            if (modules != null && !modules.contains("java.desktop")) return;
            remember(home, release.getProperty("JAVA_VERSION", "").replace("\"", ""));
        } catch (IOException | IllegalArgumentException ignored) {
            // Skip unreadable or incomplete releases.
        }
    }

    private static String architecture(String name) {
        String arch = name.replace("\"", "").toLowerCase(Locale.ROOT);
        if ("amd64".equals(arch) || "x64".equals(arch)) return "x86_64";
        return "arm64".equals(arch) ? "aarch64" : arch;
    }

    private void remember(Path home, String version) {
        // 1.8.0_422 and 25.0.5.1 both sort by their numeric components.
        String[] parts = version.replaceFirst("^1\\.", "").split("[-+]", 2)[0].replace("u", ".0.").split("[._]");
        int[] numbers = new int[4];
        try {
            for (int i = 0; i < Math.min(parts.length, numbers.length); i++) numbers[i] = Integer.parseInt(parts[i]);
            if (numbers[0] >= 8) versions.put(home, numbers);
        } catch (NumberFormatException ignored) {
            // Unknown version format.
        }
    }

    private static int compare(int[] a, int[] b, Integer preferred) {
        if (preferred != null && a[0] != b[0]) {
            if (a[0] == preferred) return -1;
            if (b[0] == preferred) return 1;
        }
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return Integer.compare(b[i], a[i]);
        }
        return 0;
    }
}
