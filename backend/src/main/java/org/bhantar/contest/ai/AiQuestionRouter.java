package org.bhantar.contest.ai;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Routes by challenge references and conversation, without a programming-topic allowlist. */
final class AiQuestionRouter {
    static final String GENERAL_PREFIX="MODE: GENERAL_PROGRAMMING\n";
    static final String REPOSITORY_PREFIX="MODE: REPOSITORY_GUIDANCE\n";
    private static final Pattern REPOSITORY=Pattern.compile("(?i)\\b(?:this|my|our|current|opened|selected|given|provided|existing|above)\\s+(?:repository|repo|codebase|project|problem|challenge|code|file|class|service|controller|function|method|implementation|test|endpoint|route|error|build|solution|bug|defect)\\b|\\bthe\\s+(?:repository|repo|codebase|challenge|problem statement|selected code|failing test)\\b|\\b(?:seeded|hidden|public)\\s+(?:bug|defect|test|case|fixture)s?\\b|\\b(?:failing|failed)\\s+(?:test|build|case)s?\\b|\\b(?:solve|repair|rewrite|patch|fix|debug)\\s+(?:the|this|my|our|all|bug|defect|problem|challenge|it)\\b|\\b(?:expected|actual)\\s+(?:output|response|result|behavior)\\b|\\b[\\w./-]+\\.(?:java|py|js|ts|mjs|cjs)\\b|\\b(?:where|what|which)\\s+(?:is|are)\\s+(?:the|my)\\s+(?:bugs?|errors?|wrong|defects?)\\b");
    private static final Pattern INVENTORY=Pattern.compile("(?i)\\b(?:how many|number of|count|list(?: down)?|show all|which|tell me the|find all)\\b.{0,70}\\b(?:services?|functions?|methods?|classes?|controllers?|endpoints?|routes?|mappings?|[a-z]+mappings?|files?)\\b");
    private static final Pattern TASK_ACTION=Pattern.compile("(?i)\\b(?:implement|calculate|compute|write|design|build|create|generate|fix|debug|solve|correct|validate|process|handle|return|normalize)\\b");
    private static final Pattern DEMONSTRATIVE=Pattern.compile("(?i)\\b(?:calculate|compute|implement|fix|solve|correct|process|normalize|handle)\\s+(?:this|our|the given|the current)\\b");
    private static final Pattern FOLLOW_UP=Pattern.compile("(?i)^(?:and|also|what about|how about|why[?.!]*$|can you show (?:me )?an example|could you show (?:me )?an example|give (?:me )?(?:an )?example|show (?:me )?(?:an )?example|example|with|in |how do i use it|how does it work|what does (?:it|that) mean)\\b.*");
    private static final Pattern UNSPECIFIED=Pattern.compile("(?i)^(?:please\\s+)?(?:help(?: me)?|continue|explain|tell me|show me|give me|what is wrong|why is it failing|how to fix it|(?:tell|give|show|provide) me (?:the )?(?:answer|solution|fix|code)|what is the (?:answer|solution|fix)|(?:solve|fix) it)[?.!\\s]*$");
    private static final Set<String> GENERIC_TITLE_WORDS=Set.of("service","system","application","project","platform","api","backend","frontend","problem","challenge","management","app","java","python","javascript","spring","boot","fastapi","express","the","and","for","with");
    private AiQuestionRouter() {}

    static boolean repositoryReference(String question){
        return REPOSITORY.matcher(question).find()||DEMONSTRATIVE.matcher(question).find()||AiRepositoryInventory.referenceQuestion(question)||(INVENTORY.matcher(question).find()&&!question.matches("(?is).*\\b(?:can|does|should|could|may)\\s+(?:a|an|one)\\b.*"));
    }

    static boolean generalQuestion(String question){
        String value=question.strip();
        return !repositoryReference(value)&&!AiHintGuard.directAnswerRequested(value)&&!UNSPECIFIED.matcher(value).matches()&&!generalFollowUp(value);
    }

    static boolean generalQuestion(String question,Map<String,Object> scope){
        return generalQuestion(question)&&!taskReference(question,scope);
    }

    static boolean taskReference(String question,Map<String,Object> scope){
        if(!TASK_ACTION.matcher(question).find())return false;
        Object title=scope.get("repository_name");
        if(title==null)return false;
        Set<String> words=Set.copyOf(Arrays.asList(question.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")));
        return Arrays.stream(title.toString().toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))
            .anyMatch(word->word.length()>3&&!GENERIC_TITLE_WORDS.contains(word)&&words.contains(word));
    }

    static boolean generalFollowUp(String question){
        return !repositoryReference(question)&&!AiHintGuard.directAnswerRequested(question)&&FOLLOW_UP.matcher(question.strip()).find();
    }

    static boolean generalContext(String context){return context!=null&&context.startsWith(GENERAL_PREFIX);}
    static boolean repositoryContext(String context){return context!=null&&context.startsWith(REPOSITORY_PREFIX);}
}
