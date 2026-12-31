# Score Summary Service

## Ticket

The assessment score summary endpoint reports incorrect totals when event records are replayed or reversed. Correct the scoring service without changing the request or response contract.

## Acceptance criteria

- Count each nonblank event ID at most once; the first occurrence wins.
- `EARNED` adds the event's positive points.
- `REVERSED` subtracts the event's positive points.
- Return zero, not a negative total, when reversals exceed earned points.
- Reject an event with a missing ID, nonpositive points, or an unsupported type.

## Run and inspect

Requires Java 21 and Maven 3.9 or newer.

```powershell
mvn test
mvn spring-boot:run
```

The starter's tests are expected to fail until the bug is fixed. The endpoint is `POST /api/v1/scores/summary`. Example:

```json
{
  "events": [
    {"eventId":"e-1","points":10,"type":"EARNED"},
    {"eventId":"e-2","points":7,"type":"EARNED"},
    {"eventId":"e-3","points":3,"type":"REVERSED"}
  ]
}
```

Expected response: `{"totalPoints":14}`.
