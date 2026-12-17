# API pagination and error contract

## Notification summary

The default notification response is a summary and never includes the recipient address or message body. This applies to create responses, `GET /notifications/{id}`, and status-list items. Detailed payload retrieval is intentionally not exposed until the authentication/tenant authorization work is implemented; clients should not infer that possession of a notification ID grants access to message content.

Summary fields:
- `id`
- `status`
- `channel`
- `createdAt`
- `updatedAt`
- `sentAt`
- `attemptCount`

## Status pagination

```http
GET /notifications/status?status=PENDING&page=0&size=20
```

Contract:
- `status` is required and must be one of `PENDING`, `QUEUED`, `PROCESSING`, `SENT`, `RETRY_SCHEDULED`, `FAILED`, or `DEAD_LETTERED`.
- `page` is zero-based and defaults to `0`.
- `size` defaults to `20`; valid range is 1–100.
- Ordering is fixed and deterministic: `createdAt DESC, id DESC`. Clients cannot override the order.
- The repository uses a database `Page` query; it never loads all matching rows into application memory.
- The `(status, created_at DESC, id DESC)` index supports the filter and order.
- An empty page returns an empty `content` array and zero totals.

Example response:

```json
{
  "content": [
    {
      "id": 42,
      "status": "PENDING",
      "channel": "EMAIL",
      "createdAt": "2026-12-17T10:00:00Z",
      "updatedAt": "2026-12-17T10:00:00Z",
      "sentAt": null,
      "attemptCount": 0
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1,
  "first": true,
  "last": true
}
```

## Problem Details errors

Errors use `application/problem+json` and a stable Problem Details-style structure. Standard fields are `type`, `title`, `status`, `detail`, and `instance`; the service adds `code`, `timestamp`, `path`, and `correlationId`. Validation errors also include an `errors` object keyed by field/parameter. The request correlation ID is the validated `requestId` header value or a generated UUID, and is also returned in the `requestId` response header.

Example validation response:

```json
{
  "type": "about:blank",
  "title": "Request validation failed",
  "status": 400,
  "detail": "One or more request parameters are outside the allowed range.",
  "instance": "/notifications/status",
  "code": "VALIDATION_FAILED",
  "timestamp": "2026-12-17T10:00:00Z",
  "path": "/notifications/status",
  "correlationId": "req-123",
  "errors": {
    "size": ["must be less than or equal to 100"]
  }
}
```

Stable error codes currently include:
- `VALIDATION_FAILED`
- `INVALID_PARAMETER`
- `MISSING_PARAMETER`
- `INVALID_REQUEST_BODY`
- `INVALID_IDEMPOTENCY_KEY`
- `IDEMPOTENCY_CONFLICT`
- `NOTIFICATION_NOT_FOUND`
- `NOTIFICATION_PERSISTENCE_FAILED`
- `METHOD_NOT_ALLOWED`
- `INTERNAL_ERROR`

A server error never returns SQL, provider, stack-trace or internal exception details. Use `correlationId` to find the corresponding server-side logs. The API intentionally returns a generic detail for unexpected failures.
