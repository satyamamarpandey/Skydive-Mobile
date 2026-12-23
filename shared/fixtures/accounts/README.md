# Account fixtures

Recorded request/response pairs of the fake identity service (tests/helpers/identity-fake.mjs, docs/ACCOUNTS-SPEC.md 13.1).
They are produced by tests/unit/accounts-fake-fixtures.test.mjs and rewritten with `UPDRAFT_WRITE_FIXTURES=1`. Do not edit by
hand: the web test fails when a file differs from what the fake produces. (web-strings.json is not a recorded flow: it stages the web UI
strings, see tests/unit/accounts-strings.test.mjs.)

Each file is one scripted flow:

```
{ "schema": 1, "name", "description",
  "fake": { projectId, apiKey, seed, startMs, webRedirectUri, webClientId, iosClientIds, appleAudiences, options },
  "steps": [ step, ... ] }
```

A step is one of

- `{"type":"request","request":{method,url,headers,bodyFormat,body},"response":{status,body}}` one HTTPS call the app makes.
  `url` is the real URL (host, path, `?key=`). `headers` holds only content-type and X-Firebase-Locale: platform headers
  (6.4) are the platform's own and are not part of the contract here. `bodyFormat` is `json` (body is an object), `form`
  (body is the urlencoded string) or `none` (GET). `response.body` is the parsed JSON the service answered.
- `{"type":"world","event":...}` something that happens outside the app: `verify`, `reset`, `advance` (milliseconds on the
  fake clock), `inject` (a service error, once or `times`), `disable`, `enable`, `remove`, `createUser`,
  `linkProviderDirect`, `enableTotp`, `totpNow`, `googleIdToken`, `appleIdentityToken`, `appleAuthorizationCode`,
  `googleVisit`, `googleAuthorizeIos`. A `result` field is what the app receives from that event (the Google ID token its
  credential port returns, the callback URL the browser returns, a TOTP code).

Replaying on a platform: feed the `world` results to the fake credential port or browser, make the client perform each
`request` step in order, answer it with the recorded `response` (MockWebServer, or a fake AuthTransport) and compare what the
client sent with the recorded request (method, path, `key`, the body fields). The ID tokens, refresh tokens and codes are fake
and deterministic. The clock starts at `startMs` and moves only by `advance` steps: a client under test must use an injected
clock set the same way.
