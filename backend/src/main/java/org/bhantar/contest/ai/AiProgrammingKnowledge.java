package org.bhantar.contest.ai;

/** Small, deterministic reference answers for common stable language APIs. */
final class AiProgrammingKnowledge {
    private AiProgrammingKnowledge() {}

    static String answer(String question,String framework){
        if(!AiQuestionRouter.generalQuestion(question))return null;
        String text=question.toLowerCase(java.util.Locale.ROOT).replaceAll("[?!.]+$","");
        // Only handle simple current-clock questions. Formatting, persistence, parsing,
        // named time zones and composed requests need a tailored general answer.
        if(!text.matches("(?s).*(?:current|now|today).*(?:date|data\\s+time|time|datetime).*|.*(?:date|time|datetime).*(?:current|now|today).*")
                ||text.matches("(?s).*\\b(?:format|parse|convert|store|database|query|compare|duration|difference|epoch|timestamp format|schedule|display|endpoint|controller|request|response|serialize|serialization|json|timezone|time zone|utc|offset|yesterday|tomorrow)\\b.*"))return null;
        String language=text.matches(".*\\b(?:javascript|node|express)\\b.*")?"EXPRESS":text.matches(".*\\b(?:python|fastapi)\\b.*")?"FASTAPI":text.matches(".*\\b(?:java|spring\\s*boot|spring)\\b.*")?"SPRING_BOOT":framework;
        boolean date=text.matches(".*\\b(?:date|data\\s+time|datetime)\\b.*"),time=text.matches(".*\\b(?:time|datetime|timestamp)\\b.*");
        if("SPRING_BOOT".equals(language)&&text.matches(".*\\btimestamp\\b.*")&&!date)return "Use `java.time.Instant.now()` to get the current timestamp as an absolute instant. `Instant.now().toEpochMilli()` gives milliseconds since the Unix epoch.";
        if("SPRING_BOOT".equals(language)&&date!=time){
            return date?"Use `java.time.LocalDate.now()` to get today's local calendar date. For a particular time zone, use `LocalDate.now(ZoneId.of(\"Asia/Kolkata\"))`.":
                "Use `java.time.LocalTime.now()` for the current local time of day. Use `Instant.now()` when you need an absolute timestamp instead.";
        }
        if(date!=time)return null;
        return switch(language){
            case "SPRING_BOOT" -> """
                Use Java's `java.time` API in Spring Boot. No additional dependency is needed.

                ```java
                import java.time.LocalDateTime;
                import java.time.Instant;

                LocalDateTime localNow = LocalDateTime.now();
                Instant timestamp = Instant.now();
                ```

                - `LocalDateTime.now()` returns the local date and time using the server's default time zone, without storing the zone.
                - `Instant.now()` returns an absolute timestamp suitable for backend storage and UTC-based comparisons.
                - For testable services, inject a `Clock` and call `Instant.now(clock)`.
                """.strip();
            case "FASTAPI","PYTHON_STDIN" -> """
                Use Python's `datetime` module. FastAPI does not require a separate clock API.

                ```python
                from datetime import datetime, timezone

                local_now = datetime.now().astimezone()
                utc_now = datetime.now(timezone.utc)
                ```

                Use an aware UTC datetime for backend timestamps.
                """.strip();
            case "EXPRESS" -> """
                Use JavaScript's built-in `Date` API in Express.

                ```javascript
                const now = new Date();
                const utcTimestamp = now.toISOString();
                ```

                `now` represents the current instant. `toISOString()` formats it as a UTC timestamp.
                """.strip();
            default -> null;
        };
    }
}
