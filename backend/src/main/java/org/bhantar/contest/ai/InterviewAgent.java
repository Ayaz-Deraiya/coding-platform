package org.bhantar.contest.ai;

import java.util.Arrays;
import java.util.List;

/** Map existing audited dispatch purposes to dedicated interview roles. Slots are zero based. */
public enum InterviewAgent {
    INTERVIEWER(0, "INTERVIEW_CONVERSATION"),
    AUTHOR(1, "INTERVIEW_CODING"),
    REVIEWER(2, "INTERVIEW_CODE_REVIEW", "INTERVIEW_CODE_CLARIFICATION"),
    MEMORY(3, "INTERVIEW_CONTEXT_SUMMARY"),
    REPORT(4, "INTERVIEW_RECRUITER_REVIEW");

    private final int preferred;
    private final List<String> purposes;

    InterviewAgent(int preferred, String... purposes) {
        this.preferred = preferred;
        this.purposes = List.of(purposes);
    }

    public static InterviewAgent forPurpose(String name) {
        if (name == null) return null;
        for (var agent : values()) if (agent.purposes.contains(name)) return agent;
        return null;
    }

    private static boolean available(List<String> keys, int slot) {
        return slot >= 0 && slot < keys.size() && !keys.get(slot).isBlank();
    }

    /** Slots stay separate on partial configurations. Never let the author review its own work. */
    static int slot(List<String> keys, String purpose) {
        var role = forPurpose(purpose);
        if (role == null) return -1;
        int author = available(keys, AUTHOR.preferred) ? AUTHOR.preferred : firstAvailable(keys);
        if (author < 0) return -1;
        if (role == AUTHOR) return author;
        if ("INTERVIEW_CODE_REVIEW".equals(purpose)) {
            for (int slot : List.of(5, REVIEWER.preferred, 3, 0, 4, 6)) {
                if (available(keys, slot) && !keys.get(slot).equals(keys.get(author))) return slot;
            }
            return -1;
        }
        // Keep the optional dedicated sixth credential working for existing installations.
        if ("INTERVIEW_CONTEXT_SUMMARY".equals(purpose) && available(keys, 5)) return 5;
        return available(keys, role.preferred) ? role.preferred : firstAvailable(keys);
    }

    static List<String> sharedPurposes(List<String> keys, String purpose) {
        int selected = slot(keys, purpose);
        if (selected < 0) return List.of(purpose);
        return Arrays.stream(values()).flatMap(role -> role.purposes.stream()).filter(other -> {
            int mapped = slot(keys, other);
            return mapped >= 0 && keys.get(selected).equals(keys.get(mapped));
        }).toList();
    }

    private static int firstAvailable(List<String> keys) {
        for (int i = 0; i < keys.size(); i++) if (available(keys, i)) return i;
        return -1;
    }
}
