package org.bhantar.judge;

import java.nio.file.Path;
import java.util.List;

/** A development placeholder. No untrusted program is executed until a verified Linux adapter exists. */
public final class FailClosedSandboxRunner implements SandboxRunner {
    @Override public Result run(String profile, List<String> argv, Path stdin, Path workDir, Limits limits) {
        throw new IllegalStateException("Sandbox unavailable: judging is disabled");
    }
}
