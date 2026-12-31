package org.bhantar.contest.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class AiCodeRetrieverTest {
    private final AiCodeRetriever retriever=new AiCodeRetriever();

    @Test
    void ranksCodeThatMatchesTheQuestionAndProblemRequirements(){
        var files=List.of(
            new AiCodeRetriever.SourceFile("src/inventory/service.py","""
                def reconcile_events(events):
                    seen_event_ids = set()
                    for event in events:
                        if event["id"] in seen_event_ids:
                            continue
                        seen_event_ids.add(event["id"])
                        apply_event(event)
                """),
            new AiCodeRetriever.SourceFile("src/reports/reorder.py","""
                def build_reorder_report(stock, thresholds):
                    return sorted(sku for sku, quantity in stock.items() if quantity <= thresholds.get(sku, 0))
                """)
        );

        List<AiCodeRetriever.CodeChunk> result=retriever.retrieve(files,
            "Why are duplicate scanner event IDs applied repeatedly?",
            "Event IDs are globally unique; apply only the first event with each ID.",
            "",5);

        assertFalse(result.isEmpty());
        assertEquals("src/inventory/service.py",result.get(0).path());
        assertTrue(result.get(0).text().contains("seen_event_ids"));
    }

    @Test
    void splitsLargeFilesIntoBoundedOverlappingRetrievableChunks(){
        String content="def process_event(event_id):\n"+"    update_inventory(event_id)\n".repeat(300);

        List<AiCodeRetriever.CodeChunk> result=retriever.retrieve(
            List.of(new AiCodeRetriever.SourceFile("src/inventory/service.py",content)),
            "process event inventory event_id","","",5);

        assertEquals(2,result.size());
        assertTrue(result.stream().allMatch(chunk->chunk.text().length()<=2200));
        assertTrue(result.stream().allMatch(chunk->chunk.startLine()<=chunk.endLine()));
    }

    @Test
    void returnsFiveRelevantChunksAcrossDifferentRepositoryFiles(){
        var files=List.of(
            new AiCodeRetriever.SourceFile("app/service.py","def reconcile_inventory_event(events): return events"),
            new AiCodeRetriever.SourceFile("app/routes.py","def reconcile_inventory_event_route(events): return events"),
            new AiCodeRetriever.SourceFile("app/validation.py","def validate_inventory_event(event): return event"),
            new AiCodeRetriever.SourceFile("tests/public_cases.json","reconcile inventory event expected behavior"),
            new AiCodeRetriever.SourceFile("README.md","reconcile inventory event contract")
        );

        var result=retriever.retrieve(files,"How does inventory event reconciliation work?","","",5);

        assertEquals(5,result.size());
    }

    @Test
    void canRetrievePublicReadOnlyTestsWhenTheyBestExplainTheRequirement(){
        var files=List.of(
            new AiCodeRetriever.SourceFile("app/service.py","def reconcile(events):\n    return events\n"),
            new AiCodeRetriever.SourceFile("tests/public_cases.json","duplicate event id: apply only first event, even when rejected")
        );

        var result=retriever.retrieve(files,"Why are repeated event IDs changing the ledger?",
            "Apply only the first event for each ID.", "",5);

        assertFalse(result.isEmpty());
        assertEquals("tests/public_cases.json",result.get(0).path());
    }

    @Test
    void parsesFastApiRouteDeclarationsWithPythonGrammar(){
        var result=retriever.retrieve(List.of(new AiCodeRetriever.SourceFile("app/routes.py","""
            from fastapi import FastAPI
            app = FastAPI()

            @app.get("/health")
            def health():
                return {"status": "ok"}
            """)),"List the API endpoints","","",5);

        assertEquals(1,result.size());
        assertEquals("decorated_definition",result.get(0).syntaxKind());
        assertTrue(result.get(0).text().contains("@app.get(\"/health\")"));
    }

    @Test
    void parsesSpringMappingDeclarationsWithJavaGrammar(){
        var result=retriever.retrieve(List.of(new AiCodeRetriever.SourceFile("src/StatusController.java","""
            @RestController
            class StatusController {
                @GetMapping("/health")
                String health() {
                    return "ok";
                }
            }
            """)),"List the API endpoints","","",5);

        assertEquals(1,result.size());
        assertEquals("method_declaration",result.get(0).syntaxKind());
        assertTrue(result.get(0).text().contains("@GetMapping(\"/health\")"));
    }

    @Test
    void parsesExpressRouteDeclarationsWithJavaScriptGrammar(){
        var result=retriever.retrieve(List.of(new AiCodeRetriever.SourceFile("src/routes.js","""
            const app = express();
            app.get("/health", (request, response) => response.send("ok"));
            """)),"List the API endpoints","","",5);

        assertFalse(result.isEmpty());
        assertTrue(result.stream().anyMatch(chunk->chunk.text().contains("app.get(\"/health\"")));
    }

    @Test
    void inventoriesEveryRouteDeclarationInsteadOfOnlyReturningTopRankedChunks(){
        var files=List.of(
            new AiCodeRetriever.SourceFile("app/routes.py","""
                @app.get("/health")
                def health(): return "ok"
                @app.post("/users")
                def create_user(): return "created"
                """),
            new AiCodeRetriever.SourceFile("src/StatusController.java","""
                @RestController
                @RequestMapping("/api")
                class StatusController {
                    @GetMapping("/health")
                    String health() { return "ok"; }
                }
                """),
            new AiCodeRetriever.SourceFile("src/routes.js","""
                const app = express();
                app.delete("/users/:id", removeUser);
                """)
        );

        var routes=retriever.routeInventory(files);

        assertEquals(5,routes.size());
        assertTrue(routes.stream().anyMatch(route->route.contains("@app.post(\"/users\")")));
        assertTrue(routes.stream().anyMatch(route->route.contains("@RequestMapping(\"/api\")")));
        assertTrue(routes.stream().anyMatch(route->route.contains("app.delete(\"/users/:id\"")));
    }

    @Test
    void recognizesCompoundMappingQuestionsAndCountsSpringAnnotationsExactly(){
        var files=List.of(new AiCodeRetriever.SourceFile("src/OrderController.java","""
            // @PostMapping("/not-a-route")
            @PostMapping("/orders")
            void createOrder() {}
            @PostMapping(path = "/orders/bulk")
            void createOrders() {}
            String documentation = "@PostMapping";
            @GetMapping("/orders")
            List<Order> listOrders() { return List.of(); }
            """));

        assertTrue(AiCodeRetriever.endpointQuestion("How many postmappings are there?"));
        assertEquals("PostMapping",AiCodeRetriever.mappingAsked("How many postmappings are there?"));
        assertEquals(2,retriever.countSpringMappings(files,"PostMapping"));
    }

    @Test
    void ignoresCommentsStringsAndNonRouteGetCalls(){
        var files=List.of(
            new AiCodeRetriever.SourceFile("src/Controller.java","class Controller { @GetMapping(\"/first\") @PostMapping(\"/second\") void run() {} String text=\"@PostMapping\"; }"),
            new AiCodeRetriever.SourceFile("app/routes.py","# @app.get(\"/fake\")\n@app.get(\"/health\")\ndef health(): return {}\n"),
            new AiCodeRetriever.SourceFile("src/routes.js","// app.get('/fake');\nconst key = cache.get('key');\nrouter.post('/orders', handler);\n")
        );
        assertEquals(1,retriever.countSpringMappings(files,"PostMapping"));
        assertEquals(1,retriever.countSpringMappings(files,"GetMapping"));
        var routes=retriever.routeInventory(files);
        assertEquals(4,routes.size());
        assertFalse(routes.stream().anyMatch(route->route.contains("/fake")||route.contains("cache.get")));
    }

    @Test void structuralQueriesPreferActualCodeOverDocumentation(){
        var files=List.of(new AiCodeRetriever.SourceFile("README.md","Services and functions in each service: service functions. ".repeat(30)),
            new AiCodeRetriever.SourceFile("tests/public_cases.json","service functions service functions"),
            new AiCodeRetriever.SourceFile("src/main/java/Service.java","class Service { static void reconcile() {} }"),
            new AiCodeRetriever.SourceFile("src/main/java/Stock.java","class Stock { static void apply() {} }"));
        var result=retriever.retrieve(files,"how many services are there and in each service how many function are there","Services and functions", "",3);
        assertTrue(result.getFirst().path().endsWith(".java"));
        assertTrue(result.stream().anyMatch(chunk->chunk.path().endsWith("Stock.java")));
    }
}
