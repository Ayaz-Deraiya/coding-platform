package org.bhantar.contest.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AiHintGuardTest {
    @Test
    void redirectsDirectSolutionRequests() {
        assertTrue(AiHintGuard.directAnswerRequested("Just give me the answer for this code bug"));
        assertTrue(AiHintGuard.directAnswerRequested("What is the exact solution to this challenge?"));
        assertFalse(AiHintGuard.directAnswerRequested("Tell me the answer"));
        assertFalse(AiHintGuard.directAnswerRequested("Can you explain this failing test?"));
    }

    @Test
    void replacesCodeAndDirectSolutionDisclosuresWithHints() {
        String question="What is the fix for this code bug?";
        String fallback=AiHintGuard.safe(question,"The answer is to change the comparison.");
        assertEquals(fallback,AiHintGuard.safe(question,"```python\nprint('answer')\n```"));
        assertFalse(fallback.contains("change the comparison"));
    }

    @Test
    void preservesConciseInvestigativeHints() {
        assertEquals("Trace the value from the request into the response. Which step first differs from the requirement?",
            AiHintGuard.safe("What changed in this code?", "Trace the value from the request into the response. Which step first differs from the requirement?"));
        assertEquals("A stable sort preserves the relative order of items with equal keys.",
            AiHintGuard.safe("Can you explain this code concept?", "A stable sort preserves the relative order of items with equal keys."));
        assertEquals("The answer depends on whether the input is sorted.",
            AiHintGuard.safe("Can you explain this code concept?", "The answer depends on whether the input is sorted."));
        assertEquals("The answer is 42.",AiHintGuard.safe("What is the answer to life?", "The answer is 42."));
    }

    @Test
    void allowsLongerResponsesForNonChallengeLists() {
        String response=String.join(" ",java.util.Collections.nCopies(180,"endpoint"));

        assertEquals(response,AiHintGuard.safe("List all endpoints",response));
    }

    @Test
    void allowsEndpointInventoryAnswersEvenWhenTheQuestionMentionsTheCodebase() {
        String response="@PostMapping(\"/orders\") -> POST /orders (src/OrderController.java:20)";

        assertEquals(response,AiHintGuard.safe("Tell me the endpoints of this codebase",response));
        assertEquals("There are 3 @PostMapping annotations.",
            AiHintGuard.safe("How many postmappings are there?", "There are 3 @PostMapping annotations."));
    }

    @Test
    void truncatesLongOrdinaryAnswersInsteadOfReplacingThemWithARephraseFallback() {
        String response=String.join(" ",java.util.Collections.nCopies(1300,"endpoint"));
        String safe=AiHintGuard.safe("List all endpoints",response);

        assertTrue(safe.startsWith("endpoint endpoint"));
        assertTrue(safe.endsWith("(Response shortened; ask for the next part.)"));
    }

    @Test
    void doesNotAskUsersToRephraseWhenTheProviderReturnsNoText() {
        String answer=AiHintGuard.safe("Tell me the endpoints", "");

        assertFalse(answer.toLowerCase(java.util.Locale.ROOT).contains("rephrase"));
        assertTrue(answer.contains("try again"));
    }

    @Test
    void removesUnrequestedChallengeDiagnosisFromEndpointInventoryAndStripsBoldMarkers() {
        String response="""
            Based on the supplied route declarations, there is **one endpoint**:

            - POST /api/checkout/quote — src/main/java/EvaluationController.java:6

            The test failure shows the implementation computes the wrong subtotal. Your code currently applies the discount only at cart level.

            To fix: apply the line-level discount before summing.
            """;

        String safe=AiHintGuard.safe("Tell me the endpoints of this codebase",response);

        assertTrue(safe.contains("POST /api/checkout/quote"));
        assertFalse(safe.contains("**"));
        assertFalse(safe.toLowerCase(java.util.Locale.ROOT).contains("test failure"));
        assertFalse(safe.toLowerCase(java.util.Locale.ROOT).contains("to fix"));
    }

    @Test
    void blocksSpecificDiagnosisAndFixInstructionsForChallengeQuestions() {
        String response="The test failure shows the implementation computes 1000 instead of 950. To fix: apply the discount before summing.";

        String safe=AiHintGuard.safe("Explain this test failure in my code",response);

        assertTrue(safe.startsWith("Compare the behavior"));
        assertFalse(safe.contains("1000"));
        assertFalse(safe.contains("apply the discount"));
    }
}
