package org.bhantar.judge;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Executes the immutable repository submission separately for each input/output test. */
public final class RepositoryJudge {
    private static final int MAX_TRANSCRIPT_CHARACTERS=900_000;
    private static final int MAX_DIAGNOSTIC_CHARACTERS=60_000;
    private static final int MAX_TEST_OUTPUT_CHARACTERS=12_000;
    private static final int MAX_TEST_DATA_CHARACTERS=4_000;
    private final SandboxRunner sandbox;
    public RepositoryJudge(SandboxRunner sandbox) { this.sandbox=sandbox; }

    public record Snapshot(String entrypoint,int executionSeconds,Map<String,String> files,String framework) {
        public Snapshot(String entrypoint,int executionSeconds,Map<String,String> files){this(entrypoint,executionSeconds,files,null);}
    }

    public JudgePipeline.Verdict judge(WorkerApplication.Job job,Path folder) throws Exception {
        return judge(job,folder,false);
    }

    public JudgePipeline.Verdict judge(WorkerApplication.Job job,Path folder,boolean practice) throws Exception {
        Snapshot snapshot=new ObjectMapper().readValue(job.sourceCode(),Snapshot.class);
        validate(snapshot);
        if(job.tests().isEmpty()||job.tests().size()>20) throw new IllegalArgumentException("Repository test count outside allowed limits");
        String framework=snapshot.framework()==null?"PYTHON_STDIN":snapshot.framework();
        String testPath=switch(framework){
            case "FASTAPI" -> "tests/test_repository.py";
            case "EXPRESS" -> "tests/repository.test.js";
            case "SPRING_BOOT" -> "src/test/java/RepositoryTests.java";
            default -> null;
        };
        int compileSteps=framework.equals("SPRING_BOOT")?1:0;
        int totalSteps=compileSteps+(testPath==null?job.tests().size():1);
        int currentStep=0;
        StringBuilder transcript=new StringBuilder("Build started\n");
        StringBuilder diagnostics=new StringBuilder();
        List<String> command=switch(framework){
            case "PYTHON_STDIN","FASTAPI" -> List.of("/usr/bin/python3","-E","-s","-B","/work/"+snapshot.entrypoint());
            case "EXPRESS" -> List.of("/usr/bin/node","--max-old-space-size=192","/work/"+snapshot.entrypoint());
            case "SPRING_BOOT" -> List.of("/usr/lib/jvm/java-21-openjdk-amd64/bin/java","-Xmx256m","-XX:ActiveProcessorCount=1","-cp","/work:/usr/share/online-judge/spring/*","Main");
            default -> throw new IllegalArgumentException("Unsupported repository framework");
        };
        Path compiled=null;
        Path project=null;
        if(framework.equals("SPRING_BOOT")){
            compiled=Files.createDirectory(folder.resolve("repository-compiled"));
            Files.setPosixFilePermissions(compiled,PosixFilePermissions.fromString("rwxrwxrwx"));
            writeFiles(snapshot,compiled);
            var compile=new java.util.ArrayList<>(List.of("/usr/lib/jvm/java-21-openjdk-amd64/bin/javac","-encoding","UTF-8","-proc:none","-cp","/usr/share/online-judge/spring/*","-d","/work"));
            snapshot.files().keySet().stream().filter(path->path.endsWith(".java")).sorted().forEach(path->compile.add("/work/"+path));
            currentStep++;
            transcript.append("Step ").append(currentStep).append('/').append(totalSteps).append(" · Java compilation: RUNNING\n");
            var result=sandbox.run("repository-java-compile",compile,null,compiled,new SandboxRunner.Limits(15000,20000,1024,1048576,64));
            try{
                String compileOutput=readBounded(result.stdout(),65536),compileError=diagnostic(readBounded(result.stderr(),65536));
                if(result.exitCode()!=0){
                    transcript.append("Step ").append(currentStep).append('/').append(totalSteps).append(" · Java compilation: FAILED (exit ").append(result.exitCode()).append(")\n");
                    appendOutput(transcript,"Compiler output",compileOutput);
                    appendDiagnostic(diagnostics,"Compiler diagnostics",compileError);
                    return new JudgePipeline.Verdict("COMPILATION_ERROR",0,null,transcript.toString(),diagnostics.toString());
                }
                transcript.append("Step ").append(currentStep).append('/').append(totalSteps).append(" · Java compilation: PASSED\n");
                appendOutput(transcript,"Compiler output",compileOutput);
                appendOutput(transcript,"Compiler notes",compileError);
            }
            finally{Files.deleteIfExists(result.stdout());Files.deleteIfExists(result.stderr());}
        }else{
            project=Files.createDirectory(folder.resolve("repository-project"));
            Files.setPosixFilePermissions(project,PosixFilePermissions.fromString("rwxrwxrwx"));
            writeFiles(snapshot,project);
        }
        if(testPath!=null){
            currentStep++;
            transcript.append("Step ").append(currentStep).append('/').append(totalSteps).append(" · Framework test suite: RUNNING\n");
            if(!snapshot.files().containsKey(testPath)){
                transcript.append("Step ").append(currentStep).append('/').append(totalSteps).append(" · Framework test suite: FAILED\n");
                appendDiagnostic(diagnostics,"Configuration error","The read-only framework test suite is missing.");
                return new JudgePipeline.Verdict("INFRA_FAILURE",0,null,transcript.toString(),diagnostics.toString());
            }
            Path testRoot=compiled==null?project:compiled;
            List<String> testCommand=switch(framework){
                case "FASTAPI" -> List.of("/usr/bin/python3","-m","pytest","-q","/work/"+testPath);
                case "EXPRESS" -> List.of("/usr/bin/node","/work/"+testPath);
                case "SPRING_BOOT" -> List.of("/usr/lib/jvm/java-21-openjdk-amd64/bin/java","-Xmx256m","-XX:ActiveProcessorCount=1","-cp","/work:/usr/share/online-judge/spring/*","org.junit.platform.console.ConsoleLauncher","execute","--disable-banner","--disable-ansi-colors","--details=tree","--scan-class-path=/work","--include-classname=.*RepositoryTests");
                default -> throw new IllegalStateException("Unsupported framework test suite");
            };
            long timeout=Math.max(6,snapshot.executionSeconds())*1000L;
            SandboxRunner.Result tested=sandbox.run("repository-"+framework.toLowerCase(java.util.Locale.ROOT),testCommand,null,testRoot,
                new SandboxRunner.Limits(timeout,timeout,512,1048576,32));
            try{
                String testOutput=readBounded(tested.stdout(),65536),testError=diagnostic(readBounded(tested.stderr(),65536));
                if(tested.exitCode()!=0||tested.wallMs()>timeout+1000){
                    transcript.append("Step ").append(currentStep).append('/').append(totalSteps).append(" · Framework test suite: FAILED (exit ").append(tested.exitCode()).append(")\n");
                    appendOutput(transcript,"Framework test output",testOutput);
                    appendDiagnostic(diagnostics,"Framework test diagnostics",testError);
                    return new JudgePipeline.Verdict("WRONG_ANSWER",0,1,transcript.toString(),diagnostics.toString());
                }
                transcript.append("Step ").append(currentStep).append('/').append(totalSteps).append(" · Framework test suite: PASSED\n");
                appendOutput(transcript,"Framework test output",testOutput);
                appendOutput(transcript,"Framework test notes",testError);
            }finally{Files.deleteIfExists(tested.stdout());Files.deleteIfExists(tested.stderr());}
            if(practice){
                transcript.append("Build completed successfully.\n");
                return new JudgePipeline.Verdict("ACCEPTED",1,null,transcript.toString(),diagnostics.toString());
            }
        }
        int passed=0; Integer firstFailure=null;
        String verdict="ACCEPTED",output="",error="";
        for(int index=0;index<job.tests().size();index++) {
            var test=job.tests().get(index);
            Path work=Files.createDirectory(folder.resolve("repository-"+index));
            Files.setPosixFilePermissions(work,PosixFilePermissions.fromString("rwxr-xr-x"));
            if(compiled==null) writeFiles(snapshot,work);
            else try(var paths=Files.walk(compiled)){
                for(Path path:paths.toList()){
                    if(path.equals(compiled))continue;
                    Path target=work.resolve(compiled.relativize(path));
                    if(Files.isDirectory(path,java.nio.file.LinkOption.NOFOLLOW_LINKS))Files.createDirectories(target);
                    else if(Files.isRegularFile(path,java.nio.file.LinkOption.NOFOLLOW_LINKS))Files.copy(path,target);
                }
            }
            Path input=Files.createTempFile("repository-input-",".txt");
            Files.writeString(input,test.input(),StandardCharsets.UTF_8);
            SandboxRunner.Result result;
            long timeout=(framework.equals("SPRING_BOOT")?Math.max(6,snapshot.executionSeconds()):snapshot.executionSeconds())*1000L;
            try {
                transcript.append("Step ").append(currentStep+1).append('/').append(totalSteps).append(" · Public test ").append(index+1).append(": RUNNING\n");
                result=sandbox.run("repository-python3",command,input,work,new SandboxRunner.Limits(timeout,timeout,512,1048576,32));
            } finally {Files.deleteIfExists(input);}
            try {
                String outcome;
                String actual=readBounded(result.stdout(),MAX_TEST_OUTPUT_CHARACTERS);
                String standardError=diagnostic(readBounded(result.stderr(),MAX_TEST_OUTPUT_CHARACTERS));
                if(Files.size(result.stdout())>1048576||Files.size(result.stderr())>1048576) outcome="OUTPUT_LIMIT_EXCEEDED";
                else if(result.exitCode()==124||result.wallMs()>timeout+1000) outcome="TIME_LIMIT_EXCEEDED";
                else if(result.exitCode()!=0) outcome="RUNTIME_ERROR";
                else outcome=OutputChecker.exact(test.expected().getBytes(StandardCharsets.UTF_8),Files.readAllBytes(result.stdout()))?"ACCEPTED":"WRONG_ANSWER";
                if(outcome.equals("ACCEPTED")) passed++;
                else if(firstFailure==null) { firstFailure=index+1; verdict=outcome; }
                currentStep++;
                transcript.append("Step ").append(currentStep).append('/').append(totalSteps).append(" · Public test ").append(index+1).append(": ").append(outcome.equals("ACCEPTED")?"PASSED":"FAILED ("+outcome+")").append('\n');
                appendOutput(transcript,"Input for test "+(index+1),bounded(test.input().isEmpty()?"(empty)":test.input(),MAX_TEST_DATA_CHARACTERS));
                appendOutput(transcript,"Expected output for test "+(index+1),bounded(test.expected().isEmpty()?"(empty)":test.expected(),MAX_TEST_DATA_CHARACTERS));
                appendOutput(transcript,"Actual output for test "+(index+1),actual.isEmpty()?"(empty)":actual);
                appendDiagnostic(diagnostics,"Diagnostics for test "+(index+1),standardError);
            } finally {Files.deleteIfExists(result.stdout());Files.deleteIfExists(result.stderr());}
            if(firstFailure!=null){
                transcript.append("Build stopped at failed public test ").append(firstFailure).append(".\n");
                return new JudgePipeline.Verdict(verdict,passed,firstFailure,transcript.toString(),diagnostics.toString());
            }
        }
        transcript.append("Build completed successfully.\n");
        return new JudgePipeline.Verdict(verdict,passed,firstFailure,transcript.toString(),diagnostics.toString());
    }

    private static void writeFiles(Snapshot snapshot,Path work)throws Exception{
        for(var entry:snapshot.files().entrySet()){
            Path path=work.resolve(entry.getKey()).normalize();
            if(!path.startsWith(work))throw new IllegalArgumentException("Repository path escaped workspace");
            Files.createDirectories(path.getParent());Files.writeString(path,entry.getValue(),StandardCharsets.UTF_8);
        }
    }

    private static String readBounded(Path file,int max) throws Exception {
        try(var in=Files.newInputStream(file)) {
            byte[] content=in.readNBytes(max);
            return new String(content,StandardCharsets.UTF_8)+(in.read()<0?"":"\n[Output truncated after "+max+" bytes.]\n");
        }
    }

    private static String diagnostic(String value){
        return value.lines().filter(line->!line.startsWith("[I]")&&!line.startsWith("[W]")).reduce("",(left,right)->left+right+"\n").strip();
    }

    private static void appendOutput(StringBuilder target,String label,String value){
        appendBounded(target,label,value,MAX_TRANSCRIPT_CHARACTERS);
    }

    private static void appendDiagnostic(StringBuilder target,String label,String value){
        appendBounded(target,label,value,MAX_DIAGNOSTIC_CHARACTERS);
    }

    private static void appendBounded(StringBuilder target,String label,String value,int limit){
        if(value==null||value.isBlank()||target.length()>=limit)return;
        String header=label+":\n";
        int remaining=limit-target.length();
        if(remaining<=header.length())return;
        target.append(header);
        remaining=limit-target.length();
        if(value.length()<=remaining-1)target.append(value).append('\n');
        else{
            String notice="\n[Output truncated at the display safety limit.]\n";
            int contentLength=Math.max(0,remaining-notice.length());
            target.append(value,0,Math.min(value.length(),contentLength)).append(notice);
        }
    }

    private static String bounded(String value,int limit){
        if(value==null||value.length()<=limit)return value;
        return value.substring(0,limit)+"\n[Output truncated after "+limit+" characters.]\n";
    }

    private static void validate(Snapshot snapshot) {
        if(snapshot.files()==null||snapshot.files().isEmpty()||snapshot.files().size()>200||snapshot.executionSeconds()<1||snapshot.executionSeconds()>15
            ||snapshot.entrypoint()==null||!java.util.List.of(".py",".java",".js").stream().anyMatch(snapshot.entrypoint()::endsWith)||!snapshot.files().containsKey(snapshot.entrypoint())) throw new IllegalArgumentException("Invalid repository snapshot");
        long total=0;
        for(var entry:snapshot.files().entrySet()) {
            String name=entry.getKey();
            if(name==null||name.length()>240||!name.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,79}(/[A-Za-z0-9_][A-Za-z0-9_.-]{0,79})*")) throw new IllegalArgumentException("Invalid repository path");
            String content=entry.getValue();
            if(content==null||content.indexOf('\0')>=0) throw new IllegalArgumentException("Invalid file content");
            int size=content.getBytes(StandardCharsets.UTF_8).length;
            total+=size;
            if(size>128*1024||total>2*1024*1024) throw new IllegalArgumentException("Repository exceeds limits");
        }
    }
}
