package com.bench.cli;

import com.bench.plan.PortablePlan;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.concurrent.Callable;

@Command(name = "plan", description = "Validate or convert portable test plans",
        mixinStandardHelpOptions = true,
        subcommands = {PlanCommand.Validate.class, PlanCommand.Convert.class})
public class PlanCommand implements Runnable {
    @Override
    public void run() {
        picocli.CommandLine.usage(this, System.out);
    }

    @Command(name = "validate", description = "Validate a JSON or YAML test plan",
            mixinStandardHelpOptions = true)
    static class Validate implements Callable<Integer> {
        @Option(names = "--file", required = true, description = "Input JSON or YAML file")
        Path file;

        @Override
        public Integer call() throws Exception {
            PortablePlan plan = PortablePlan.read(file);
            System.out.printf("Valid plan: %s (%d steps, %d seconds)%n",
                    plan.name(), plan.stepCount(), plan.durationSeconds());
            return 0;
        }
    }

    @Command(name = "convert", description = "Convert a test plan between JSON and YAML",
            mixinStandardHelpOptions = true)
    static class Convert implements Callable<Integer> {
        @Option(names = "--file", required = true, description = "Input JSON or YAML file")
        Path file;

        @Option(names = "--output", required = true, description = "New .json, .yaml or .yml file")
        Path output;

        @Override
        public Integer call() throws Exception {
            PortablePlan.read(file).write(output);
            System.out.println("Plan written to " + output);
            return 0;
        }
    }
}
