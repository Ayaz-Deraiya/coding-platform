# Spring Boot Code-Debugging Reference

This downloadable sample contains a small, deliberately faulty Spring Boot service, its acceptance tests, and a separate worked solution. It demonstrates the expected project layout and the code-debugging workflow; it is not the source code for a live assessment.

## Starter project

The starter exposes `POST /api/v1/scores/summary`. The ticket and expected behavior are in `starter/README.md`. The tests intentionally fail before the defect is fixed.

1. Install Java 21 and Maven 3.9 or newer.
2. Change into `starter/`.
3. Run `mvn test`.
4. Fix the scorer so the acceptance tests pass, then run `mvn spring-boot:run`.

## Worked solution

`solution/ScoreService.java` shows one correct implementation. Copy it over the starter's service and rerun the tests. The solution is for this sample exercise only.

## Project layout

```text
starter/
  src/main/java/com/example/debugging/
  src/test/java/com/example/debugging/
solution/
  ScoreService.java
```
