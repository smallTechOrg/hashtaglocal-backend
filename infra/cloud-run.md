# Cloud Run Deployment - Hashtag Local Backend

Replaces the manual VM deploy in [deployment.md](deployment.md). GitHub Actions builds a container,
deploys a Cloud Run revision with no traffic, smoke-tests it, then promotes it.

**Two workflows, two environments.**

| Workflow | Deploys to | Runs automatically | Run by hand |
|---|---|---|---|
| `deploy-staging` | `hashtaglocal-backend-staging` (`api-staging.smalltech.in/local`) | never (there is no `staging` branch) | from **any** branch (`main` by default): *Actions → deploy-staging → Run workflow*, pick the branch |
| `deploy-prod` | `hashtaglocal-backend` (`api.smalltech.in/local`) | every push to `main` | from `main` only |

Both call `_deploy.yml` (test, build, deploy with no traffic, smoke test, promote). Each has its own GCP deploy
account. Staging's can be used from any branch but can only touch staging. Production's can only be obtained
by runs on `main`, and GCP enforces this, so editing a workflow on a branch cannot deploy production.
Settings are the secrets of the GitHub Environment of the same name (`staging`, `production`).

**A branch created before these workflows existed** needs `main` merged in once, because a manual run uses the
workflow file from the branch you pick.

**Who owns what.**
- [`smallTechOrg/infra`](https://github.com/smallTechOrg/infra) (Terraform) creates the service, its
  IAM (public invoker), the serverless NEG behind `api.smalltech.in/local`, the Cloud Scheduler jobs and
  the uptime check.
- This workflow only rolls out revisions (image, env, CPU/memory, scaling) and moves traffic to them.
  Terraform never touches those.

## Flow (`.github/workflows/_deploy.yml`)

1. **test** - `./gradlew test` against a throwaway PostGIS database (`_test.yml`, which also runs on
   every pull request via `ci.yml`). A red test stops the deploy.
2. **build** - `docker build` from the root `Dockerfile`, pushed to Artifact Registry as
   `<region>-docker.pkg.dev/<project>/hashtaglocal-backend/hashtaglocal-backend:<sha>`.
3. **deploy** - new revision with **no traffic**, tagged `candidate` (the first deploy of a service goes straight to 100%).
4. **smoke test** - `GET /actuator/health` on the candidate URL must return 200 (app up *and* database reachable). Otherwise users stay on the old revision.
5. **promote** - all traffic moves to the new revision.

Re-run by hand: Actions → *Deploy to Cloud Run* → *Run workflow*, pick the branch.

## Migrations

Schema changes run **automatically at startup**: Flyway (`FLYWAY_ENABLED=true` on Cloud Run) applies the
new files in `src/main/resources/db/migration` (`V2__...sql`, `V3__...sql`, ...) before the app serves
traffic. If one fails, the revision does not start, the smoke test fails and users stay on the old revision.
No more running `scripts/migrate-*.sql` by hand for new changes. See the README in that folder for the rules.

**Before the first deploy of each environment**, check that every existing `scripts/migrate-*.sql` is already
applied to that database. The first start baselines the database at version 1 (`FLYWAY_BASELINE_VERSION`),
which marks all of them as done and never runs them. Hibernate (`ddl-auto: update`) still creates new
tables and columns; migrations are for constraints, indexes, back-fills, renames and drops.
Local dev and tests leave Flyway off.

## Background jobs

Same pattern as `chatbot0`. On a VM the app ran five `@Scheduled` jobs on its own timer. Cloud Run
instances have no reliable background CPU and may be several, so there the timer is off
(`SCHEDULER_ENABLED=false`) and Cloud Scheduler calls the app instead:

```
Cloud Scheduler --(cron, OIDC token)--> POST /jobs/{name} --> the job runs inside the request
```

| Scheduler job (`<service>-<name>`) | Endpoint | Cron variable (Spring cron) | Default | Off when |
|---|---|---|---|---|
| `event-ingestion` | `/jobs/event-ingestion` | `EVENTS_SCRAPE_CRON` | `0 */30 * * * *` | cron is `-`, or `SCRAPER0_BASE_URL` / `SCRAPER0_API_KEY` empty |
| `bulletin-weather` | `/jobs/bulletin-weather` | `BULLETIN_WEATHER_CRON` | `0 0 8 * * *` | `BULLETIN_ENABLED=false` |
| `portal-issue-tracking` | `/jobs/portal-issue-tracking` | `PORTALISSUE_CRON` | `0 0 1 * * *` | `PORTALISSUE_ENABLED=false` |
| `session-cleanup` | `/jobs/session-cleanup` | `AUTH_SESSION_CLEANUP_CRON` | `0 0 3 * * *` | cron is `-` |
| `feed-moderation-sweep` | `/jobs/feed-moderation-sweep` | `FEED_MODERATION_SWEEP_CRON` | `0 * * * * *` | cron is `-` |
| `scrape-bbmp` | `/jobs/scrape/BBMP` (manual runs; the daily run is the Cloud Run job below) | `ISSUEIMPORT_BBMP_CRON` | `0 0 2 * * *` | `ISSUEIMPORT_BBMP_ENABLED=false` |

- **The schedule lives in `smallTechOrg/infra`** (Terraform, `hashtaglocal.tf`). Change a cron there
  by pull request. The cron comes
  from the variable above (so existing values keep working: the seconds field is dropped for Cloud
  Scheduler), in `Asia/Kolkata`. `-` or `*_ENABLED=false` switches a job off.
- **Paused until cutover.** The jobs are created paused (Terraform `paused = true`) and resumed in the
  same change that moves `/local` to Cloud Run and stops the VM service. **Never run them while the VM
  still runs the same jobs against the same database**, or every job runs twice (duplicate event
  imports, duplicate push notifications).
- **Auth.** The service is public, so the endpoint checks the caller itself (`JobInvokerVerifier`): a
  Google-signed OIDC token with audience `<service>-jobs` from the service account
  `hashtaglocal-scheduler@`. Anything else gets 401. With either setting unset every call is refused.
- **One run at a time.** Each run holds a PostgreSQL advisory lock for that job, so a manual run or a
  second instance cannot overlap it; an overlapping call answers 409 and does nothing.
- **Responses:** 200 finished (or the job is switched off in this environment), 401 caller not allowed,
  404 unknown job, 409 already running, 500 the run failed, 503 database unreachable.

### BBMP scrape: a Cloud Run job

The daily BBMP scrape (issue importer) can take more than the 30 minutes Cloud Scheduler waits for a
reply, and should not load the instances that serve users, so it runs as its own Cloud Run job:

```
Cloud Scheduler (02:00 IST) --> Cloud Run job <service>-scrape-bbmp --> scrapes once, exits
```

- **Same image and settings as the service.** After the service is healthy, the deploy updates the job
  (`gcloud run jobs update`) with the service's env file and secrets, plus `ISSUEIMPORT_RUN_ONCE=BBMP`
  (scrape once, then exit) and `ISSUEIMPORT_BBMP_MAX_RUN_MINUTES=110`. Task timeout 2 hours, no
  retries.
- **Exit code.** 0: the run finished, with or without new complaints. 1: the run failed, or scraper0
  failed and cut it short (what was found before is still saved, and the next run continues from it),
  or another run held the lock. So a night when scraper0 is down shows as a failed execution.
- **Switched off with the endpoint:** when `ISSUEIMPORT_BBMP_ENABLED` is not `true` in the environment,
  the job only logs that the scrape is off and exits 0, as `POST /jobs/scrape/BBMP` answers 200 then.
  Set it to `true` in the GitHub Environment before resuming the schedule.
- **Created by `smallTechOrg/infra`**, with its schedule and IAM (the deploy account may update it, the
  scheduler account may start it). Until it exists the deploy step is skipped with a warning.
- **Same lock as `POST /jobs/scrape/BBMP`**, so a manual run and the job never overlap; the second one
  exits 1 (job) or answers 409 (endpoint).
- Safe to re-run: each run continues after the highest complaint number saved, and the import matches
  on platform and complaint number.

Run it now: `gcloud run jobs execute hashtaglocal-backend-staging-scrape-bbmp --region us-central1`

Run one now, without waiting for its cron:

```bash
gcloud scheduler jobs run hashtaglocal-backend-staging-session-cleanup --location us-central1
```

## Runtime account and keyless credentials

Both services run as `hashtaglocal-backend-run@ai-agent-boilerplate0.iam.gserviceaccount.com`. Without
`GCS_KEY_JSON` / `FIREBASE_KEY_JSON` the app uses it through Application Default Credentials (the
metadata server), so no key exists anywhere. It needs (granted in `smallTechOrg/infra`):

| Role | On | Why |
|---|---|---|
| `roles/storage.objectUser` | buckets `hashtaglocalbucket` (production) and `hashtaglocalbucket-staging` (staging) | upload (`storage.create`), delete, and the objects behind signed GET / PUT URLs (a signed URL acts with the signer's permissions) |
| `roles/iam.serviceAccountTokenCreator` | the service account `hashtaglocal-backend-run@` itself | sign URLs without a key: the client calls IAM `signBlob` as itself (`iam.serviceAccounts.signBlob`) |
| `roles/firebasecloudmessaging.admin` | project `ai-agent-boilerplate0` (the Firebase project) | send push notifications (`cloudmessaging.messages.create`) |

The IAM Credentials API (`iamcredentials.googleapis.com`) and FCM API (`fcm.googleapis.com`) must be
enabled (they are). Firebase uses project `FIREBASE_PROJECT_ID`, default `GCS_PROJECT_ID` (set by the
workflow). The app mints no Firebase custom tokens, so Firebase itself needs no signing permission.

Locally, ADC is usually your user login (`gcloud auth application-default login`), which cannot sign
URLs: set `GCS_SIGNING_SERVICE_ACCOUNT` to a service account you hold `serviceAccountTokenCreator` on,
or keep using a key file locally.

## router0 key

All AI goes through router0 (see the README, *AI (router0)*). Its API key is in Secret Manager, like the
other credentials (see *One-time setup*, step 1), mounted into the service as `ROUTER0_API_KEY`:

| Environment | Secret | Readable by (`roles/secretmanager.secretAccessor`) |
|---|---|---|
| production | `hashtaglocal-router0-api-key` | `hashtaglocal-backend-run@` |
| staging | `hashtaglocal-staging-router0-api-key` | `hashtaglocal-backend-run@` (staging and production share this runtime account) |

The deploy (`_deploy.yml`, step *Secret Manager secrets*) mounts `<secret>:latest` only when the secret has an
enabled version, because Cloud Run refuses a revision whose secret has none. Until then the
service runs with AI off (startup log `AI: off, ROUTER0_API_KEY is not set`) and the deploy shows a
warning. To check for a version, the deploy account needs `roles/secretmanager.viewer` (metadata
only, not the value) on its environment's secret.

To turn AI on: create a router0 API key for hashtaglocal (one per environment), then

```sh
printf '%s' "$KEY" | gcloud secrets versions add hashtaglocal-router0-api-key --data-file=- --project ai-agent-boilerplate0
# and the deploy account must be able to see it (one time):
gcloud secrets add-iam-policy-binding hashtaglocal-router0-api-key --project ai-agent-boilerplate0 \
  --member serviceAccount:hashtaglocal-deploy-prod@ai-agent-boilerplate0.iam.gserviceaccount.com \
  --role roles/secretmanager.viewer
```

(staging: `hashtaglocal-staging-router0-api-key` and `hashtaglocal-deploy-staging@`), then deploy.
The Ops Dashboard's **AI Provider** page shows *configured* and has a **Test** button.

## mail0 token

New users get a welcome email through mail0, smallTech's email service (`https://mail0.smalltech.in`). Its API
token is in Secret Manager, mounted as `MAIL0_TOKEN`:

| Environment | Secret | Readable by (`roles/secretmanager.secretAccessor`) |
|---|---|---|
| production | `hashtaglocal-mail0-token` | `hashtaglocal-backend-run@` |
| staging | `hashtaglocal-staging-mail0-token` | `hashtaglocal-backend-run@` |

As with the router0 key, the deploy mounts it only when the secret has an enabled version. Without it no welcome
email is sent, and nothing else changes. To turn it on: the secrets are declared in smallTechOrg/infra; create a
token on mail0's Tokens page (one per environment), add it as a version, and deploy. To turn it off, revoke the
token there or disable the version and deploy.

## BBMP login

The Ops Review page reports Bengaluru issues to the BBMP portal (SmartOne, through scraper0) with one
click, using the #local account on the portal. Its username is the GitHub Environment secret
`BBMP_USERNAME`; its password is in Secret Manager, mounted as `BBMP_PASSWORD`:

| Environment | Secret | Readable by (`roles/secretmanager.secretAccessor`) |
|---|---|---|
| production | `hashtaglocal-bbmp-password` | `hashtaglocal-backend-run@` |
| staging | `hashtaglocal-staging-bbmp-password` | `hashtaglocal-backend-run@` |

As with the router0 key, the deploy mounts it only when the secret has an enabled version. Without
it (or without `BBMP_USERNAME`) the Ops page asks the reviewer for a login under **Edit**, as before.
A login typed there always wins over the stored one.

```sh
gcloud secrets create hashtaglocal-bbmp-password --project ai-agent-boilerplate0 --replication-policy automatic
printf '%s' "$BBMP_PASSWORD" | gcloud secrets versions add hashtaglocal-bbmp-password --data-file=- --project ai-agent-boilerplate0
gcloud secrets add-iam-policy-binding hashtaglocal-bbmp-password --project ai-agent-boilerplate0 \
  --member serviceAccount:hashtaglocal-backend-run@ai-agent-boilerplate0.iam.gserviceaccount.com \
  --role roles/secretmanager.secretAccessor
gcloud secrets add-iam-policy-binding hashtaglocal-bbmp-password --project ai-agent-boilerplate0 \
  --member serviceAccount:hashtaglocal-deploy-prod@ai-agent-boilerplate0.iam.gserviceaccount.com \
  --role roles/secretmanager.viewer
```

(staging: `hashtaglocal-staging-bbmp-password` and `hashtaglocal-deploy-staging@`), then set
`BBMP_USERNAME` in the GitHub Environment and deploy. A `BBMP_PASSWORD` set in GitHub is ignored.

## Things that differ from the VM

- **Background jobs** run from Cloud Scheduler, not from the app's own timer (see
  [Background jobs](#background-jobs)). The service keeps `--no-cpu-throttling` and
  request-based billing (organisation policy). There is no CPU after a response, so the feed push
  notification is sent **inside** the publishing request (`FEED_NOTIFICATION_INLINE=true`) instead
  of on a background thread. The VM keeps the background send. `max-instances` is 1 by default (`CLOUD_RUN_MAX_INSTANCES`); more is safe
  for the jobs, but every instance opens up to 10 database connections.
- **Configuration and credentials** are secrets of the GitHub Environment `production` (Settings →
  Environments → production), so they are masked in the public Actions logs. Repository *variables*
  are never read by the workflow. Anyone who can edit the repository's environments can change them
  without GCP access. Values end up as plain Cloud Run env vars, visible to anyone who can view the
  service in GCP.
  **No service-account keys** are needed: GCS and Firebase use the runtime account
  `hashtaglocal-backend-run@` (see [Runtime account and keyless credentials](#runtime-account-and-keyless-credentials)).
  The legacy `GCS_KEY_JSON` / `FIREBASE_KEY_JSON` secrets still work while they exist (the container's
  `docker-entrypoint.sh` writes them to `/tmp/keys/` at start); delete them to switch to keyless.
- **Logs** go to stdout (Cloud Logging); the log file is turned off.
- **Database** is reached through Direct VPC egress on the `default` network
  (private ranges only), because Cloud SQL has a private IP.
- **Load balancer.** The service gets a `*.run.app` URL, but the apps call it through
  `/local` and `/localstaging` on the shared load balancer. Moving that traffic means
  swapping the backend behind those routes from the VM to a serverless NEG for the
  Cloud Run service (see `scripts/lb_cutover.sh` in `chatbot0`). Until that is done
  the VMs keep serving. Do not stop them before the switch.

## One-time setup

1. **GitHub repository variables** (Settings → Secrets and variables → Actions → *Variables*).
   App settings are GitHub Environment secrets. Credentials are **not**: the database password, the Google
   Maps key, the Google OAuth client secret, the scraper0 key and the router0 key are Secret Manager secrets
   (`hashtaglocal-<name>` for production, `hashtaglocal-staging-<name>` for staging: `db-password`,
   `google-maps-api-key`, `google-oauth-client-secret`, `scraper0-api-key`, `router0-api-key`; Terraform in
   smallTechOrg/infra), mounted by the deploy as `SPRING_DATASOURCE_PASSWORD`, `GOOGLE_MAPS_API_KEY`,
   `GOOGLE_OAUTH_CLIENT_SECRET`, `SCRAPER0_API_KEY` and `ROUTER0_API_KEY`. A GitHub setting of one of those
   names is ignored. To change one, add a version to the secret and deploy again. The workflow masks the
   sensitive settings in its logs and never prints values.

   Required, per environment (`NAME_STAGING` for `staging`, `NAME_PRODUCTION` for `main`; a plain `NAME`
   is used by both). The deploy fails and names the missing ones:

   | Variable | Value |
   |---|---|
   | `SPRING_DATASOURCE_URL_<ENV>` | full JDBC URL, e.g. `jdbc:postgresql://10.110.112.7:5432/hashtaglocal` |
   | `SPRING_DATASOURCE_USERNAME_<ENV>` | database user |

   The password (raw, not URL-encoded) is the Secret Manager secret `<prefix>-db-password`, and the scraper0
   key (sent as `X-API-Key`; required whenever `SCRAPER0_BASE_URL` is set) is `<prefix>-scraper0-api-key`.
   Optional GitHub credential (the app default is empty or off): `SPRING_MAIL_PASSWORD`.
   BBMP complaints go through scraper0 too (`SCRAPER0_BASE_URL`, the scraper0 **API** service, not its
   dashboard), so the old-scraper settings `PORTALISSUE_SCRAPE_URL`, `PORTALISSUE_REPORT_SCRAPE_URL` and
   `PORTALISSUE_AUTH_*` are retired and ignored. Optional: `BBMP_USERNAME`, the portal account the Ops
   Review page files with; its password is a Secret Manager secret (see [BBMP login](#bbmp-login)).
   All AI (quizzes, bulletin texts, feed moderation) goes through router0. Its key is **not** a GitHub
   setting: it is in Secret Manager (see [router0 key](#router0-key)); a `ROUTER0_API_KEY` set in GitHub
   is ignored, as are the retired `GROQ_*`, `GEMINI_*`, `QUIZ_*`, `OPENAI_*`, `OPENROUTER_*`,
   `ANTHROPIC_*` and `AI_CONFIG_*` settings. Optional: `ROUTER0_MODEL`, `ROUTER0_BASE_URL`. Without a
   key, feed posts go to human review instead of auto-publishing.
   Legacy, being removed: `GCS_KEY_JSON` / `FIREBASE_KEY_JSON` (whole key files). While set they win
   over the runtime account.

   Everything else is listed under *GitHub settings* below.

2. **GCP** (one time, as project Owner). Already done for `ai-agent-boilerplate0`:
   - Enable the Cloud Run, Artifact Registry, Cloud Scheduler and IAM Credentials APIs.
   - Create the Artifact Registry repository `hashtaglocal-backend`.
   - Create the service accounts `hashtaglocal-backend-run@` (runtime) and `hashtaglocal-scheduler@`
     (Cloud Scheduler invoker), with no roles.
   - Give the shared `github-deployer@` the roles `run.admin`, `artifactregistry.writer`,
     `cloudscheduler.admin` and `compute.networkUser`, and *act as* on the two accounts above.
   - Add a Workload Identity provider `hashtaglocal-github` to the `github` pool, limited to this
     repository, and let that repository impersonate
     `github-deployer@` (`roles/iam.workloadIdentityUser`). No deploy key is stored.

3. **GitHub** repository settings:

   | Kind | Name | Notes |
   |---|---|---|
   | Variable | `GCP_PROJECT` | project id |
   | Variable | `GCP_WORKLOAD_IDENTITY_PROVIDER`, `GCP_DEPLOYER_SA` | GitHub signs in to Google keylessly (no deploy key is stored) |
   | Variable | the required and optional credentials above | see step 1 |
   | Variable | any setting in the list below | plain app setting |
   | Variable | `EXTRA_ENV` | anything else, one `KEY=VALUE` per line (`#` for comments) |
   | Variable | `CLOUD_SCHEDULER_ENABLED` (or `_STAGING` / `_PRODUCTION`) | `true` to let the background jobs run; paused otherwise |
   | Variable | `GCP_REGION`, `VPC_NETWORK`, `VPC_SUBNET`, `CLOUD_RUN_MIN_INSTANCES`, `CLOUD_RUN_MAX_INSTANCES`, `CLOUD_RUN_CONCURRENCY` | deployment settings, see the workflow |

   **App settings read from variables.** Each name is the same as the environment variable in
   `application.yaml`. For each, `NAME_STAGING` / `NAME_PRODUCTION` wins over `NAME`; a name with
   no variable keeps the app default. `APP_FORWARDED_PREFIX` defaults to `/local` (production) and
   `/localstaging` (staging).

   `APP_FORWARDED_PREFIX`, `SCRAPER0_BASE_URL` (scraper0 v2 API for event sources and BBMP; empty =
   both off), `SCRAPER0_READ_TIMEOUT_S`, `SCRAPER0_FRESHNESS_HOURS`, `EVENTS_SCRAPE_CRON`,
   `PORTALISSUE_ENABLED`, `PORTALISSUE_CRON`, `GOOGLE_STORAGE_BUCKET_NAME`, `GOOGLE_OAUTH_CLIENT_ID`,
   `GOOGLE_OAUTH_REDIRECT_URI`, `APPLE_BUNDLE_ID`, `GEONAMES_USERNAME`,
   `AUTH_ACCESS_TOKEN_EXPIRY_SECONDS`, `AUTH_REFRESH_TOKEN_EXPIRY_SECONDS`, `AUTH_SESSION_CLEANUP_CRON`,
   `ACCOUNT_DELETION_ADMIN_EMAIL`, `ACCOUNT_DELETION_FROM_EMAIL`, `SPRING_MAIL_HOST`, `SPRING_MAIL_PORT`,
   `SPRING_MAIL_USERNAME`, `SPRING_MAIL_SMTP_AUTH`, `SPRING_MAIL_SMTP_STARTTLS_ENABLE`,
   `SPRING_MAIL_SMTP_FROM`, `SPRING_MAIL_SMTP_LOCALHOST`, `FEED_MODERATION_ENABLED`,
   `FEED_MODERATION_SWEEPER_DELAY_MS`,
   `FEED_SCRAPE_TIMEOUT_MS`, `FEED_SCRAPE_MAX_BODY_BYTES`, `FEED_SCRAPE_MAX_IMAGE_BYTES`,
   `FEED_AUTO_ISSUE_REF_ENABLED`, `FEED_NOTIFICATION_ENABLED`, `BULLETIN_ENABLED`,
   `BULLETIN_NOTIFICATION_ENABLED`, `BULLETIN_WEATHER_CRON`, `BULLETIN_WEATHER_PROVIDER`,
   `BULLETIN_OPEN_METEO_URL`, `BULLETIN_AI_REQUESTS_PER_MINUTE`,
   `FLYWAY_BASELINE_VERSION`, `FEED_MODERATION_SWEEP_CRON`.

   Push notifications are **off** unless `NOTIFICATIONS_ENABLED=true` is set (master switch for
   chat, issue, bulletin and ops broadcast pushes; `application.yaml` defaults it to `false`).

   Note `AUTH_ACCESS_TOKEN_EXPIRY_SECONDS` / `AUTH_REFRESH_TOKEN_EXPIRY_SECONDS` default to 10 and 30
   seconds in `application.yaml`. Set real values here or every user is logged out almost at once.

   To gate production behind an approval, move the two variables into a
   `deploy-production` environment with required reviewers and add
   `environment:` to the deploy job.

## Operations

```bash
# Health
curl https://<service-url>/actuator/health

# Logs
gcloud run services logs tail hashtaglocal-backend --region us-central1
gcloud run services logs read hashtaglocal-backend-staging --region us-central1 --limit 200

# Rollback
gcloud run revisions list --service hashtaglocal-backend --region us-central1
gcloud run services update-traffic hashtaglocal-backend --region us-central1 \
  --to-revisions <revision-name>=100
```

**Deploy fails**

| Step | Usual cause |
|---|---|
| test | A real test failure, run `./gradlew test` locally |
| Build and push image | Artifact Registry repo missing |
| Write service environment | Names the required repository variables that are missing |
| Deploy to Cloud Run | `run.admin` / *act as* missing, or the runtime service account is missing |
| Smoke test | Revision starts but `/actuator/health` is not 200: usually the database is not reachable from Cloud Run, a bad DB secret, or a failed migration. The step prints the health body; the revision's logs show the stack trace |

**Run the image locally**
```bash
docker build -t hashtaglocal-backend .
docker run --rm -p 8080:8080   -e SPRING_DATASOURCE_URL=jdbc:postgresql://host.docker.internal:5432/hashtaglocal   -e SPRING_DATASOURCE_USERNAME=postgres -e SPRING_DATASOURCE_PASSWORD=...   -e LOGGING_FILE_NAME=   -v "$HOME/.config/gcloud:/home/app/.config/gcloud:ro"   -e GCS_SIGNING_SERVICE_ACCOUNT=hashtaglocal-backend-run@ai-agent-boilerplate0.iam.gserviceaccount.com   hashtaglocal-backend
curl localhost:8080/actuator/health
```
