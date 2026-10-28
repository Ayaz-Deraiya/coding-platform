package org.bhantar.judge;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Runs every compile and test process under nsjail. No shell is invoked. */
public final class NsjailSandboxRunner implements SandboxRunner {
    private static final Path NSJAIL = Path.of("/usr/local/bin/nsjail");
    private static final Path ROOT = Path.of("/sandbox-root");
    private static final Path POLICY = Path.of("/worker/seccomp.policy");
    public static void verifyHost() throws Exception {
        if (!Files.isExecutable(NSJAIL) || !Files.isDirectory(ROOT) || !Files.isRegularFile(POLICY)
            || !Files.isRegularFile(Path.of("/sys/fs/cgroup/cgroup.controllers")))
            throw new IllegalStateException("Linux sandbox prerequisites unavailable");
        Path probe = Files.createTempDirectory("sandbox-probe-");
        try {
            var permissions = EnumSet.allOf(PosixFilePermission.class);
            Files.setPosixFilePermissions(probe,permissions);
            NsjailSandboxRunner runner = new NsjailSandboxRunner();
            var limits = new Limits(1000,3000,256,1024,16);
            Result control = runner.run("probe",List.of("/usr/bin/python3","-I","-c","print('sandbox-ok')"),null,probe,limits);
            try {
                if (control.exitCode()!=0 || !Files.readString(control.stdout()).contains("sandbox-ok"))
                    throw new IllegalStateException("Sandbox Python self-test failed (exit " + control.exitCode() + "): " + Files.readString(control.stderr()));
            } finally { Files.deleteIfExists(control.stdout()); Files.deleteIfExists(control.stderr()); }
            Result file = runner.run("probe",List.of("/usr/bin/python3","-I","-c","import os; print(os.path.exists('/worker/classes'))"),null,probe,limits);
            try {
                if (file.exitCode()!=0 || !Files.readString(file.stdout()).trim().equals("False"))
                    throw new IllegalStateException("Sandbox filesystem isolation failed");
            } finally { Files.deleteIfExists(file.stdout()); Files.deleteIfExists(file.stderr()); }
            Result network = runner.run("probe",List.of("/usr/bin/python3","-I","-c","import socket; socket.socket()"),null,probe,limits);
            try {
                if (network.exitCode()==0) throw new IllegalStateException("Sandbox network isolation failed");
            } finally { Files.deleteIfExists(network.stdout()); Files.deleteIfExists(network.stderr()); }
        } finally { Files.deleteIfExists(probe); }
    }
    public static void verifyProfiles() throws Exception {
        Map<String,String> sources = Map.of(
            "c17-gcc", "#include <stdio.h>\nint main(){int a,b;scanf(\"%d%d\",&a,&b);printf(\"%d\\n\",a+b);}\n",
            "cpp20-gcc", "#include <iostream>\nint main(){int a,b;std::cin>>a>>b;std::cout<<a+b<<'\\n';}\n",
            "java21", "import java.util.*; class Main { public static void main(String[] args) { Scanner s=new Scanner(System.in); System.out.println(s.nextInt()+s.nextInt()); } }",
            "python3", "a,b=map(int,input().split());print(a+b)\n");
        for (var entry : sources.entrySet()) {
            Path folder = Files.createTempDirectory("judge-profile-");
            try {
                Files.setPosixFilePermissions(folder,java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
                var job = new WorkerApplication.Job(UUID.randomUUID(),UUID.randomUUID(),1,UUID.randomUUID(),
                    entry.getKey(),"EXACT",entry.getValue(),"","",List.of(new WorkerApplication.TestCase("self-test","2 3\n","5\n")));
                var verdict = new JudgePipeline(new NsjailSandboxRunner()).judge(job,folder);
                if (!verdict.name().equals("ACCEPTED")) {
                    try (var files = Files.walk(folder)) { System.err.println("Profile files: " + files.map(Path::toString).toList()); }
                    throw new IllegalStateException(entry.getKey() + " profile failed: " + verdict.name());
                }
            } finally {
                try (var walk = Files.walk(folder)) {
                    walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> { try { Files.deleteIfExists(path); } catch (Exception ignored) {} });
                }
            }
        }
    }
    @Override public Result run(String profile, List<String> argv, Path stdin, Path workDir, Limits limits) {
        try {
            if (!Files.isDirectory(workDir) || !workDir.toRealPath().startsWith(Path.of("/tmp").toRealPath()))
                throw new IllegalArgumentException("Invalid work directory");
            List<String> cmd = new ArrayList<>(List.of(NSJAIL.toString(),"-Mo","--keep_env","--chroot",ROOT.toString(),
                "--disable_proc","--cwd","/work","--user","65534:65534:1","--group","65534:65534:1","--tmpfsmount","/tmp",
                "--bindmount_ro","/usr:/usr","--bindmount_ro","/lib:/lib","--bindmount_ro","/lib64:/lib64",
                "--bindmount_ro","/bin:/bin","--bindmount_ro","/etc/java-21-openjdk:/etc/java-21-openjdk",
                "--bindmount","/dev/null:/dev/null",
                "--bindmount_ro","/dev/urandom:/dev/urandom","--bindmount",workDir.toString() + ":/work",
                "--use_cgroupv2","--cgroup_mem_max",Long.toString(limits.memoryMiB() * 1024 * 1024),
                "--cgroup_pids_max",Integer.toString(limits.processes()),"--cgroup_cpu_ms_per_sec","1000",
                "--time_limit",Long.toString(Math.max(1,(limits.wallMs()+999)/1000)),
                "--rlimit_cpu",Long.toString(Math.max(1,(limits.cpuMs()+999)/1000)),
                "--rlimit_fsize",Long.toString(Math.max(1,(limits.outputBytes()+1048575)/1048576)),
                "--rlimit_nofile","64"));
            cmd.add("--seccomp_policy"); cmd.add(POLICY.toString());
            cmd.add("--");
            cmd.addAll(argv);
            Path out = Files.createTempFile("judge-out-",".txt"), err = Files.createTempFile("judge-err-",".txt");
            ProcessBuilder builder = new ProcessBuilder(cmd).redirectOutput(out.toFile()).redirectError(err.toFile());
            builder.environment().clear();
            builder.environment().put("PATH","/usr/bin:/bin");
            builder.environment().put("HOME","/work");
            builder.environment().put("LANG","C.UTF-8");
            if ("java21".equals(profile)) builder.environment().put("LD_LIBRARY_PATH","/usr/lib/jvm/java-21-openjdk-amd64/lib");
            if (stdin != null) builder.redirectInput(stdin.toFile());
            long start = System.nanoTime();
            Process process = builder.start();
            boolean completed = process.waitFor(limits.wallMs() + 2000,TimeUnit.MILLISECONDS);
            if (!completed) { process.destroyForcibly(); process.waitFor(); }
            long wall = Duration.ofNanos(System.nanoTime()-start).toMillis();
            return new Result(completed ? process.exitValue() : 124,out,err,0,wall,0);
        } catch (Exception ex) { throw new IllegalStateException("Sandbox execution failed",ex); }
    }
}
