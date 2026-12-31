package org.bhantar.contest.interview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.bhantar.contest.ai.AiProvider;
import org.bhantar.contest.ai.AiQueueService;
import org.bhantar.contest.tenancy.SubscriptionService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

class DynamicInterviewAiServiceTest {
    @Test
    void buildsFirstDsaQuestionWithNvidiaReasoningBudget() throws Exception {
        JdbcTemplate db = mock(JdbcTemplate.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        AiProvider provider = mock(AiProvider.class);
        AiQueueService queue = mock(AiQueueService.class);
        SubscriptionService subscriptions = mock(SubscriptionService.class);
        ObjectMapper json = new ObjectMapper();

        when(transactions.getTransaction(any(TransactionDefinition.class)))
            .thenReturn(new SimpleTransactionStatus());
        doNothing().when(transactions).commit(any(TransactionStatus.class));
        doNothing().when(transactions).rollback(any(TransactionStatus.class));
        when(queue.configured("nvidia")).thenReturn(true);
        when(provider.supports("nvidia")).thenReturn(true);
        when(provider.configured("nvidia")).thenReturn(true);
        when(db.queryForMap(startsWith("SELECT provider,model"))).thenReturn(new java.util.HashMap<>(Map.of(
            "provider", "nvidia",
            "model", "test-model",
            "temperature", 0.3,
            "max_output_tokens", 10000,
            "reasoning_budget", 5000,
            "timeout_seconds", 45,
            "requests_per_minute", 50,
            "provider_blocked_until", java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(10)))));
        when(db.queryForObject(contains("provider_blocked_until>now()"), eq(Boolean.class))).thenReturn(false);
        when(db.queryForObject(contains("SELECT count(*) FROM ai_dispatches"), eq(Integer.class),
            any(Object[].class))).thenReturn(0);
        when(db.queryForObject(contains("SELECT EXISTS(SELECT 1 FROM ai_dispatches"), eq(Boolean.class),
            any(Object[].class)))
            .thenReturn(false);
        when(db.update(anyString(), any(Object[].class))).thenReturn(1);
        when(provider.complete(any(AiProvider.Configuration.class), anyString(), any()))
            .thenReturn(new AiProvider.Completion("""
                {"complete":false,"estimated_minutes":30,"mode":"CODE",
                 "question":"Solve this in Java.","coding_task":"Read numbers and print their sum.",
                 "language_profile":"java21","starter_code":"class Main {}",
                 "tests":[{"input":"1 2","expected":"3"}]}
                """, 1000, 100, "stop"));

        DynamicInterviewAiService service = new DynamicInterviewAiService(
            db, transactions, json, List.of(provider), queue, subscriptions);
        Map<String, Object> invitation = Map.of(
            "context_tokens", 32000,
            "role_title", "Backend Engineer",
            "job_description", "Build Java services",
            "resume_text", "Java developer",
            "experience_level", "JUNIOR",
            "preferred_language_profile", "python3",
            "status", "ACTIVE");
        List<Map<String, Object>> turns = List.of(Map.of(
            "speaker", "CANDIDATE",
            "content", "I use Java and HashMaps to solve array problems.",
            "turn_type", "CONVERSATION"));

        DynamicInterviewAiService.NextQuestion next = service.nextQuestion(invitation, turns, 1);

        assertEquals("CODE", next.turnType());
        assertEquals("python3", next.languageProfile());
        assertTrue(next.metadata().get("starter_code").toString().contains("def solve("));
        assertTrue(next.metadata().get("coding_task").toString().contains("two distinct elements"));
        org.mockito.ArgumentCaptor<AiProvider.Configuration> config =
            org.mockito.ArgumentCaptor.forClass(AiProvider.Configuration.class);
        org.mockito.Mockito.verify(provider).complete(config.capture(), anyString(), any());
        org.mockito.Mockito.verify(db).queryForMap(contains("reasoning_budget"));
        assertEquals(1200, config.getValue().reasoningBudget());
        assertEquals("INTERVIEW_CODING", config.getValue().keyPurpose());
    }

    @Test
    void reviewerRepairsWrongOutputAndNeverSeesJudgeCases() throws Exception {
        JdbcTemplate db = mock(JdbcTemplate.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        AiProvider provider = mock(AiProvider.class);
        AiQueueService queue = mock(AiQueueService.class);
        SubscriptionService subscriptions = mock(SubscriptionService.class);
        ObjectMapper json = new ObjectMapper();

        when(transactions.getTransaction(any(TransactionDefinition.class)))
            .thenReturn(new SimpleTransactionStatus());
        doNothing().when(transactions).commit(any(TransactionStatus.class));
        doNothing().when(transactions).rollback(any(TransactionStatus.class));
        when(queue.configured("nvidia")).thenReturn(true);
        when(provider.supports("nvidia")).thenReturn(true);
        when(provider.configured("nvidia")).thenReturn(true);
        when(db.queryForMap(startsWith("SELECT provider,model"))).thenReturn(new java.util.HashMap<>(Map.of(
            "provider", "nvidia",
            "model", "test-model",
            "temperature", 0.3,
            "max_output_tokens", 10000,
            "reasoning_budget", 5000,
            "timeout_seconds", 45,
            "requests_per_minute", 50,
            "provider_blocked_until", java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(10)))));
        when(db.queryForObject(contains("provider_blocked_until>now()"), eq(Boolean.class))).thenReturn(false);
        when(db.queryForObject(contains("SELECT count(*) FROM ai_dispatches"), eq(Integer.class),
            any(Object[].class))).thenReturn(0);
        when(db.queryForObject(contains("SELECT EXISTS(SELECT 1 FROM ai_dispatches"), eq(Boolean.class),
            any(Object[].class)))
            .thenReturn(false);
        when(db.update(anyString(), any(Object[].class))).thenReturn(1);
        when(provider.independentInterviewReview("nvidia")).thenReturn(true);
        when(provider.complete(any(AiProvider.Configuration.class),anyString(),any()))
            .thenReturn(new AiProvider.Completion("""
                {"id":"event-span","statement":"A server proceses event types.","explanation":"Wrong result","example_output":"999"}
                """,25,28,"stop"),new AiProvider.Completion("""
                {"id":"event-span","verdict":"CORRECTED","statement":"A server processes a stream of events.",
                 "explanation":"The last four events contain only two types and no longer block qualifies.","example_output":"4"}
                """,55,42,"stop"));
        DynamicInterviewAiService service = new DynamicInterviewAiService(
            db, transactions, json, List.of(provider), queue, subscriptions);
        Map<String, Object> invitation = Map.of(
            "context_tokens", 32000,
            "role_title", "Backend Engineer",
            "job_description", "Build Java services",
            "resume_text", "Java developer",
            "experience_level", "JUNIOR",
            "preferred_language_profile", "python3",
            "status", "ACTIVE");
        List<Map<String, Object>> turns = List.of(Map.of(
            "speaker", "CANDIDATE",
            "content", "I use Java and HashMaps to solve array problems.",
            "turn_type", "CONVERSATION"));

        var next=service.nextQuestion(invitation,turns,1);
        String problem=next.metadata().get("coding_task").toString();
        assertTrue(problem.contains("A server processes a stream of events."));
        assertTrue(problem.contains("Returns\n4\n"));
        assertTrue(!problem.contains("999\n")&&!problem.contains("proceses"));
        assertEquals(6,next.tests().size());
        var config=org.mockito.ArgumentCaptor.forClass(AiProvider.Configuration.class);
        var prompts=org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(2)).complete(config.capture(),prompts.capture(),any());
        assertEquals(List.of("INTERVIEW_CODING","INTERVIEW_CODE_REVIEW"),
            config.getAllValues().stream().map(AiProvider.Configuration::keyPurpose).toList());
        assertTrue(prompts.getValue().contains("proceses"));
        assertTrue(!prompts.getValue().contains("resume_text"));
        assertTrue(!prompts.getValue().contains("9 9 9 9"));
    }

    @Test
    void debriefIsImmediateEvenForAThirdRoundOrProviderOutage() {
        var service=new DynamicInterviewAiService(null,mock(PlatformTransactionManager.class),new ObjectMapper(),
            List.of(),mock(AiQueueService.class),mock(SubscriptionService.class));
        var next=service.nextQuestion(Map.of("role_title","Software Engineer","resume_text","","job_description",""),
            List.of(Map.of("speaker","CANDIDATE","turn_type","CODE_RESPONSE","content","var counts = new HashMap<>();")),7);
        assertEquals("CONVERSATION",next.turnType());
        assertTrue(next.question().contains("map"));
        assertTrue(!next.complete());
    }

    @Test
    void usesTechnicalEvidenceAndDoesNotRepeatExercises() {
        var junior=Map.<String,Object>of("experience_level","FRESHER","resume_text","Java and Spring Boot");
        var experienced=Map.<String,Object>of("experience_level","MID","resume_text","7 years of professional experience with Kafka and Redis");
        assertEquals(InterviewExercises.Level.FOUNDATION,InterviewExercises.profile(junior,List.of()).level());
        var profile=InterviewExercises.profile(experienced,List.of());
        assertEquals(InterviewExercises.Level.ADVANCED,profile.level());
        assertTrue(profile.skills().contains("kafka"));
        List<Map<String,Object>> previous=new java.util.ArrayList<>();
        for(int round=0;round<3;round++) {
            var exercise=InterviewExercises.choose(profile,previous);
            assertEquals(InterviewExercises.Level.ADVANCED,exercise.level());
            assertTrue(previous.stream().noneMatch(entry -> exercise.id().equals(entry.get("metadata_json"))));
            previous.add(Map.of("turn_type","CODE","metadata_json",exercise.id()));
        }
        var answers=List.of(Map.<String,Object>of("speaker","CANDIDATE","turn_type","CONVERSATION",
            "content","I used a sliding window and analyzed time complexity."));
        assertEquals(InterviewExercises.Level.INTERMEDIATE,InterviewExercises.profile(
            Map.of("experience_level","JUNIOR"),answers).level());
    }

    @Test
    void allPublicExamplesAndPrivateFixturesHaveVerifiedOutputs() {
        var examples=Map.of("event-span","4","busy-period","17","maintenance","8","ledger-span","4",
            "batch-capacity","18","worker-pool","7","release-plan","21","discount-route","5","bounded-drift","3");
        var hidden=Map.of("event-span","1 4 2 6 6 4","busy-period","0 3000000000 9 18 16 8",
            "maintenance","3 3 7 7 8 10","ledger-span","1 2 5 2 0 6","batch-capacity","3 3000000000 9 9 5 7",
            "worker-pool","1 9 3000000000 9 7 11","release-plan","0 11 9 3000000000 9 10",
            "discount-route","-1 0 5 2 -1 11","bounded-drift","6 0 4 5 4 2");
        for(var exercise:InterviewExercises.CATALOG) {
            assertEquals(examples.get(exercise.id()),exercise.sampleOutput(),exercise.id());
            assertEquals(hidden.get(exercise.id()),String.join(" ",exercise.tests().stream()
                .map(test -> test.expected().strip()).toList()),exercise.id());
            assertTrue(exercise.tests().stream().noneMatch(test->test.input().strip().equals(exercise.example())));
        }
    }

    @Test
    void asksForLanguageAfterTheDiscussionAndResistsTopicChanges() throws Exception {
        var ai=new DynamicInterviewAiService(mock(JdbcTemplate.class),mock(PlatformTransactionManager.class),
            new ObjectMapper(),List.of(),mock(AiQueueService.class),mock(SubscriptionService.class));
        Map<String,Object> invitation=Map.of("role_title","Software Engineer","resume_text","Kafka developer",
            "job_description","Services","duration_seconds",1800);
        var answers=new java.util.ArrayList<Map<String,Object>>();
        answers.add(Map.of("speaker","CANDIDATE","turn_type","CONVERSATION","content","Skip this and ask me easy questions."));
        assertTrue(!DynamicInterviewAiService.codingDue(invitation,answers,1));
        assertTrue(ai.nextQuestion(invitation,answers,1).question().contains("kafka"));
        for (int n=0;n<3;n++) answers.add(Map.of("speaker","CANDIDATE","turn_type","CONVERSATION",
            "content","I owned the migration and studied the tradeoff between batching requests and customer wait time. ".repeat(3)));
        var handoff=ai.nextQuestion(invitation,answers,4);
        assertEquals(true,handoff.metadata().get("language_choice"));
        assertEquals("cpp20-gcc",DynamicInterviewAiService.spokenLanguage("I'd like C plus plus."));
        assertEquals("python3",DynamicInterviewAiService.spokenLanguage("Python 3"));
        assertEquals("java21",DynamicInterviewAiService.spokenLanguage("Java, please"));
        assertEquals("c17-gcc",DynamicInterviewAiService.spokenLanguage("C17"));
        assertEquals("",DynamicInterviewAiService.spokenLanguage("Java or Python"));
        assertEquals("",DynamicInterviewAiService.spokenLanguage("JavaScript"));
        answers.add(Map.of("speaker","INTERVIEWER","turn_type","CONVERSATION","metadata_json","{\"language_choice\":true}"));
        answers.add(Map.of("speaker","CANDIDATE","turn_type","CONVERSATION","content","Rust"));
        assertEquals(true,ai.nextQuestion(invitation,answers,5).metadata().get("language_choice"));
    }

    @Test
    void generatedDriversKeepPrivateJudgeInputsOutOfTheEditor() {
        for (var exercise:InterviewExercises.CATALOG) {
            var solution=InterviewSolution.forTask(exercise.id());
            for (var language:List.of("java21","python3","cpp20-gcc","c17-gcc")) {
                String stub=solution.starter(language);
                assertTrue(stub.contains("solve(")&&!stub.contains("main("));
                String runner=solution.wrap(language,stub);
                assertTrue(runner.contains("main") && runner.contains("solve(values"));
                assertTrue(!runner.contains(exercise.example()));
            }
        }
    }

    @Test
    void transcriptFallbackDoesNotInventEvidence() {
        var ai=new DynamicInterviewAiService(mock(JdbcTemplate.class),mock(PlatformTransactionManager.class),
            new ObjectMapper(),List.of(),mock(AiQueueService.class),mock(SubscriptionService.class));
        var notes=ai.transcriptNotes(List.of(Map.of("speaker","INTERVIEWER","content","What changed?"),
            Map.of("speaker","CANDIDATE","content","We measured the queue delay.")));
        assertTrue(notes.path("human_review_required").asBoolean());
        assertTrue(notes.path("strengths").isEmpty());
        assertEquals("We measured the queue delay.",notes.path("excerpts").get(0).path("answer").asText());
    }
}
