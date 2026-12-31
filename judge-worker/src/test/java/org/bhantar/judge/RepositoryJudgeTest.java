package org.bhantar.judge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RepositoryJudgeTest {
    @TempDir Path temp;

    @Test
    void compilationFailureIdentifiesItsBuildStepAndKeepsDiagnostics() throws Exception {
        SandboxRunner fake=(profile,argv,stdin,work,limits)->{
            try{
                Path out=Files.createTempFile(temp,"compile-out-",".txt");
                Path err=Files.createTempFile(temp,"compile-err-",".txt");
                Files.writeString(err,"Main.java:2: error: cannot find symbol\n");
                return new SandboxRunner.Result(1,out,err,1,1,1);
            }catch(java.io.IOException ex){throw new IllegalStateException(ex);}
        };
        var snapshot=new RepositoryJudge.Snapshot("src/main/java/Main.java",5,
            Map.of("src/main/java/Main.java","class Main {}\n","src/test/java/RepositoryTests.java","class RepositoryTests {}\n"),"SPRING_BOOT");
        var job=job("repository-springboot",snapshot);

        var result=new RepositoryJudge(fake).judge(job,Files.createDirectory(temp.resolve("compile")));

        assertEquals("COMPILATION_ERROR",result.name());
        assertTrue(result.output().contains("Step 1/2 · Java compilation: FAILED"));
        assertTrue(result.error().contains("cannot find symbol"));
    }

    @Test
    void frameworkTestFailureIncludesTheCompleteStageTranscript() throws Exception {
        SandboxRunner fake=(profile,argv,stdin,work,limits)->{
            try{
                assertEquals("repository-fastapi",profile);
                Path out=Files.createTempFile(temp,"test-out-",".txt");
                Path err=Files.createTempFile(temp,"test-err-",".txt");
                Files.writeString(out,"FAILED tests/test_repository.py::test_reconcile\n1 failed\n");
                Files.writeString(err,"AssertionError: expected 4, got 2\n");
                return new SandboxRunner.Result(1,out,err,1,1,1);
            }catch(java.io.IOException ex){throw new IllegalStateException(ex);}
        };
        var snapshot=new RepositoryJudge.Snapshot("app/main.py",5,
            Map.of("app/main.py","def main(): pass\n","tests/test_repository.py","def test_reconcile(): pass\n"),"FASTAPI");
        var job=job("repository-fastapi",snapshot);

        var result=new RepositoryJudge(fake).judge(job,Files.createDirectory(temp.resolve("tests")));

        assertEquals("WRONG_ANSWER",result.name());
        assertTrue(result.output().contains("Step 1/1 · Framework test suite: FAILED"));
        assertTrue(result.output().contains("1 failed"));
        assertTrue(result.error().contains("expected 4, got 2"));
    }

    private static WorkerApplication.Job job(String profile,RepositoryJudge.Snapshot snapshot) throws Exception {
        String source=new ObjectMapper().writeValueAsString(snapshot);
        return new WorkerApplication.Job(UUID.randomUUID(),UUID.randomUUID(),1,UUID.randomUUID(),
            profile,"EXACT",source,"source-hash","test-hash",List.of(new WorkerApplication.TestCase("case-1","","")));
    }
}
