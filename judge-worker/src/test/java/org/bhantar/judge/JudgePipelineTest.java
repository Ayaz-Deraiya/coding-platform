package org.bhantar.judge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JudgePipelineTest {
    @TempDir Path temp;
    @Test void exactAndTokenCheckersHaveDifferentWhitespacePolicies() {
        byte[] expected = "1  2\n".getBytes(StandardCharsets.UTF_8);
        byte[] actual = "1\n2".getBytes(StandardCharsets.UTF_8);
        assertFalse(OutputChecker.exact(expected,actual));
        assertTrue(OutputChecker.tokens(expected,actual));
    }
    @Test void exactCheckerIgnoresTrailingWhitespaceAndLineEndings() {
        assertTrue(OutputChecker.exact("25\n".getBytes(StandardCharsets.UTF_8), "25".getBytes(StandardCharsets.UTF_8)));
        assertTrue(OutputChecker.exact("25\r\n".getBytes(StandardCharsets.UTF_8), "25\n".getBytes(StandardCharsets.UTF_8)));
        assertFalse(OutputChecker.exact("25".getBytes(StandardCharsets.UTF_8), "26\n".getBytes(StandardCharsets.UTF_8)));
    }
    @Test void pipelineStopsOnWrongAnswer() throws Exception {
        SandboxRunner fake = (profile,argv,stdin,work,limits) -> {
            try {
                Path out = Files.createTempFile(temp,"out",".txt");
                Path err = Files.createTempFile(temp,"err",".txt");
                Files.writeString(out,"wrong");
                return new SandboxRunner.Result(0,out,err,1,1,1);
            } catch (java.io.IOException ex) { throw new IllegalStateException(ex); }
        };
        var job = new WorkerApplication.Job(UUID.randomUUID(),UUID.randomUUID(),1,UUID.randomUUID(),
            "python3","EXACT","print('wrong')","hash","hash",List.of(new WorkerApplication.TestCase("001","","right")));
        var result = new JudgePipeline(fake).judge(job,Files.createDirectory(temp.resolve("job")));
        assertEquals("WRONG_ANSWER",result.name());
        assertEquals(0,result.passed());
        assertEquals(1,result.failedTestCase());
    }
    @Test void partialEvaluationRunsEveryTestAndRespectsLimits() throws Exception {
        SandboxRunner fake=(profile,argv,input,work,limits)->{
            try {
                assertEquals(1000,limits.wallMs());assertEquals(128,limits.memoryMiB());
                Path out=Files.createTempFile(temp,"out",".txt"),err=Files.createTempFile(temp,"err",".txt");
                Files.writeString(out,Files.readString(input));return new SandboxRunner.Result(0,out,err,1,1,1);
            }catch(java.io.IOException ex){throw new IllegalStateException(ex);}
        };
        var job=new WorkerApplication.Job(UUID.randomUUID(),UUID.randomUUID(),1,UUID.randomUUID(),"python3","EXACT","print(input())","hash","hash",
            List.of(new WorkerApplication.TestCase("001","wrong","expected"),new WorkerApplication.TestCase("002","ok","ok")),new WorkerApplication.Evaluation(1000,128,true));
        var verdict=new JudgePipeline(fake).judge(job,Files.createDirectory(temp.resolve("partial")));
        assertEquals("WRONG_ANSWER",verdict.name());assertEquals(1,verdict.passed());assertEquals(1,verdict.failedTestCase());
    }
}
