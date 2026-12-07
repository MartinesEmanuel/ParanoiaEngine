package com.paranoia.distributed;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

final class AnalysisCacheKey {
    static final int MAX_JAVA_FILES = 1000;
    static final long MAX_FILE_BYTES = 1_000_000;

    private AnalysisCacheKey() {}

    static String forDirectory(Path directory, String engineVersion, String rulesVersion,
                               String analysisConfig, String isolationScope) throws IOException {
        MessageDigest digest = sha256();
        update(digest, "serialization=1");
        update(digest, "engine=" + engineVersion);
        update(digest, "rules=" + rulesVersion);
        update(digest, "config=" + analysisConfig);
        update(digest, "scope=" + isolationScope);

        List<Path> javaFiles;
        try (Stream<Path> paths = Files.walk(directory)) {
            javaFiles = paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                .filter(path -> path.getFileName().toString().endsWith(".java"))
                .sorted().limit(MAX_JAVA_FILES + 1L).toList();
        }
        if (javaFiles.size() > MAX_JAVA_FILES)
            throw new IllegalArgumentException("Analysis exceeds the 1000 Java file limit");

        Path normalizedRoot = directory.toAbsolutePath().normalize();
        for (Path file : javaFiles) {
            Path normalizedFile = file.toAbsolutePath().normalize();
            if (!normalizedFile.startsWith(normalizedRoot) || Files.isSymbolicLink(file))
                throw new IllegalArgumentException("Source tree contains a path outside its root");
            update(digest, normalizedRoot.relativize(normalizedFile).toString().replace('\\', '/'));
            long declaredSize = Files.size(file);
            if (declaredSize > MAX_FILE_BYTES)
                throw new IllegalArgumentException("Java file exceeds the 1 MB limit");
            long read = 0;
            try (InputStream input = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    read += count;
                    if (read > MAX_FILE_BYTES)
                        throw new IllegalArgumentException("Java file exceeds the 1 MB limit");
                    digest.update(buffer, 0, count);
                }
            }
            digest.update((byte) 0);
        }
        return "paranoia:analysis:v1:" + HexFormat.of().formatHex(digest.digest());
    }

    private static void update(MessageDigest digest, String value) {
        digest.update(value.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
