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
## AI (router0)

All AI (quiz generation and review, the bulletin weather summary and quiz explanation, feed
moderation, the News filter) goes through **router0**, smallTech's OpenAI-compatible LLM gateway
(`https://api.router0.smalltech.in/v1`, `POST /chat/completions`). There is no other provider: the
Groq, Gemini, OpenAI, OpenRouter and direct Anthropic clients, the `QUIZ_*` fallback chain and the
Ops Dashboard's editable connection are gone.

- **Env vars:** `ROUTER0_API_KEY` (secret), `ROUTER0_MODEL` (default `claude-sonnet-5-5`; e.g.
  `claude-haiku-5-5`), `ROUTER0_BASE_URL` (default above). On Cloud Run the key is mounted from
  Secret Manager (`hashtaglocal-router0-api-key`, staging `hashtaglocal-staging-router0-api-key`;
  see `infra/cloud-run.md`, *router0 key*), never a plain env var.
- **No key = AI off, cleanly.** The startup log says `AI: off, ROUTER0_API_KEY is not set`. Quiz
  generation returns `503 AI_UNAVAILABLE`; the bulletin uses its plain weather line and an empty quiz
  explanation; feed posts go to human review instead of auto-publishing.
- **Ops Dashboard:** the **AI Provider** page (`/ops/ai-provider`, API `GET /admin/ai-provider`,
  `POST /admin/ai-provider/test`, ADMIN only) shows the endpoint, the model and whether a key is
  configured, and can send one test call. It cannot change anything; no route returns the key.
- **Errors:** a router0 failure (bad key, unknown model, quota) makes quiz generation return `502
  AI_PROVIDER_ERROR` with the reason. Error text is passed through a key redactor first.
- **Old data:** the `ai_configs` table (migration `V2__ai_configs.sql`) is no longer read or
  written. It is left in place (migrations are never edited); a later migration can drop it.
  `AI_CONFIG_ENCRYPTION_KEY` is no longer used.

## News

Once a day the `news` job searches the web through router0 (`POST /v1/search`, same key as the AI), lets
an AI filter keep only what changes a resident's day, and queues the stories for review in Ops → News.
Approved stories are public at `GET /api/v1/news?hashtag=bengaluru`. How it works, the data, the API and
how to measure a change to the filter: [NEWS_DESIGN.md](NEWS_DESIGN.md).

## Deployment

The app runs on Google Cloud Run. Pushing to `main` deploys production (`.github/workflows/deploy-prod.yml`).
Staging is deployed by hand from any branch (`main` by default) with `.github/workflows/deploy-staging.yml`;
there is no `staging` branch. Both run `_deploy.yml`: test, build the image, deploy a no-traffic revision,
smoke-test `/actuator/health`, then move traffic. All settings and credentials are GitHub repository
variables (`NAME`, with `NAME_STAGING` / `NAME_PRODUCTION` overrides); see [infra/cloud-run.md](infra/cloud-run.md).

- **Background jobs** (event ingestion, weather bulletin, portal issues, session cleanup, feed moderation, News)
  run from Cloud Scheduler calling `POST /jobs/{name}`, not from in-process timers
  (`SCHEDULER_ENABLED=false` on Cloud Run). Locally the `@Scheduled` timers still run as before.
- **Event ingestion and BBMP complaints** use the scraper0 v2 API (`SCRAPER0_BASE_URL`, `SCRAPER0_API_KEY`).
  Ingestion reads every enabled row of `event_sources`, which admins manage under `/admin/event-sources`
  (Ops Dashboard → Event sources). With no `SCRAPER0_BASE_URL`, both are off; `SCRAPER0_API_KEY`
  is required with it (an error is logged at startup otherwise). scraper0 returns each event's own image link, which
  may expire, so the import copies images to GCS straight away and notes on the source how many it could not copy.
- **One-click BBMP reports** (Ops Review page, Bengaluru only): `GET /admin/portal/report_issue/draft` has the AI
  (router0) pick the category and sub-category from the issue's photos and write a description, and the report
  files with the #local portal login stored on the server (`BBMP_USERNAME`, and `BBMP_PASSWORD` from Secret
  Manager; see [BBMP login](infra/cloud-run.md#bbmp-login)). A login in the request's `context.auth` wins over
  it; the Ops page sends none. The draft's shape is in [report_complaint.md](report_complaint.md).
- **Migrations** use Flyway (`src/main/resources/db/migration`, enabled with `FLYWAY_ENABLED=true`, which the
  deploy sets). See the [migration rules](src/main/resources/db/migration/README.md).
- The older VM-based deployment is described in [infra/deployment.md](infra/deployment.md).
