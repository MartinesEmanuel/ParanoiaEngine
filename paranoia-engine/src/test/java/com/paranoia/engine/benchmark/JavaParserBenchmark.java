package com.paranoia.engine.benchmark;

import com.paranoia.engine.model.FragilidadePoint;
import com.paranoia.engine.service.JavaParserAnaliseService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.CommandLineOptionException;
import org.openjdk.jmh.runner.options.CommandLineOptions;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

/** Parser-only synthetic microbenchmark; it does not measure HTTP, RabbitMQ, PostgreSQL, or Redis. */
@State(Scope.Thread)
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(java.util.concurrent.TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 10, time = 1)
@Fork(1)
public class JavaParserBenchmark {
    @Param({"10", "100"})
    public int javaFileCount;

    private Path sourceRoot;
    private JavaParserAnaliseService analyzer;

    @Setup(Level.Trial)
    public void setup() throws IOException {
        sourceRoot = Files.createTempDirectory("paranoia-jmh-");
        analyzer = new JavaParserAnaliseService();
        for (int i = 0; i < javaFileCount; i++) {
            String source = "class Service" + i + " {\n" +
                "  private int state;\n" +
                "  @org.springframework.transaction.annotation.Transactional\n" +
                "  public void update() { state++; }\n" +
                "}\n";
            Files.writeString(sourceRoot.resolve("Service" + i + ".java"), source);
        }
    }

    @Benchmark
    public List<FragilidadePoint> analyzeSyntheticProject() {
        return analyzer.analisar(sourceRoot.toString());
    }

    @TearDown(Level.Trial)
    public void cleanup() throws IOException {
        if (sourceRoot == null) return;
        try (var paths = Files.walk(sourceRoot)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    public static void main(String[] args) throws RunnerException, CommandLineOptionException {
        Options options;
        if (args.length == 0) {
            options = new OptionsBuilder().include(JavaParserBenchmark.class.getSimpleName()).build();
        } else {
            var commandLine = new ArrayList<String>();
            commandLine.add(JavaParserBenchmark.class.getName() + ".*");
            commandLine.addAll(Arrays.asList(args));
            options = new CommandLineOptions(commandLine.toArray(String[]::new));
        }
        new Runner(options).run();
    }
}
