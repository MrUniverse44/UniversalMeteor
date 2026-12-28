#!/bin/bash
# Opt-in aliases for the v4 snapshot only; local staging repo only.
set -euo pipefail
if [[ $# != 1 || ! -d "$1" ]]; then echo "Usage: $0 EXISTING_LOCAL_STAGE_DIRECTORY" >&2; exit 2; fi
stage="$(cd "$1" && pwd)"
root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"
# Use the project wrapper by default; CI or a dedicated test environment may
# supply an equivalent Maven executable (e.g. a pinned JDK/cache wrapper).
if [[ -n "${METEOR_MAVEN:-}" ]]; then
  maven=("$METEOR_MAVEN")
else
  maven=(bash "$root/mvnw")
fi
for alias in implements color-api utilities; do
  p="$root/compatibility/meteor-v3-compat/relocations/$alias.pom"
  "${maven[@]}" -B -ntp org.apache.maven.plugins:maven-deploy-plugin:3.1.4:deploy-file \
    "-Dfile=$p" "-DpomFile=$p" -Dpackaging=pom -DgeneratePom=false \
    -DrepositoryId=meteor-local-aliases "-Durl=file://$stage" -Dmaven.deploy.skip=false -N
done
