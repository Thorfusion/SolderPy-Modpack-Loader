import com.sun.net.httpserver.HttpServer;
import io.github.thorfusion.solderpyloader.BootstrapWorker;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;

public class Smoke {
    public static void main(String[] args) throws Exception {
        byte[] file = "hello".getBytes(StandardCharsets.UTF_8);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/test.jar", request -> {
            request.sendResponseHeaders(200, file.length);
            request.getResponseBody().write(file);
            request.close();
        });
        server.start();
        try {
            String config = "{\"modpack\":\"test\",\"manifest\":{" +
                "\"schema\":\"solder.py/bootstrap\",\"schema_version\":1,\"modpack\":{\"slug\":\"test\"}," +
                "\"target\":\"server\",\"build\":{\"version\":\"1\"},\"source\":\"hybrid\"," +
                "\"optional_mode\":{\"name\":\"basic\"},\"groups\":[]," +
                "\"selection_policy\":{\"required_memberships\":[1],\"default_memberships\":[1]}," +
                "\"packages\":[{\"membership_id\":1,\"name\":\"test\",\"version\":\"1\"," +
                "\"install_owner\":\"loader\",\"selection\":{\"state\":0},\"download\":{" +
                "\"format\":\"jar\",\"path\":\"mods/test.jar\",\"filesize\":5," +
                "\"md5\":\"5d41402abc4b2a76b9719d911017c592\"," +
                "\"url\":\"http://127.0.0.1:" + server.getAddress().getPort() + "/test.jar\"}}]}}";
            Files.createDirectory(Paths.get("config"));
            Files.write(Paths.get("config/solderpy-loader.json"), config.getBytes(StandardCharsets.UTF_8));
            Path jar = Paths.get(BootstrapWorker.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path loader = Files.copy(jar, Files.createDirectory(Paths.get("mods")).resolve("SolderPy Loader.jar"));
            String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
            int exit = new ProcessBuilder(java, "-javaagent:" + loader + "=server", "-version")
                .inheritIO().start().waitFor();
            if (exit != 0 || !Arrays.equals(file, Files.readAllBytes(Paths.get("mods/test.jar")))) {
                throw new AssertionError("Installed file does not match the download");
            }
        } finally {
            server.stop(0);
        }
    }
}
