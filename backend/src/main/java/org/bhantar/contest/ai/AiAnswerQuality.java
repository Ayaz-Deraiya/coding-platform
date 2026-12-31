package org.bhantar.contest.ai;

import java.util.regex.Pattern;

/** Checks whether a model returned an actual, finished answer rather than a plan. */
final class AiAnswerQuality {
    private static final Pattern REASONING=Pattern.compile("(?is)<think(?:ing)?>.*?</think(?:ing)?>");
    private static final Pattern PLAN=Pattern.compile("(?is)^\\s*(?:i(?:['’]ll| will| am going to| need to)\\s+(?:(?:first|start by|begin by|try to)\\s+)?(?:examin\\w*|inspect\\w*|explor\\w*|review\\w*|check\\w*|analy[sz]\\w*|search\\w*|look\\b|read\\w*|run\\b|investigat\\w*)|let me\\s+(?:first\\s+)?(?:examin\\w*|inspect\\w*|explor\\w*|review\\w*|check\\w*|analy[sz]\\w*|look\\b|read\\w*|run\\b|investigat\\w*))");
    private static final Pattern PLAN_END=Pattern.compile("(?is)(?:let me (?:first )?|i(?:['’]ll| will) (?:first )?)(?:explor\\w*|inspect\\w*|examin\\w*|check\\w*|look\\b|review\\w*|read\\w*)[^.!?]*[.!?]?\\s*$");
    private static final Pattern NEED_REPOSITORY=Pattern.compile("(?is)\\b(?:i (?:need|require)|please (?:share|provide)|could you (?:share|provide))\\b.{0,90}\\b(?:repository|source files?|codebase|test data|project files?)\\b");

    private AiAnswerQuality() {}

    static String clean(String text){
        if(text==null)return "";
        return REASONING.matcher(text).replaceAll("").strip();
    }

    static boolean acceptable(String text,String finishReason,boolean general){
        String value=clean(text);
        if(value.isBlank()||value.toLowerCase(java.util.Locale.ROOT).contains("<think")||PLAN.matcher(value).find()||PLAN_END.matcher(value).find())return false;
        if(finishReason!=null&&!finishReason.isBlank()&&!finishReason.equals("stop")&&!finishReason.equals("end_turn"))return false;
        return !general||(!NEED_REPOSITORY.matcher(value).find()&&!value.contains("Compare the behavior shown by a public test with the corresponding requirement in the problem."));
    }
}
