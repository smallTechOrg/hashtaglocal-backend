#!/bin/sh
# Writes the legacy service-account key files from the environment, then starts the app.
# If GCS_KEY_JSON / FIREBASE_KEY_JSON are set (GitHub Environment secrets, passed by
# .github/workflows/_deploy.yml), they are written to the paths the app reads
# (GOOGLE_APPLICATION_CREDENTIALS / FIREBASE_CREDENTIALS_PATH). Without them the app
# uses the Cloud Run runtime account (Application Default Credentials), no key.
set -eu

KEY_DIR=/tmp/keys
mkdir -p "$KEY_DIR"
chmod 700 "$KEY_DIR"

if [ -n "${GCS_KEY_JSON:-}" ]; then
  printf '%s' "$GCS_KEY_JSON" > "$KEY_DIR/gcs-key.json"
  chmod 600 "$KEY_DIR/gcs-key.json"
fi
if [ -n "${FIREBASE_KEY_JSON:-}" ]; then
  printf '%s' "$FIREBASE_KEY_JSON" > "$KEY_DIR/firebase-key.json"
  chmod 600 "$KEY_DIR/firebase-key.json"
fi

# The raw key text is no longer needed in the app's environment.
unset GCS_KEY_JSON FIREBASE_KEY_JSON

# A GOOGLE_APPLICATION_CREDENTIALS pointing at a missing file would make Application
# Default Credentials fail instead of using the runtime account.
if [ -n "${GOOGLE_APPLICATION_CREDENTIALS:-}" ] && [ ! -f "$GOOGLE_APPLICATION_CREDENTIALS" ]; then
  echo "GOOGLE_APPLICATION_CREDENTIALS file not found; using Application Default Credentials" >&2
  unset GOOGLE_APPLICATION_CREDENTIALS
fi

exec java -XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError -jar /app/app.jar
