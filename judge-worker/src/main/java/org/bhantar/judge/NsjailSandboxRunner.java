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
        verifyRepositoryProfile();
    }
    public static void verifyRepositoryProfile() throws Exception {
        Map<String,Map<String,String>> projects=Map.of(
            "FASTAPI",Map.of(
                "main.py","print('ready')\n",
                "app/services/service.py","def solve(value): return {'result':value['number']*2}\n",
                "app/api.py","from fastapi import FastAPI\nfrom app.services.service import solve\napp=FastAPI()\n@app.post('/double')\ndef run(value: dict): return solve(value)\n",
                "tests/public_cases.json","[{\"name\":\"double\",\"method\":\"POST\",\"path\":\"/double\",\"request\":{\"number\":3},\"expected\":{\"result\":6}}]",
                "tests/test_repository.py","import json\nfrom pathlib import Path\nfrom app.services.service import solve\ndef test_public_cases():\n cases=json.loads((Path(__file__).parent/'public_cases.json').read_text())\n for case in cases: assert solve(case['request'])==case['expected'],case['name']\n"),
            "EXPRESS",Map.of(
                "main.js","console.log('ready');\n",
                "src/routes/evaluation.js","const express=require('express'); const router=express.Router(); router.post('/double',(req,res)=>res.json({result:req.body.number*2})); module.exports=router;\n",
                "tests/public_cases.json","[{\"name\":\"double\",\"method\":\"POST\",\"path\":\"/double\",\"request\":{\"number\":3},\"expected\":{\"result\":6}}]",
                "tests/repository.test.js","const assert=require('node:assert/strict'); const fs=require('node:fs'); const mocks=require('node-mocks-http'); const router=require('../src/routes/evaluation'); const cases=JSON.parse(fs.readFileSync('tests/public_cases.json','utf8')); for(const item of cases){const req=mocks.createRequest({method:item.method,url:item.path,body:item.request}); const res=mocks.createResponse(); router.handle(req,res,error=>{if(error)throw error;}); assert.equal(res.statusCode,200,item.name); assert.deepEqual(res._getJSONData(),item.expected,item.name);}\n"),
            "SPRING_BOOT",Map.of(
                "Main.java","public class Main { public static void main(String[] args) { System.out.println(\"{\\\"result\\\":6}\"); } }\n",
                "tests/public_cases.json","[{\"name\":\"double\",\"request\":{\"number\":3},\"expected\":{\"result\":6}}]",
                "src/test/java/RepositoryTests.java","import static org.junit.jupiter.api.Assertions.assertEquals;\nimport com.fasterxml.jackson.databind.JsonNode;\nimport com.fasterxml.jackson.databind.ObjectMapper;\nimport java.io.ByteArrayInputStream;\nimport java.io.ByteArrayOutputStream;\nimport java.io.PrintStream;\nimport java.nio.charset.StandardCharsets;\nimport java.nio.file.Files;\nimport java.nio.file.Path;\nimport org.junit.jupiter.api.Test;\nclass RepositoryTests { @Test void publicCasePasses() throws Exception { var mapper=new ObjectMapper(); var item=mapper.readTree(Files.readString(Path.of(\"/work/tests/public_cases.json\"))).get(0); var previousIn=System.in; var previousOut=System.out; var previousErr=System.err; var output=new ByteArrayOutputStream(); try(var capturedOut=new PrintStream(output); var capturedErr=new PrintStream(new ByteArrayOutputStream())) { System.setIn(new ByteArrayInputStream(item.get(\"request\").toString().getBytes(StandardCharsets.UTF_8))); System.setOut(capturedOut); System.setErr(capturedErr); Main.main(new String[0]); } finally { System.setIn(previousIn); System.setOut(previousOut); System.setErr(previousErr); } assertEquals(item.get(\"expected\"),mapper.readTree(output.toString(StandardCharsets.UTF_8))); } }\n"));
        for(var item:projects.entrySet()){
            String framework=item.getKey();
            Path repository=Files.createTempDirectory("judge-repository-profile-");
            try{
                Files.setPosixFilePermissions(repository,java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
                String entry=framework.equals("SPRING_BOOT")?"Main.java":framework.equals("EXPRESS")?"main.js":"main.py";
                var source=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(new RepositoryJudge.Snapshot(entry,5,item.getValue(),framework));
                String profile="repository-"+framework.toLowerCase(java.util.Locale.ROOT);
                var job=new WorkerApplication.Job(UUID.randomUUID(),UUID.randomUUID(),1,UUID.randomUUID(),profile,"EXACT",source,"","",List.of(new WorkerApplication.TestCase("self-test","","")));
                var result=new JudgePipeline(new NsjailSandboxRunner()).judge(job,repository,true);
                if(!result.name().equals("ACCEPTED"))throw new IllegalStateException("Repository "+framework+" build profile failed: "+result.name()+" "+result.error()+" "+result.output());
            }finally{
                try(var walk=Files.walk(repository)){walk.sorted(java.util.Comparator.reverseOrder()).forEach(path->{try{Files.deleteIfExists(path);}catch(Exception ignored){}});}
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
                "--bindmount_ro","/dev/urandom:/dev/urandom",
                "repository-python3".equals(profile)?"--bindmount_ro":"--bindmount",workDir.toString() + ":/work",
                "--use_cgroupv2","--cgroup_mem_max",Long.toString(limits.memoryMiB() * 1024 * 1024),
                "--cgroup_pids_max",Integer.toString(limits.processes()),"--cgroup_cpu_ms_per_sec","1000",
                "--time_limit",Long.toString(Math.max(1,(limits.wallMs()+999)/1000)),
                "--rlimit_cpu",Long.toString(Math.max(1,(limits.cpuMs()+999)/1000)),
                "--rlimit_fsize",Long.toString(Math.max(1,(limits.outputBytes()+1048575)/1048576)),
                "--rlimit_nofile",argv.getFirst().contains("/java-21-openjdk-")&&profile.startsWith("repository-")?"128":"64"));
            cmd.add("--seccomp_policy"); cmd.add(POLICY.toString());
            cmd.add("--");
            cmd.addAll(argv);
            Path out = Files.createTempFile("judge-out-",".txt"), err = Files.createTempFile("judge-err-",".txt");
            ProcessBuilder builder = new ProcessBuilder(cmd).redirectOutput(out.toFile()).redirectError(err.toFile());
            builder.environment().clear();
            builder.environment().put("PATH","/usr/bin:/bin");
            builder.environment().put("HOME","/work");
            builder.environment().put("NODE_PATH","/usr/share/online-judge/node/node_modules");
            builder.environment().put("LANG","C.UTF-8");
            if ("java21".equals(profile)||"repository-java-compile".equals(profile)||argv.getFirst().contains("/java-21-openjdk-")) builder.environment().put("LD_LIBRARY_PATH","/usr/lib/jvm/java-21-openjdk-amd64/lib");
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
