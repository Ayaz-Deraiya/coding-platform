package org.bhantar.contest.ai;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class AiRepositoryInventoryTest {
    private static final String QUESTION="how many services are there and in each service how many function are there";

    @Test void answersRepositoryWideTypeUsageFromActualClasses(){
        String question="list down all the classes in which object of service class is used";
        assertFalse(AiQuestionRouter.generalQuestion(question));
        assertFalse(AiRepositoryInventory.serviceQuestion(question));
        assertTrue(AiQuestionRouter.generalQuestion("How to use a service class in Spring Boot?"));
        JdbcTemplate db=mock(JdbcTemplate.class);
        UUID workspace=UUID.randomUUID();
        when(db.queryForList("SELECT path,content FROM contestant_workspace_files WHERE workspace_id=? ORDER BY path",workspace)).thenReturn(List.of(
            Map.of("path","src/main/java/Service.java","content","class Service { static void solve() {} }"),
            Map.of("path","src/main/java/EvaluationController.java","content","class EvaluationController { void evaluate() { Service.solve(); } }"),
            Map.of("path","src/main/java/Worker.java","content","class Worker { private final Service service; Worker(Service service){ this.service=service; } }"),
            Map.of("path","src/main/java/Unrelated.java","content","class Unrelated { String text=\"Service.solve()\"; /* Service service; */ }"),
            Map.of("path","src/test/java/ExampleTest.java","content","class ExampleTest { Service service; }")
        ));
        var context=new AiContextService(db,new ObjectMapper());
        String answer=assertDoesNotThrow(()->context.exactAnswer(workspace,Map.of("framework","SPRING_BOOT"),question,null));
        assertTrue(answer.contains("2 referencing classes"),answer);
        assertTrue(answer.contains("`EvaluationController`"),answer);
        assertTrue(answer.contains("qualified access"),answer);
        assertTrue(answer.contains("`Worker`"),answer);
        assertTrue(answer.contains("type reference"),answer);
        assertFalse(answer.contains("Unrelated"));
        assertFalse(answer.contains("ExampleTest"));
        assertEquals(answer,AiHintGuard.safe(question,answer,true));
        assertEquals(answer,AiHintGuard.safe("Where is Service used?",answer,true));
    }

    @Test void exactAnswerCountsFlatSpringBusinessClassesFromTheRepository(){
        JdbcTemplate db=mock(JdbcTemplate.class);
        UUID workspace=UUID.randomUUID();
        when(db.queryForList("SELECT path,content FROM contestant_workspace_files WHERE workspace_id=? ORDER BY path",workspace)).thenReturn(List.of(
            Map.of("path","README.md","content","The README describes five services."),
            Map.of("path","src/main/java/Service.java","content","class Service { static void solve() {} }"),
            Map.of("path","src/main/java/Records.java","content","class Records { Records() {} static void normalize() {} static void ordered() {} }"),
            Map.of("path","src/main/java/Stock.java","content","class Stock { static void apply() {} static void reorder() {} }"),
            Map.of("path","src/main/java/EvaluationController.java","content","class EvaluationController { void evaluate() {} }"),
            Map.of("path","src/main/java/Data.java","content","class Data { static int number(){return 0;} }"),
            Map.of("path","src/test/java/ServiceTest.java","content","@Service class ServiceTest { void test(){} }")
        ));
        var context=new AiContextService(db,new ObjectMapper());
        String answer=assertDoesNotThrow(()->context.exactAnswer(workspace,Map.of("framework","SPRING_BOOT","editable_paths","[\"src/main/java/\"]","restricted_paths","[\"src/main/java/Data.java\"]"),QUESTION,null));
        assertTrue(answer.contains("0 Spring `@Service` classes"));
        assertTrue(answer.contains("3 service-layer classes"));
        assertTrue(answer.contains("`Service` — 1 method"));
        assertTrue(answer.contains("`Records` — 2 methods"));
        assertTrue(answer.contains("`Stock` — 2 methods"));
        assertFalse(answer.contains("EvaluationController"));
        assertFalse(answer.contains("Data.java"));
        assertFalse(answer.contains("ServiceTest"));
        assertEquals(answer.strip(),AiHintGuard.safe(QUESTION,answer));
        String selected=assertDoesNotThrow(()->context.exactAnswer(workspace,Map.of("framework","SPRING_BOOT","editable_paths","[\"src/main/java/\"]","restricted_paths","[\"src/main/java/Data.java\"]"),"How many methods are in this service?","src/main/java/Stock.java"));
        assertTrue(selected.contains("`Stock` — 2 methods"));
        assertFalse(selected.contains("Records"));
    }

    @Test void handlesActualServiceAnnotationsAndOverloadedMethods(){
        var result=AiRepositoryInventory.describe(List.of(
            new AiCodeRetriever.SourceFile("src/main/java/Order.java","@org.springframework.stereotype.Service class Order { Order() {} void save() {} void save(int away) {} }"),
            new AiCodeRetriever.SourceFile("src/main/java/Controller.java","class Controller { void handle() {} }")),"SPRING_BOOT",path->true);
        assertTrue(result.contains("1 Spring `@Service` class"));
        assertTrue(result.contains("`Order` — 2 methods"));
        assertFalse(result.contains("Controller.java"));
    }

    @Test void countsNamedFunctionsInFastApiAndExpressServiceModules(){
        var python=AiRepositoryInventory.describe(List.of(
            new AiCodeRetriever.SourceFile("app/services/pricing.py","def quote():\n    def helper(): pass\n    return 0\n\nasync def tax(): pass\n"),
            new AiCodeRetriever.SourceFile("app/api.py","def route(): pass\n")),"FASTAPI",path->true);
        assertTrue(python.contains("1 service module"));
        assertTrue(python.contains("`pricing.py` — 2 functions"));
        assertFalse(python.contains("helper"));
        var javascript=AiRepositoryInventory.describe(List.of(
            new AiCodeRetriever.SourceFile("src/services/stock.js","function apply() {}\nconst reorder = () => { const nested = () => {}; };\n"),
            new AiCodeRetriever.SourceFile("src/routes/api.js","function route() {}")),"EXPRESS",path->true);
        assertTrue(javascript.contains("`stock.js` — 2 functions"));
        assertFalse(javascript.contains("`nested`"));
    }
}
