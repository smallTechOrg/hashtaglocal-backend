# Gov Portal Complaint Reporting API - Backend Spec

## Objective
Implement and document a bastion API that accepts complaint payloads from frontend, validates them, forwards them to the staging scraper endpoint, and returns a tracking ID.

## Endpoint
- Method: `POST`
- Path: `/api/v1/report_complaint`
- Auth: Reuse the same authentication mechanism currently used by ops/admin review APIs (if applicable in current backend design).

## Request Contract

### Request JSON
```json
{
  "source": "GOV_ISSUE_PORTAL",
  "context": {
    "portal": "SMARTONEBLR",
    "action": {
      "type": "REPORT_ISSUE",
      "data": {
        "category": "Road Engineering",
        "sub_category": "Potholes",
        "description": "Broken road near signal",
        "media_url": "https://example.com/image.jpg",
        "latitude": "12.9716",
        "longitude": "77.5946"
      }
    },
    "auth": {
      "username": "portal_user",
      "password": "portal_pass"
    }
  }
}
```

### Validation Rules
1. `source` is required.
2. `source` accepted values:
   - `GOV_PORTAL_ISSUE` (primary)
   - `GOV_ISSUE_PORTAL` (optional backward compatibility)
3. `context.portal` is required (non-empty string).
4. `context.action.type` is required and must be exactly `REPORT_ISSUE`.
5. `context.action.data.category` is required.
6. `context.action.data.sub_category` is required.
7. `context.auth` is optional. Without it (or with both fields blank) the login stored on the server
   is used (`BBMP_USERNAME`, `BBMP_PASSWORD`; see infra/cloud-run.md, *BBMP login*). With it, both
   `username` and `password` are required; half a login is a 400. No login anywhere is a 500
   `CONFIGURATION`.
8. `category` and `sub_category` are sent as the portal's dropdown shows them: an escaped `\/` becomes
   `/`, and spaces are collapsed and trimmed.
9. `description`, `media_url`, `latitude`, `longitude` are optional and accepted as strings.
   The portal only accepts letters and spaces in the description, so anything else (digits,
   punctuation, line breaks) is replaced by spaces before sending.
10. `context.action.force` (optional, boolean): after a 409 `OUTCOME_UNKNOWN`, the operator checked
    the portal and nothing was filed, so file it again. It only takes effect while scraper0 still
    reports that outcome as unknown; if the first attempt did file, its tracking id is returned.

An issue that already has complaints can be reported again with the same request: it files the
issue's next complaint.

The Ops Review page first asks `GET /admin/portal/report_issue/draft?issue_id=` (admins only) for
an AI draft, and files it with one click:

```json
{
  "data": {
    "portal": "SMARTONEBLR",
    "draft": { "category": "string | null", "sub_category": "string | null", "description": "string | null" }
  }
}
```

`portal` names the portal the issue goes to, as `context.portal` names it, and so how to read
`draft`: each portal has its own form. Today it is always `SMARTONEBLR`. The description is the
issue's own when the portal accepts it, else the AI's. The AI's category and sub-category are
checked against the portal's list (`src/main/resources/bbmp/categories.json`). When the draft fails
it answers with the usual error body (`{"error": {"message", "errors": [{"type", "message"}]}}`) and
no `data`: 503 `AI_UNAVAILABLE` when the AI is off; 502 `AI_PROVIDER_ERROR` when it fails, gives no
usable answer, or picks a category or sub-category that is not on the list; 400 for an unknown or
missing `issue_id`. A pick that passes the check but that BBMP still refuses fails the report
(422), not the draft. The Ops page sends no
`context.auth`: the report uses the login stored on the server.
The Ops History page shows an issue's complaints and can report it again.

## Downstream Forwarding
- File the complaint through scraper0 v2 (`SCRAPER0_BASE_URL`, the scraper0 API service):
  - `POST /v2/sites/smartoneblr-com/actions/report_issue/write`
  - `Idempotency-Key: hashtaglocal-issue-{issue_id}` for an issue's first complaint, and
    `hashtaglocal-issue-{issue_id}-r{n}` for its n-th, where n is one more than the complaints stored
    for the issue. Until a complaint is stored, a repeat call gets the same key and returns that
    complaint's `tracking_id` (or "still running") instead of filing again.
- Behavior:
  - 200: store and return `tracking_id`.
  - 202 (still running): 503, try again shortly.
  - 409 `outcome_unknown`: 409 `OUTCOME_UNKNOWN`, the complaint may have been filed; the message adds
    what scraper0 saw (the step that failed, and what the page showed). Check the portal; if nothing
    was filed, send the same request with `force`.
  - 422 `action_failed`: 422 with the portal's message; nothing was filed.

## Success Response
- HTTP `200 OK`
- Response JSON:

```json
{
  "data": {
    "tracking_id": 232
  }
}
```

Notes:
- `tracking_id` must be numeric.

## Error Handling
Return non-200 status codes with clear, debuggable messages.

Recommended mapping:
- `400 Bad Request`: payload validation failures.
- `401/403`: auth failure, if endpoint-level auth applies.
- `502 Bad Gateway`: downstream returns error/invalid response.
- `504 Gateway Timeout`: downstream did not respond in configured timeout window.

Recommended error body:
```json
{
  "error": {
    "code": "DOWNSTREAM_TIMEOUT",
    "message": "Government portal request timed out",
    "details": null
  }
}
```

## Timeout and Long-Running Behavior
- External gov workflow can be slow.
- Frontend wait budget: up to `300 seconds`.
- Configure app HTTP client timeout and relevant proxy/gateway timeout settings to support up to 300 seconds where possible.
- Ensure timeout errors are deterministic and return a meaningful response body.

## Acceptance Criteria
1. Endpoint accepts payload in the contract above.
2. Successful downstream submission returns `200` with numeric `tracking_id`.
3. Validation and downstream failures return consistent, actionable error responses.
4. Contract is fully documented: fields, validation, success, and error models.

## Implementation Notes (Suggested)
- Add DTO-level validation for required fields.
- Add service-layer guard for fixed enum-like values (`source`, `action.type`).
- Add integration tests for:
  - happy path (returns tracking ID)
  - invalid source
  - missing required fields
  - downstream 5xx
  - downstream timeout