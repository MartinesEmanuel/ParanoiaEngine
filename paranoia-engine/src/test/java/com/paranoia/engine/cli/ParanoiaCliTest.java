package com.paranoia.engine.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ParanoiaCliTest {
    @TempDir Path directory;

    @Test
    void jsonOutputIsStableAndOffline() throws Exception {
        Files.writeString(directory.resolve("Example.java"),
            "class Example { @org.springframework.transaction.annotation.Transactional public void save() {} }");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PrintStream out = new PrintStream(bytes)) {
            assertThat(ParanoiaCli.run(new String[] {"analyze", directory.toString(), "--format", "json"},
                out, System.err)).isZero();
        }
        assertThat(bytes.toString()).contains("TRANSACAO");
        ByteArrayOutputStream second = new ByteArrayOutputStream();
        try (PrintStream out = new PrintStream(second)) {
            assertThat(ParanoiaCli.run(new String[] {"analyze", directory.toString(), "--format", "json"},
                out, System.err)).isZero();
        }
        assertThat(second.toString()).isEqualTo(bytes.toString());
    }

    @Test
    void rejectsUnknownFormat() {
        assertThat(ParanoiaCli.run(new String[] {"analyze", directory.toString(), "--format", "sarif"},
            System.out, System.err)).isEqualTo(2);
    }
}
