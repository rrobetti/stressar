package com.bench.report;

import org.HdrHistogram.Histogram;
import org.HdrHistogram.HistogramLogWriter;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class HistogramAggregatorTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void mergesCountsInsteadOfPercentiles() throws Exception {
        Path fast = log(60_000_000, 3, 1000, 100);
        Path slow = log(60_000_000, 3, 100_000, 1);
        Histogram merged = HistogramAggregator.aggregateHistogramLogs(Arrays.asList(fast, slow));
        assertEquals(101, merged.getTotalCount());
        assertEquals(1000, merged.getValueAtPercentile(95), 1);
    }

    @Test
    public void rejectsMissingEmptyAndIncompatibleLogs() throws Exception {
        Path good = log(60_000_000, 3, 1000, 1);
        Path incompatible = log(60_000_000, 2, 1000, 1);
        Path empty = temp.newFile("empty.hlog").toPath();
        Path missing = temp.getRoot().toPath().resolve("missing.hlog");
        assertThrows(IOException.class, () -> HistogramAggregator.aggregateHistogramLogs(Arrays.asList(good, missing)));
        assertThrows(IOException.class, () -> HistogramAggregator.aggregateHistogramLogs(Arrays.asList(good, empty)));
        assertThrows(IOException.class, () -> HistogramAggregator.aggregateHistogramLogs(Arrays.asList(good, incompatible)));
    }

    @Test
    public void rejectsCorruptDataAfterValidIntervals() throws Exception {
        Path log = log(60_000_000, 3, 1000, 1);
        Files.writeString(log, "corrupt interval\n", StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> HistogramAggregator.aggregateHistogramLogs(Arrays.asList(log)));
    }

    private Path log(long highest, int precision, long value, long count) throws Exception {
        Path path = temp.newFile().toPath();
        Histogram histogram = new Histogram(highest, precision);
        histogram.recordValueWithCount(value, count);
        try (PrintStream output = new PrintStream(Files.newOutputStream(path))) {
            HistogramLogWriter writer = new HistogramLogWriter(output);
            writer.outputLogFormatVersion();
            writer.outputStartTime(System.currentTimeMillis());
            writer.outputLegend();
            writer.outputIntervalHistogram(histogram);
        }
        return path;
    }
}
