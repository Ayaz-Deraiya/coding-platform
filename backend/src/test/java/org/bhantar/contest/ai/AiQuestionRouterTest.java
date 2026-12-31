package org.bhantar.contest.ai;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class AiQuestionRouterTest {
    private static final String SCREENSHOT="how to get current data time in spring boot ?";

    @Test void standaloneProgrammingQuestionsDoNotRetrieveRepositoryFiles() throws Exception {
        JdbcTemplate db=mock(JdbcTemplate.class);
        AiContextService context=new AiContextService(db,new ObjectMapper());
        var scope=Map.<String,Object>of("framework","SPRING_BOOT","repository_name","Checkout Pricing Service","statement_md","Unrelated pricing requirements");
        String prompt=context.build(UUID.randomUUID(),scope,SCREENSHOT,"src/main/java/Pricing.java","private int tax;",6000);
        assertTrue(AiQuestionRouter.generalContext(prompt));
        assertTrue(prompt.contains(SCREENSHOT));
        assertFalse(prompt.contains("Pricing"));
        assertFalse(prompt.contains("tax"));
        verifyNoInteractions(db);
    }

    @Test void recognizesConceptsWithoutMisclassifyingRepositoryQuestions(){
        assertTrue(AiQuestionRouter.generalQuestion(SCREENSHOT));
        assertTrue(AiQuestionRouter.generalQuestion("What is dependency injection in Spring Boot?"));
        assertTrue(AiQuestionRouter.generalQuestion("What is a REST API?"));
        assertTrue(AiQuestionRouter.generalQuestion("How to create a list in Python?"));
        assertTrue(AiQuestionRouter.generalQuestion("How to fix NullPointerException in Java?"));
        assertFalse(AiHintGuard.inventoryQuestion("What is a REST API?"));
        assertFalse(AiQuestionRouter.generalQuestion("Why is my current service returning an incorrect value in Java?"));
        assertFalse(AiQuestionRouter.generalQuestion("How to calculate this discount in Java?"));
        assertFalse(AiQuestionRouter.generalQuestion("How many services are there and how many functions in each service?"));
        assertFalse(AiQuestionRouter.generalQuestion("Give me the complete solution to this challenge"));
    }

    @Test void generalFollowUpUsesOnlyThePreviousGeneralAnswer() throws Exception {
        UUID id=UUID.randomUUID();JdbcTemplate db=mock(JdbcTemplate.class);
        when(db.queryForList("SELECT question,response_text,context_text FROM ai_requests WHERE workspace_id=? AND status='COMPLETED' ORDER BY created_at DESC LIMIT 1",id))
            .thenReturn(List.of(Map.of("question",SCREENSHOT,"response_text","Use `Instant.now()`.","context_text",AiQuestionRouter.GENERAL_PREFIX)));
        AiContextService context=new AiContextService(db,new ObjectMapper());
        String prompt=context.build(id,Map.of("framework","SPRING_BOOT"),"What about UTC?","src/main/java/Service.java",null,6000);
        assertTrue(AiQuestionRouter.generalContext(prompt));
        assertTrue(prompt.contains("Instant.now()"));
        assertTrue(prompt.contains("What about UTC?"));
        verify(db).queryForList("SELECT question,response_text,context_text FROM ai_requests WHERE workspace_id=? AND status='COMPLETED' ORDER BY created_at DESC LIMIT 1",id);
        verifyNoMoreInteractions(db);
    }

    @Test void openVocabularyQuestionsAndExplicitModes(){
        List<String> questions=List.of(
            "i want to convert string to integer in spring boot how to do that ?",
            "string to integer spring boot",
            "Can you teach me lexical scoping?",
            "Explain Kotlin sealed interfaces",
            "I need to parse dates in Java",
            "JavaScript array reduce syntax",
            "how many methods can a Java class have?");
        var scope=Map.<String,Object>of("repository_name","Warehouse Inventory Ledger","framework","SPRING_BOOT");
        for(String question:questions)assertTrue(AiQuestionRouter.generalQuestion(question,scope),question);
        assertFalse(AiQuestionRouter.generalQuestion("How do I calculate warehouse inventory in Java?",scope));
        assertFalse(AiQuestionRouter.generalQuestion("Tell me the endpoints of this codebase",scope));
        assertFalse(AiQuestionRouter.generalQuestion("Give me the answer",scope));
        String answer="Use \u0060Integer.parseInt()\u0060.\n\n\u0060\u0060\u0060java\nint number = Integer.parseInt(\"123\");\n\u0060\u0060\u0060";
        assertEquals(answer,AiHintGuard.safe(questions.getFirst(),answer,false));
        assertFalse(AiHintGuard.safe(questions.getFirst(),answer,true).contains("Integer.parseInt"));
        assertFalse(AiAnswerQuality.acceptable(AiHintGuard.safe(questions.getFirst(),answer,true),"stop",true));
    }
    @Test void stableDateTimeAnswersAreDirectCorrectAndUseNoProvider(){
        String answer=AiProgrammingKnowledge.answer(SCREENSHOT,"SPRING_BOOT");
        assertNotNull(answer);
        assertTrue(answer.contains("LocalDateTime.now()"));
        assertTrue(answer.contains("Instant.now()"));
        assertTrue(answer.contains("Clock"));
        assertEquals(answer,AiHintGuard.safe(SCREENSHOT,answer));
        assertTrue(AiProgrammingKnowledge.answer("How to get current date time in Python?","FASTAPI").contains("datetime.now(timezone.utc)"));
        assertTrue(AiProgrammingKnowledge.answer("How to get current date time in JavaScript?","EXPRESS").contains("new Date()"));
        assertNull(AiProgrammingKnowledge.answer("How to format current datetime in Java?","SPRING_BOOT"));
        assertNull(AiProgrammingKnowledge.answer("How to fix the date time in this repository?","SPRING_BOOT"));
    }

    @Test void rejectsPlanningOnlyTruncationAndReasoningLeakage(){
        String screenshotAnswer="I'll start by examining the available code and test data to understand the current implementation and identify what needs to be fixed. Let me first explore the repository structure and existing files.";
        assertFalse(AiAnswerQuality.acceptable(screenshotAnswer,"stop",true));
        assertFalse(AiAnswerQuality.acceptable("Please provide the repository's source files.","stop",true));
        assertFalse(AiAnswerQuality.acceptable("Use `Instant.now()`.","length",true));
        assertFalse(AiAnswerQuality.acceptable("<think>I need to inspect", "stop",true));
        String answer="Use `Instant.now()` for a UTC instant.";
        assertTrue(AiAnswerQuality.acceptable("<think>private reasoning</think>"+answer,"stop",true));
        assertEquals(answer,AiAnswerQuality.clean("<think>private reasoning</think>"+answer));
        assertFalse(AiHintGuard.safe(SCREENSHOT,screenshotAnswer).contains("examining"));
    }
}
