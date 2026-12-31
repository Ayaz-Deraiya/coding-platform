package org.bhantar.judge;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.EnumSet;
import java.util.List;

public final class JudgePipeline {
    public record Verdict(String name, int passed, Integer failedTestCase, String output, String error) {}
    private final SandboxRunner sandbox;
    public JudgePipeline(SandboxRunner sandbox) { this.sandbox = sandbox; }
    public Verdict judge(WorkerApplication.Job job, Path folder) throws Exception {
        return judge(job,folder,false);
    }
    public Verdict judge(WorkerApplication.Job job,Path folder,boolean practice) throws Exception {
        if(job.languageProfile().startsWith("repository-")) return new RepositoryJudge(sandbox).judge(job,folder,practice);
        String sourceName;
        List<String> compile;
        List<String> run;
        switch (job.languageProfile()) {
            case "c17-gcc" -> { sourceName="Main.c"; compile=List.of("/usr/bin/gcc","-std=c17","-O2","/work/Main.c","-o","/work/main"); run=List.of("/work/main"); }
            case "cpp20-gcc" -> { sourceName="Main.cpp"; compile=List.of("/usr/bin/g++","-std=c++20","-O2","/work/Main.cpp","-o","/work/main"); run=List.of("/work/main"); }
            case "java21" -> { sourceName="Main.java"; compile=List.of("/usr/lib/jvm/java-21-openjdk-amd64/bin/javac","-encoding","UTF-8","-d","/work","/work/Main.java"); int heap=job.evaluation()==null?256:Math.max(16,Math.min(256,job.evaluation().memoryLimitMiB()/2));run=List.of("/usr/lib/jvm/java-21-openjdk-amd64/bin/java","-Xmx"+heap+"m","-XX:ActiveProcessorCount=1","-cp","/work","Main"); }
            case "python3" -> { sourceName="Main.py"; compile=List.of(); run=List.of("/usr/bin/python3","-I","-B","/work/Main.py"); }
            default -> throw new IllegalArgumentException("Unknown language profile");
        }
        Path build = Files.createDirectory(folder.resolve("build"));
        writableForSandbox(build);
        Files.writeString(build.resolve(sourceName),job.sourceCode(),StandardCharsets.UTF_8);
        if (!compile.isEmpty()) {
            SandboxRunner.Result compiled = sandbox.run(job.languageProfile(),compile,null,build,
                new SandboxRunner.Limits(10000,20000,1024,65536,64));
            try {
                if (compiled.exitCode()!=0) {
                    if (Boolean.getBoolean("judge.verify")) System.err.println(Files.readString(compiled.stderr()));
                    return new Verdict("COMPILATION_ERROR",0,null,"",diagnostic(compiled.stderr()));
                }
            } finally { Files.deleteIfExists(compiled.stdout()); Files.deleteIfExists(compiled.stderr()); }
        }
        int passed = 0;
        String lastOutput = "";
        Verdict firstFailure=null;
        WorkerApplication.Evaluation evaluation=job.evaluation();
        long wall=evaluation==null?5000:evaluation.timeLimitMs(),memory=evaluation==null?512:evaluation.memoryLimitMiB();
        long cpu=evaluation==null||wall==5000?2000:wall;
        boolean partial=evaluation!=null&&evaluation.partialScoring();
        if(wall<100||wall>15000||memory<64||memory>1024)throw new IllegalArgumentException("Unsupported evaluation limits");
        for (int i=0; i<job.tests().size(); i++) {
            WorkerApplication.TestCase test = job.tests().get(i);
            Path work = Files.createDirectory(folder.resolve("test-"+i));
            writableForSandbox(work);
            try (var files = Files.list(build)) {
                for (Path file : files.toList()) Files.copy(file,work.resolve(file.getFileName()));
            }
            Path input = Files.createTempFile("judge-input-",".txt");
            Files.writeString(input,test.input(),StandardCharsets.UTF_8);
            SandboxRunner.Result result;
            try { result = sandbox.run(job.languageProfile(),run,input,work,
                    new SandboxRunner.Limits(cpu,wall,memory,1048576,32)); }
            finally { Files.deleteIfExists(input); }
            try {
                Verdict failure=null;
                if (Files.size(result.stdout())>1048576||Files.size(result.stderr())>1048576) failure=new Verdict("OUTPUT_LIMIT_EXCEEDED",passed,i+1,"","");
                else if (result.exitCode()==124 || result.wallMs()>wall+1000) failure=new Verdict("TIME_LIMIT_EXCEEDED",passed,i+1,read(result.stdout(),1048576),diagnostic(result.stderr()));
                else if (result.exitCode()!=0) {
                    if (Boolean.getBoolean("judge.verify")) System.err.println(Files.readString(result.stderr()));
                    failure=new Verdict("RUNTIME_ERROR",passed,i+1,read(result.stdout(),1048576),diagnostic(result.stderr()));
                } else {
                    byte[] expected = test.expected().getBytes(StandardCharsets.UTF_8);
                    byte[] actual = Files.readAllBytes(result.stdout());
                    if (job.checkerType().equals("NONE")) return new Verdict("EXECUTED",1,null,new String(actual,StandardCharsets.UTF_8),"");
                    boolean correct = switch (job.checkerType()) {
                        case "EXACT" -> OutputChecker.exact(expected,actual);
                        case "TOKENS" -> OutputChecker.tokens(expected,actual);
                        default -> throw new IllegalArgumentException("Unsupported checker");
                    };
                    if (!correct) {
                        if (Boolean.getBoolean("judge.verify")) System.err.println("Actual output: " + Files.readString(result.stdout()) + " stderr: " + Files.readString(result.stderr()));
                        failure=new Verdict("WRONG_ANSWER",passed,i+1,new String(actual,StandardCharsets.UTF_8),"");
                    } else { lastOutput=new String(actual,StandardCharsets.UTF_8);passed++; }
                }
                if(failure!=null){if(!partial)return failure;if(firstFailure==null)firstFailure=failure;}
            } finally { Files.deleteIfExists(result.stdout()); Files.deleteIfExists(result.stderr()); }
        }
        return firstFailure==null?new Verdict("ACCEPTED",passed,null,lastOutput,""):new Verdict(firstFailure.name(),passed,firstFailure.failedTestCase(),firstFailure.output(),firstFailure.error());
    }
    private static String read(Path file,int max) throws Exception {
        byte[] bytes=Files.readAllBytes(file);
        return new String(bytes,0,Math.min(bytes.length,max),StandardCharsets.UTF_8);
    }
    private static String diagnostic(Path file) throws Exception {
        String value=read(file,65536);
        return value.lines().filter(line->!line.startsWith("[I]") && !line.startsWith("[W]") && !line.startsWith("[E]") && !line.startsWith("[F]")).reduce("",(a,b)->a+b+"\n").strip();
    }
    private static void writableForSandbox(Path path) throws Exception {
        if (Files.getFileAttributeView(path,PosixFileAttributeView.class) != null)
            Files.setPosixFilePermissions(path,EnumSet.allOf(PosixFilePermission.class));
    }
}
