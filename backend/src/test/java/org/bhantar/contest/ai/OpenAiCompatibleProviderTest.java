package org.bhantar.contest.ai;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OpenAiCompatibleProviderTest {
    @Test void fiveKeyAgentPlanIsIndependentAndSharesCapacityOnlyWhereNecessary() {
        var keys=java.util.List.of("lead","author","check","memory","monitor","","");
        assertEquals(0,InterviewAgent.slot(keys,"INTERVIEW_CONVERSATION"));
        assertEquals(1,InterviewAgent.slot(keys,"INTERVIEW_CODING"));
        assertEquals(2,InterviewAgent.slot(keys,"INTERVIEW_CODE_REVIEW"));
        assertEquals(3,InterviewAgent.slot(keys,"INTERVIEW_CONTEXT_SUMMARY"));
        assertEquals(4,InterviewAgent.slot(keys,"INTERVIEW_RECRUITER_REVIEW"));
        assertTrue(InterviewAgent.sharedPurposes(keys,"INTERVIEW_CODE_REVIEW").contains("INTERVIEW_CODE_CLARIFICATION"));
        assertEquals(-1,InterviewAgent.slot(java.util.List.of("same","same"),"INTERVIEW_CODE_REVIEW"));
    }

    @Test void nvidiaRateLimitFallsBackToNextKeyAndKeepsUsingSuccessfulKey() throws Exception {
        ObjectMapper json=new ObjectMapper();
        List<String> keys=Collections.synchronizedList(new ArrayList<>());
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            keys.add(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.getRequestBody().readAllBytes();
            if(!"Bearer key-5".equals(exchange.getRequestHeaders().getFirst("Authorization"))){
                exchange.getResponseHeaders().set("Retry-After","3");
                exchange.sendResponseHeaders(429,-1);
            }else{
                byte[] body="{\"choices\":[{\"message\":{\"content\":\"A completed answer.\"},\"finish_reason\":\"stop\"}]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,body.length);
                try(var output=exchange.getResponseBody()){output.write(body);}
            }
            exchange.close();
        });
        server.start();
        try{
            var provider=new OpenAiCompatibleProvider(json,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1","key-1,key-2,key-3,key-4,key-5","",true);
            var config=new AiProvider.Configuration("nvidia","test-model",.2,768,0,10,false);
            assertEquals("A completed answer.",provider.complete(config,"Interview context",partial->{}).text());
            assertEquals("A completed answer.",provider.complete(config,"Interview context",partial->{}).text());
            assertEquals(List.of("Bearer key-1","Bearer key-2","Bearer key-3","Bearer key-4","Bearer key-5","Bearer key-5"),keys);
        }finally{server.stop(0);}
    }

    @Test void reportsRateLimitWhenEveryNvidiaKeyIsLimited() throws Exception {
        ObjectMapper json=new ObjectMapper();
        AtomicInteger attempts=new AtomicInteger();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            int attempt=attempts.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Retry-After",attempt==5?"5":"2");
            exchange.sendResponseHeaders(429,-1);
            exchange.close();
        });
        server.start();
        try{
            var provider=new OpenAiCompatibleProvider(json,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1","key-1,key-2,key-3,key-4,key-5","",true);
            var config=new AiProvider.Configuration("nvidia","test-model",.2,768,0,10,false);
            AiProvider.Failure failure=assertThrows(AiProvider.Failure.class,()->provider.complete(config,"Interview context",partial->{}));
            assertEquals(5,attempts.get());
            assertEquals(429,failure.httpStatus());
            assertEquals(5,failure.retryAfterSeconds());
        }finally{server.stop(0);}
    }

    @Test void selectsTheNvidiaKeyAssignedToTheInterviewTask() throws Exception {
        ObjectMapper json=new ObjectMapper();
        AtomicReference<String> authorization=new AtomicReference<>();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.getRequestBody().readAllBytes();
            byte[] body="{\"choices\":[{\"message\":{\"content\":\"{}\"},\"finish_reason\":\"stop\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,body.length);
            try(var output=exchange.getResponseBody()){output.write(body);}
        });
        server.start();
        try{
            var provider=new OpenAiCompatibleProvider(json,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1",
                "key-1,,key-3,key-4,key-5","",true);
            var config=new AiProvider.Configuration("nvidia","test-model",.2,768,0,10,false,"INTERVIEW_RECRUITER_REVIEW");
            provider.complete(config,"MODE: AI_INTERVIEW_ASSESSMENT\n{}",partial->{});
            assertEquals("Bearer key-5",authorization.get());
        }finally{server.stop(0);}
    }

    @Test void routesBackgroundInterviewSummariesToTheSixthKeyAndDedicatedPrompt() throws Exception {
        ObjectMapper json=new ObjectMapper();
        AtomicReference<String> authorization=new AtomicReference<>();
        AtomicReference<String> systemPrompt=new AtomicReference<>();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            JsonNode request=json.readTree(exchange.getRequestBody().readAllBytes());
            systemPrompt.set(request.path("messages").path(0).path("content").asText());
            byte[] body="{\"choices\":[{\"message\":{\"content\":\"{\\\"summary\\\":\\\"Candidate discussed Java.\\\"}\"},\"finish_reason\":\"stop\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,body.length);
            try(var output=exchange.getResponseBody()){output.write(body);}
        });
        server.start();
        try{
            var provider=new OpenAiCompatibleProvider(json,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1",
                "key-1,key-2,key-3,key-4,key-5,key-6","",true);
            var config=new AiProvider.Configuration("nvidia","test-model",.2,768,0,10,false,"INTERVIEW_CONTEXT_SUMMARY");
            provider.complete(config,"MODE: AI_INTERVIEW_CONTEXT_SUMMARY\n{}",partial->{});
            assertEquals("Bearer key-6",authorization.get());
            assertTrue(systemPrompt.get().contains("separate background conversation-memory task"));
            provider.complete(new AiProvider.Configuration("nvidia","test-model",.2,768,0,10,false,"INTERVIEW_CODING"),
                "MODE: AI_INTERVIEW_CODE_AUTHOR\n{}",partial->{});
            assertEquals("Bearer key-2",authorization.get());
            provider.complete(new AiProvider.Configuration("nvidia","test-model",.2,768,0,10,false,"INTERVIEW_CODE_REVIEW"),
                "MODE: AI_INTERVIEW_CODE_REVIEW\n{}",partial->{});
            assertEquals("Bearer key-6",authorization.get());
            assertTrue(systemPrompt.get().contains("Independently review"));
            var alternative=new OpenAiCompatibleProvider(json,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1",
                "key-1,key-2,key-3,,,key-2","",true);
            var reviewConfig=new AiProvider.Configuration("nvidia","test-model",.2,768,0,10,false,"INTERVIEW_CODE_REVIEW");
            alternative.complete(reviewConfig,"MODE: AI_INTERVIEW_CODE_REVIEW\n{}",partial->{});
            assertEquals("Bearer key-3",authorization.get());
            var single=new OpenAiCompatibleProvider(json,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1",
                "key-2,key-2","",true);
            assertThrows(AiProvider.Failure.class,()->single.complete(reviewConfig,"MODE: AI_INTERVIEW_CODE_REVIEW\n{}",partial->{}));

        }finally{server.stop(0);}
    }

    @Test void interviewModesUseDedicatedRoleSpecificPrompts() throws Exception {
        ObjectMapper json=new ObjectMapper();
        List<String> prompts=Collections.synchronizedList(new ArrayList<>());
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            JsonNode request=json.readTree(exchange.getRequestBody().readAllBytes());
            prompts.add(request.path("messages").path(0).path("content").asText());
            byte[] body=("""
                {"choices":[{"message":{"content":"{\\"complete\\":false,\\"question\\":\\"Tell me about your recent project.\\"}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":20,"completion_tokens":10}}
                """).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,body.length);
            try(var output=exchange.getResponseBody()){output.write(body);}
        });
        server.start();
        try{
            var provider=new OpenAiCompatibleProvider(json,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1","test-key","",true);
            var config=new AiProvider.Configuration("nvidia","test-model",.2,768,0,10,false);
            provider.complete(config,"MODE: AI_INTERVIEW_QUESTION\nRole: Engineer",partial->{});
            provider.complete(config,"MODE: AI_INTERVIEW_ASSESSMENT\nRole: Engineer",partial->{});
            assertTrue(prompts.get(0).contains("role-specific job interviews"));
            assertTrue(prompts.get(1).contains("preliminary, evidence-based interview summary"));
            assertFalse(prompts.get(0).contains("programming tutor"));
            assertFalse(prompts.get(1).contains("programming tutor"));
        }finally{server.stop(0);}
    }

    @Test void generalModeUsesDedicatedPromptAndIgnoresReasoningDeltas() throws Exception {
        ObjectMapper json=new ObjectMapper();AtomicReference<JsonNode> captured=new AtomicReference<>();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            captured.set(json.readTree(exchange.getRequestBody().readAllBytes()));
            String sse="""
                data: {"choices":[{"delta":{"reasoning_content":"private planning"}}]}

                data: {"choices":[{"delta":{"content":"Use Instant.now() in Java."}}]}

                data: {"choices":[{"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":20,"completion_tokens":10}}

                data: [DONE]

                """;
            byte[] output=sse.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","text/event-stream");
            exchange.sendResponseHeaders(200,output.length);
            try(var body=exchange.getResponseBody()){body.write(output);}
        });
        server.start();
        try{
            var provider=new OpenAiCompatibleProvider(json,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1","test-key","",true);
            var config=new AiProvider.Configuration("nvidia","test-model",.2,768,0,10,false);
            var answer=provider.complete(config,AiQuestionRouter.GENERAL_PREFIX+"QUESTION (DATA)\nHow do I get the current time in Java?",partial->{});
            assertEquals("Use Instant.now() in Java.",answer.text());
            assertEquals("stop",answer.finishReason());
            assertEquals(20,answer.promptTokens());
            assertTrue(AiAnswerQuality.acceptable(answer.text(),answer.finishReason(),true));
            assertEquals(0,captured.get().path("reasoning_budget").asInt());
            assertFalse(captured.get().path("chat_template_kwargs").path("enable_thinking").asBoolean());
            assertTrue(captured.get().path("messages").path(0).path("content").asText().contains("standalone programming question"));
        }finally{server.stop(0);}
    }

    @Test void recordsLengthTerminationRatherThanAcceptingTruncatedResponse() throws Exception {
        ObjectMapper json=new ObjectMapper();AtomicReference<JsonNode> captured=new AtomicReference<>();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            captured.set(json.readTree(exchange.getRequestBody().readAllBytes()));
            byte[] body="{\"choices\":[{\"message\":{\"content\":\"I'll start by inspecting the files.\"},\"finish_reason\":\"length\"}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);
            try(var out=exchange.getResponseBody()){out.write(body);}
        });
        server.start();
        try{
            var provider=new OpenAiCompatibleProvider(json,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1","test-key","",true);
            var answer=provider.complete(new AiProvider.Configuration("nvidia","test-model",.2,1024,0,10,true),AiQuestionRouter.REPOSITORY_PREFIX+"Question",partial->{});
            assertEquals("length",answer.finishReason());
            assertFalse(AiAnswerQuality.acceptable(answer.text(),answer.finishReason(),false));
            assertTrue(captured.get().path("messages").path(0).path("content").asText().contains("preceding completion was rejected"));
        }finally{server.stop(0);}
    }
}
