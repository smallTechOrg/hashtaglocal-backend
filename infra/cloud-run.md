# Cloud Run Deployment - Hashtag Local Backend

Replaces the manual VM deploy in [deployment.md](deployment.md). GitHub Actions builds a container,
deploys a Cloud Run revision with no traffic, smoke-tests it, then promotes it.

**Two workflows, two environments.**

| Workflow | Deploys to | Runs automatically | Run by hand |
|---|---|---|---|
| `deploy-staging` | `hashtaglocal-backend-staging` (`api-staging.smalltech.in/local`) | every push to `staging` | from **any** branch: *Actions → deploy-staging → Run workflow*, pick the branch |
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

## Flow (`.github/workflows/deploy.yml`)

1. **test** - `./gradlew test` against a throwaway PostGIS database. A red test stops the deploy.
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
| `event-ingestion` | `/jobs/event-ingestion` | `EVENTS_SCRAPE_CRON` | `0 */5 * * * *` | cron is `-` |
| `bulletin-weather` | `/jobs/bulletin-weather` | `BULLETIN_WEATHER_CRON` | `0 0 8 * * *` | `BULLETIN_ENABLED=false` |
| `portal-issue-tracking` | `/jobs/portal-issue-tracking` | `PORTALISSUE_CRON` | `0 0 1 * * *` | `PORTALISSUE_ENABLED=false` |
| `session-cleanup` | `/jobs/session-cleanup` | `AUTH_SESSION_CLEANUP_CRON` | `0 0 3 * * *` | cron is `-` |
| `feed-moderation-sweep` | `/jobs/feed-moderation-sweep` | `FEED_MODERATION_SWEEP_CRON` | `0 * * * * *` | cron is `-` |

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

Run one now, without waiting for its cron:

```bash
gcloud scheduler jobs run hashtaglocal-backend-staging-session-cleanup --location us-central1
```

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
  The two key files are stored as JSON text in `GCS_KEY_JSON` and `FIREBASE_KEY_JSON`; the
  container's `docker-entrypoint.sh` writes them to `/tmp/keys/` at start. Nothing is baked into the image.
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
   This is a deliberate choice: every app setting and credential is a variable, none is in Secret Manager.
   Variables are plaintext to anyone with access to the repository and to the Cloud Run service, so keep
   both restricted. The workflow masks the sensitive ones in its logs and never prints values.

   Required, per environment (`NAME_STAGING` for `staging`, `NAME_PRODUCTION` for `main`; a plain `NAME`
   is used by both). The deploy fails and names the missing ones:

   | Variable | Value |
   |---|---|
   | `SPRING_DATASOURCE_URL_<ENV>` | full JDBC URL, e.g. `jdbc:postgresql://10.110.112.7:5432/hashtaglocal` |
   | `SPRING_DATASOURCE_USERNAME_<ENV>` | database user |
   | `SPRING_DATASOURCE_PASSWORD_<ENV>` | the raw password, not URL-encoded |
   | `GCS_KEY_JSON` | the whole contents of `gcs-key.json` |

   Optional credentials (the app default is empty or off): `FIREBASE_KEY_JSON` (the whole `firebase-key.json`;
   without it push notifications are off), `GOOGLE_MAPS_API_KEY`,
   `SPRING_MAIL_PASSWORD`, `GOOGLE_OAUTH_CLIENT_SECRET`, `PORTALISSUE_AUTH_USERNAME`, `PORTALISSUE_AUTH_PASSWORD`.
   All AI (quizzes, bulletin texts, feed moderation) uses the provider saved in the Ops Dashboard.
   `AI_CONFIG_ENCRYPTION_KEY` (`openssl rand -base64 32`, a different value per environment) encrypts the
   AI key saved from the Ops Dashboard; without it the dashboard cannot save a key and the AI falls back
   to the deprecated `QUIZ_*` chain. With neither, feed posts go to human review instead of auto-publishing. Changing it makes a saved key unreadable: re-enter the key in the dashboard.

   Everything else is listed under *GitHub settings* below.

2. **GCP** (one time, as project Owner). Already done for `ai-agent-boilerplate0`:
   - Enable the Cloud Run, Artifact Registry, Cloud Scheduler and IAM Credentials APIs.
   - Create the Artifact Registry repository `hashtaglocal-backend`.
   - Create the service accounts `hashtaglocal-backend-run@` (runtime) and `hashtaglocal-scheduler@`
     (Cloud Scheduler invoker), with no roles.
   - Give the shared `github-deployer@` the roles `run.admin`, `artifactregistry.writer`,
     `cloudscheduler.admin` and `compute.networkUser`, and *act as* on the two accounts above.
   - Add a Workload Identity provider `hashtaglocal-github` to the `github` pool, limited to this
     repository and the branches `main` and `staging`, and let that repository impersonate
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

   `APP_SELF_BASE_URL`, `APP_FORWARDED_PREFIX`, `EVENTS_SCRAPE_URL`, `EVENTS_SCRAPE_CRON`,
   `PORTALISSUE_ENABLED`, `PORTALISSUE_CRON`, `PORTALISSUE_SCRAPE_URL`, `PORTALISSUE_REPORT_SCRAPE_URL`
   (defaults to `PORTALISSUE_SCRAPE_URL`), `PORTALISSUE_REPORT_CONNECT_TIMEOUT_SECONDS`,
   `PORTALISSUE_REPORT_READ_TIMEOUT_SECONDS`, `GOOGLE_STORAGE_BUCKET_NAME`, `GOOGLE_OAUTH_CLIENT_ID`,
   `GOOGLE_OAUTH_REDIRECT_URI`, `APPLE_BUNDLE_ID`, `GEONAMES_USERNAME`,
   `AUTH_ACCESS_TOKEN_EXPIRY_SECONDS`, `AUTH_REFRESH_TOKEN_EXPIRY_SECONDS`, `AUTH_SESSION_CLEANUP_CRON`,
   `ACCOUNT_DELETION_ADMIN_EMAIL`, `ACCOUNT_DELETION_FROM_EMAIL`, `SPRING_MAIL_HOST`, `SPRING_MAIL_PORT`,
   `SPRING_MAIL_USERNAME`, `SPRING_MAIL_SMTP_AUTH`, `SPRING_MAIL_SMTP_STARTTLS_ENABLE`,
   `SPRING_MAIL_SMTP_FROM`, `SPRING_MAIL_SMTP_LOCALHOST`, `FEED_MODERATION_ENABLED`,
   `FEED_MODERATION_MAX_AI_CALLS_PER_DAY` (0 or unset = no cap),
   `FEED_MODERATION_SWEEPER_DELAY_MS`,
   `FEED_SCRAPE_TIMEOUT_MS`, `FEED_SCRAPE_MAX_BODY_BYTES`, `FEED_SCRAPE_MAX_IMAGE_BYTES`,
   `FEED_AUTO_ISSUE_REF_ENABLED`, `FEED_NOTIFICATION_ENABLED`, `BULLETIN_ENABLED`,
   `BULLETIN_NOTIFICATION_ENABLED`, `BULLETIN_WEATHER_CRON`, `BULLETIN_WEATHER_PROVIDER`,
   `BULLETIN_OPEN_METEO_URL`, `AI_REQUESTS_PER_MINUTE` (old name
   `GROQ_REQUESTS_PER_MINUTE`, still read),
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
docker run --rm -p 8080:8080   -e SPRING_DATASOURCE_URL=jdbc:postgresql://host.docker.internal:5432/hashtaglocal   -e SPRING_DATASOURCE_USERNAME=postgres -e SPRING_DATASOURCE_PASSWORD=...   -e LOGGING_FILE_NAME=   -e GOOGLE_APPLICATION_CREDENTIALS=/tmp/keys/gcs-key.json   -e GCS_KEY_JSON="$(cat gcs-key.json)"   hashtaglocal-backend
curl localhost:8080/actuator/health
```
