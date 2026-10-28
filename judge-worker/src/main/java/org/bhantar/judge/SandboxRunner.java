package org.bhantar.judge;

import java.nio.file.Path;
import java.util.List;

public interface SandboxRunner {
    Result run(String profile, List<String> argv, Path stdin, Path workDir, Limits limits);
    record Limits(long cpuMs, long wallMs, long memoryMiB, long outputBytes, int processes) {}
    record Result(int exitCode, Path stdout, Path stderr, long cpuMs, long wallMs, long peakMemoryKiB) {}
}
