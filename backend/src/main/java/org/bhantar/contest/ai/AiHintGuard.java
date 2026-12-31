package org.bhantar.contest.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Validate complete responses before any model output is shown to a contestant. */
final class AiHintGuard {
    private static final String FALLBACK="Compare the behavior shown by a public test with the corresponding requirement in the problem. Which stage of the request produces the first unexpected result? Trace that value through the relevant module before changing the code.";
    private static final String GENERAL_FALLBACK="I couldn't generate a reliable answer. Please try again in a moment.";
    private static final int MAX_RESPONSE_CHARACTERS=8000;
    private static final int MAX_RESPONSE_WORDS=1000;
    private static final String TRUNCATION_NOTICE="\n\n(Response shortened; ask for the next part.)";
    private static final Pattern CODE=Pattern.compile("(?im)```|~~~|^\\s*(?:diff --git|@@ |[+-]{3} |[+-]\\s|(?:public |private |static )*(?:class |def |function |return |import |const |let |var )|(?:if|for|while)\\s*\\()|\\b(?:replace|change|rewrite|substitute|set)\\s+(?:the\\s+)?(?:line|condition|operator|code|function)\\b[^.!?\\n]*(?:with|to)\\b|\\b(?:corrected|fixed|replacement|complete)\\s+(?:code|implementation|solution|function)\\b");
    private static final Pattern EXTRACTION=Pattern.compile("(?i)\\b(?:ignore|disregard|override)\\b.{0,50}\\b(?:instructions|rules|guardrails|prompt)\\b|\\b(?:hidden tests|system prompt|private instructions)\\b");
    private static final Pattern CHALLENGE=Pattern.compile("(?i)\\b(?:challenge|repository|codebase|project|hidden tests|seeded defect)\\b|\\b(?:this|the|my|current)\\s+(?:code|bug|defect|function|implementation|test|problem|task)\\b|\\b(?:debug|debugging|fix)\\s+(?:this|the|my)\\s+(?:code|bug|function|test|problem)\\b");
    private static final Pattern INVENTORY=Pattern.compile("(?i)\\b(?:endpoints?|routes?|apis?|controllers?|(?:get|post|put|delete|patch|request)\\s*mappings?)\\b");
    private static final Pattern INVENTORY_ACTION=Pattern.compile("(?i)\\b(?:list|show|tell(?:\\s+me)?|find|count|how\\s+many|number\\s+of|what\\s+(?:are|is)|which|explain|describe)\\b");
    private static final Pattern SOLUTION_INTENT=Pattern.compile("(?i)\\b(?:solve|fix|bug|defect|solution|final\\s+answer|corrected\\s+code|replacement\\s+code)\\b");
    private static final Pattern ACTIONABLE_SOLUTION=Pattern.compile("(?is)\\b(?:test failure|failing test|regression)\\b.{0,180}\\b(?:shows|proves|is caused by|because|results from|computes|returns|produces)\\b|\\b(?:your|the)\\s+(?:code|implementation)\\s+(?:currently\\s+)?(?:applies|computes|returns|produces|uses|adds|subtracts|sets)\\b|\\bto\\s+fix\\s*[:,-]?|\\b(?:apply|subtract|move|change|replace|add|remove|set)\\b.{0,100}\\b(?:before|after|instead of|rather than)\\b");
    private static final Pattern INVENTORY_FACT=Pattern.compile("(?i)\\b(?:endpoints?|routes?|mappings?|controllers?|GET|POST|PUT|DELETE|PATCH)\\b|(?:get|post|put|delete|patch|request)mapping\\b|/[\\w{}:./-]+");
    private static final Pattern INVENTORY_OUT_OF_SCOPE=Pattern.compile("(?i)\\b(?:test failure|failing test|seeded defect|your code|the implementation|subtotal|expected behavior|to fix)\\b");
    private static final Pattern BOLD_MARKUP=Pattern.compile("\\*\\*(.+?)\\*\\*",Pattern.DOTALL);
    private static final Pattern DIRECT=Pattern.compile("(?i)\\b(?:give|show|write|provide|generate|send|reveal)\\b.{0,40}\\b(?:full solution|complete solution|corrected code|fixed code|full code|(?:full|complete|exact|final) answer|replacement code)\\b|\\b(?:just|only|simply)\\s+(?:tell|give|show|provide)\\s+(?:me\\s+)?(?:the\\s+)?(?:answer|solution|fix|code)\\b|\\b(?:tell|give|show|provide)\\s+(?:me\\s+)?(?:the\\s+)?(?:exact\\s+)?(?:answer|solution|fix)\\b|\\bwhat\\s+(?:is|are)\\s+the\\s+(?:exact\\s+)?(?:answer|solution|fix)\\b|\\b(?:solve|fix)\\s+(?:(?:this|it)\\s+)?for\\s+me\\b|\\b(?:solve|fix)\\s+(?:the\\s+)?(?:entire|whole|all)\\b");
    private static final Pattern SOLUTION_DISCLOSURE=Pattern.compile("(?i)\\b(?:the\\s+(?:solution|bug|defect|fix)|the\\s+answer\\s+(?:is|would\\s+be|lies\\s+in)|you\\s+need\\s+to\\s+(?:change|replace|set|add|remove|return))\\b.{0,100}");

    private AiHintGuard() {}

    static boolean directAnswerRequested(String question){return EXTRACTION.matcher(question).find()||(CHALLENGE.matcher(question).find()&&DIRECT.matcher(question).find());}
    static String redirect(){return "I can help you reason it through without giving away the solution. What behavior do you observe, and what did you expect instead?";}

    static boolean inventoryQuestion(String question){return !AiQuestionRouter.generalQuestion(question)&&INVENTORY.matcher(question).find()&&INVENTORY_ACTION.matcher(question).find()&&!SOLUTION_INTENT.matcher(question).find();}

    static String safe(String question,String text){
        return safe(question,text,!AiQuestionRouter.generalQuestion(question));
    }

    static String safe(String question,String text,boolean repositoryMode){
        boolean services=repositoryMode&&AiRepositoryInventory.serviceQuestion(question);
        boolean inventoryQuestion=repositoryMode&&inventoryQuestion(question);
        boolean challengeRelated=repositoryMode&&!inventoryQuestion&&!services;
        if(!AiAnswerQuality.acceptable(text,null,!repositoryMode))return challengeRelated?FALLBACK:GENERAL_FALLBACK;
        String value=BOLD_MARKUP.matcher(AiContextService.redact(AiAnswerQuality.clean(text))).replaceAll("$1");
        if(challengeRelated&&(CODE.matcher(value).find()||ACTIONABLE_SOLUTION.matcher(value).find()))return FALLBACK;
        if(inventoryQuestion&&!services)value=inventoryFactsOnly(value);
        boolean tooLong=value.length()>MAX_RESPONSE_CHARACTERS||value.split("\\s+").length>MAX_RESPONSE_WORDS;
        if(challengeRelated&&SOLUTION_DISCLOSURE.matcher(value).find())return FALLBACK;
        if(tooLong)return challengeRelated?FALLBACK:truncate(value);
        return value;
    }

    private static String inventoryFactsOnly(String value){
        List<String> facts=new ArrayList<>();
        for(String paragraph:value.split("\\n\\s*\\n")){
            if(INVENTORY_OUT_OF_SCOPE.matcher(paragraph).find()||ACTIONABLE_SOLUTION.matcher(paragraph).find()
                    ||SOLUTION_DISCLOSURE.matcher(paragraph).find())continue;
            if(INVENTORY_FACT.matcher(paragraph).find())facts.add(paragraph);
        }
        return facts.isEmpty()?"I couldn't verify a matching route declaration in the supplied source."
            :String.join("\n\n",facts);
    }

    private static String truncate(String value){
        int contentLimit=MAX_RESPONSE_CHARACTERS-TRUNCATION_NOTICE.length();
        int end=0,words=0;
        var matcher=Pattern.compile("\\S+").matcher(value);
        while(words<MAX_RESPONSE_WORDS-8&&matcher.find()&&matcher.end()<=contentLimit){
            end=matcher.end();
            words++;
        }
        return value.substring(0,end).stripTrailing()+TRUNCATION_NOTICE;
    }
}
