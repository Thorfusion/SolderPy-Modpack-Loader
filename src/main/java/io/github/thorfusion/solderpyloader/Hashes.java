package io.github.thorfusion.solderpyloader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.LongConsumer;

final class Hashes {
    private static final String HEX = "0123456789abcdef";

    static MessageDigest digest(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String md5(Path file) throws IOException {
        return md5(file, null);
    }

    static String md5(Path file, LongConsumer progress) throws IOException {
        MessageDigest md5 = digest("MD5");
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = input.read(buffer)) != -1) {
                md5.update(buffer, 0, n);
                if (progress != null) progress.accept(n);
            }
        }
        return hex(md5.digest());
    }

    static String sha256(byte[] bytes) {
        return hex(digest("SHA-256").digest(bytes));
    }

    static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) text.append(HEX.charAt((b >> 4) & 15)).append(HEX.charAt(b & 15));
        return text.toString();
    }
}
