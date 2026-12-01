# hashtag-local
the backend for #local, a location based community platform

## Prerequisites

### Install Java
Install Java using the IntelliJ console.
Refer `.tool-versions` for the exact java version.

### Install Postgres (with PostGIS)
We are currently using version 18 of postgres.
And version 3.6 of PostGIS.

### Build using Gradle
Once you have downloaded the JDK onto IntelliJ, you can build using gradle.
You can do this via the GUI or via this command:
```declarative
./gradlew build
```

### Connect with GCS bucket
No key is needed. Without a key file the app uses Application Default Credentials
(`gcloud auth application-default login` locally; the runtime account on Cloud Run). A user login
cannot sign URLs, so also set `GCS_SIGNING_SERVICE_ACCOUNT` to a service account you may impersonate
(`roles/iam.serviceAccountTokenCreator`). A key file at `GOOGLE_APPLICATION_CREDENTIALS` (or
`gcs-key.json`) is still used when present. See `infra/cloud-run.md` for the IAM the runtime account needs.

### Connect with Firebase for notifications
No key is needed: with no `firebase-key.json` (`FIREBASE_CREDENTIALS_PATH`) the app uses Application
Default Credentials and the project in `FIREBASE_PROJECT_ID` (default `GCS_PROJECT_ID`). With neither a
key file nor a project id, push notifications are off.

If Gradle is running, stop it using:
```declarative
./gradlew --stop
```
After setting the credentials, run your Gradle build command as usual.

## Running the Application
You can run the app via GUI or via this command
```declarative
./gradlew bootRun --args='--spring.profiles.active=local'
```
Verify if the app is up on http://localhost:8080/actuator/health
You can also check the OpenAPI docs on http://localhost:8080/v1/swagger-ui/index.html

## Configuring Local
You can override the `src/main/resources/application.yaml` by creating a `src/main/resources/application-local.yaml` and override the values you need starting with DB.
You will have to do the same for running the tests: `src/test/resources/application-test.yaml`.

Also, make sure to create the necessary DBs as well on your local:
"hashtaglocal" and "hashtaglocaltest".

## Linting
We are using [spotless](https://github.com/diffplug/spotless) to do linting checks.
The linting checks will automatically run at build. 
But if you want to check the linting without building, use this command:
```declarative
./gradlew check
```
To fix any linting issues, run this:
```declarative
./gradlew :spotlessApply
```

## Testing
To run all the test cases, use this command:
```declarative
./gradlew test
```
## AI connection (Ops Dashboard)

All AI (quiz generation and review, the bulletin weather summary and quiz explanation, feed
moderation) uses the AI connection an admin saves on the Ops Dashboard's **AI Provider** page
(`/ops/ai-provider`, API `/admin/ai-provider`, ADMIN only): a name the admin chooses, an
OpenAI-compatible endpoint, a model and an API key. There is no other provider config: the old
`GROQ_API_KEY` (bulletin) and `GEMINI_API_KEY` (feed moderation) are gone. With nothing saved, it
uses the `QUIZ_*` fallback chain from `.env`, which is **deprecated** (its Groq and Gemini levels
will be removed).

- **Env var:** `AI_CONFIG_ENCRYPTION_KEY`, base64 of 32 random bytes (`openssl rand -base64 32`).
  The saved API key is stored only as AES-256-GCM ciphertext under this key; no endpoint ever
  returns the key (only `has_key` and its last 4 characters). Without the env var a key cannot be
  saved. Optional: `AI_CONFIG_ALLOW_PRIVATE_ENDPOINTS` (default `false`), `AI_CONFIG_CACHE_TTL`
  (default `30s`). To rotate it, set `AI_CONFIG_ENCRYPTION_KEY_PREVIOUS` to the old value and
  `AI_CONFIG_ENCRYPTION_KEY` to the new one; startup re-encrypts the stored key (see
  `infra/cloud-run.md`, *Rotating AI_CONFIG_ENCRYPTION_KEY*).
- **Migration:** `src/main/resources/db/migration/V2__ai_configs.sql` creates
  `ai_configs`, which is both the current config and its history: every Save adds a new row with
  `is_active = true` and sets the previous row inactive, and **Remove key** sets the active row
  inactive. Only the active row keeps the encrypted key; inactive rows keep who created and changed
  them and when (and the key's last 4 characters).
  Flyway runs it on start when `FLYWAY_ENABLED=true` (Cloud Run); locally, Hibernate creates the
  table, or run the file with
  `psql -d hashtaglocal -f src/main/resources/db/migration/V2__ai_configs.sql`.
- **Switching AI:** enter a name (e.g. "Claude"), the provider's OpenAI-compatible endpoint, the
  model and the key, click **Test**, then **Save**. Every AI feature (quiz generation, the
  bulletin weather summary and quiz explanation, feed moderation) uses it from the next call, with no
  restart (other instances pick it up within the cache TTL). Leaving the key blank keeps the saved
  key, but only for the same endpoint host. **Remove key** sets the connection inactive and clears
  its key, so the AI goes back to the deprecated `.env` chain.
- **Endpoints:** every connection uses the OpenAI Chat Completions format, which the major
  providers accept, e.g. Claude `https://api.anthropic.com/v1`, ChatGPT
  `https://api.openai.com/v1`, Gemini `https://generativelanguage.googleapis.com/v1beta/openai`,
  OpenRouter `https://openrouter.ai/api/v1`. A base URL gets `/chat/completions` appended; a full
  URL is used as is. The request sends `max_tokens`, and retries with `max_completion_tokens` when
  the server asks for it (OpenAI's reasoning models). `<think>` blocks are stripped from replies.
- If the saved connection fails (bad key, unknown model, quota), quiz generation returns `502
  AI_PROVIDER_ERROR` with the reason, instead of silently falling back to `.env`.

## Deployment

The app runs on Google Cloud Run. Pushing to `main` deploys production and pushing to `staging` deploys
staging, through `.github/workflows/deploy.yml`: test, build the image, deploy a no-traffic revision,
smoke-test `/actuator/health`, then move traffic. All settings and credentials are GitHub repository
variables (`NAME`, with `NAME_STAGING` / `NAME_PRODUCTION` overrides); see [infra/cloud-run.md](infra/cloud-run.md).

- **Background jobs** (event ingestion, weather bulletin, portal issues, session cleanup, feed moderation)
  run from Cloud Scheduler calling `POST /jobs/{name}`, not from in-process timers
  (`SCHEDULER_ENABLED=false` on Cloud Run). Locally the `@Scheduled` timers still run as before.
- **Event ingestion and BBMP complaints** use the scraper0 v2 API (`SCRAPER0_BASE_URL`, `SCRAPER0_API_KEY`).
  Ingestion reads every enabled row of `event_sources`, which admins manage under `/admin/event-sources`
  (Ops Dashboard → Event sources). With no `SCRAPER0_BASE_URL`, both are off; `SCRAPER0_API_KEY`
  is required with it (an error is logged at startup otherwise). scraper0 returns each event's own image link, which
  may expire, so the import copies images to GCS straight away and notes on the source how many it could not copy.
- **Migrations** use Flyway (`src/main/resources/db/migration`, enabled with `FLYWAY_ENABLED=true`, which the
  deploy sets). See the [migration rules](src/main/resources/db/migration/README.md).
- The older VM-based deployment is described in [infra/deployment.md](infra/deployment.md).
