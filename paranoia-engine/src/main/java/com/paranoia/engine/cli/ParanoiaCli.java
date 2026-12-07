package com.paranoia.engine.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paranoia.engine.model.FragilidadePoint;
import com.paranoia.engine.model.FragilidadeType;
import com.paranoia.engine.service.JavaParserAnaliseService;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;

/** Offline entry point. It never starts Spring or executes submitted code. */
public final class ParanoiaCli {
    private ParanoiaCli() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 1 && args[0].equals("version")) {
            out.println("Paranoia Launcher 2.0 development");
            return 0;
        }
        if (args.length == 2 && args[0].equals("rules") && args[1].equals("list")) {
            for (FragilidadeType type : FragilidadeType.values()) out.println(type);
            return 0;
        }
        if (args.length >= 2 && args.length <= 4 && args[0].equals("analyze")) {
            String format = "text";
            if (args.length == 4) {
                if (!args[2].equals("--format") || !List.of("text", "json").contains(args[3])) {
                    err.println("Supported formats: text, json");
                    return 2;
                }
                format = args[3];
            } else if (args.length == 3) {
                err.println("Expected --format text|json");
                return 2;
            }
            try {
                List<FragilidadePoint> findings = new JavaParserAnaliseService()
                    .analisar(Path.of(args[1]).toString());
                if (format.equals("json")) {
                    out.println(new ObjectMapper().writeValueAsString(findings));
                } else {
                    for (FragilidadePoint finding : findings) {
                        out.printf("%s %s:%d %s%n", finding.tipo(), finding.classeOrigem(),
                            finding.linha(), finding.descricaoTecnica());
                    }
                    out.printf("%d potential findings%n", findings.size());
                }
                return 0;
            } catch (Exception e) {
                err.println("Analysis failed: " + e.getMessage());
                return 1;
            }
        }
        err.println("Usage: paranoia analyze <directory> [--format text|json] | rules list | version");
        return 2;
    }
}
