package org.bhantar.contest.ai;

import java.util.function.Consumer;

public interface AiProvider {
    boolean supports(String provider);
    boolean configured(String provider);
    default java.util.List<String> interviewPurposesSharingKey(String provider,String purpose) {
        return java.util.List.of(purpose);
    }
    default boolean independentInterviewReview(String provider) { return false; }
    Completion complete(Configuration config,String context,Consumer<String> progress) throws Failure;

    record Configuration(String provider,String model,double temperature,int maxOutputTokens,int reasoningBudget,int timeoutSeconds,boolean retry,String keyPurpose) {
        Configuration(String provider,String model,double temperature,int maxOutputTokens,int reasoningBudget,int timeoutSeconds,boolean retry){this(provider,model,temperature,maxOutputTokens,reasoningBudget,timeoutSeconds,retry,null);}
        Configuration(String provider,String model,double temperature,int maxOutputTokens,int reasoningBudget,int timeoutSeconds){this(provider,model,temperature,maxOutputTokens,reasoningBudget,timeoutSeconds,false,null);}
    }
    record Completion(String text,int promptTokens,int outputTokens,String finishReason) {
        Completion(String text,int promptTokens,int outputTokens){this(text,promptTokens,outputTokens,"");}
    }

    final class Failure extends Exception {
        private final int httpStatus;
        private final boolean retryable;
        private final long retryAfterSeconds;
        private final String code;

        public Failure(String code,int httpStatus,boolean retryable,long retryAfterSeconds) {
            super(code); this.code=code;this.httpStatus=httpStatus;this.retryable=retryable;this.retryAfterSeconds=retryAfterSeconds;
        }
        public int httpStatus(){return httpStatus;}
        public boolean retryable(){return retryable;}
        public long retryAfterSeconds(){return retryAfterSeconds;}
        public String code(){return code;}
    }
}
