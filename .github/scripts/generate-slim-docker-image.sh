#!/usr/bin/env bash
set -eu

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
WORKDIR="$ROOT/out/docker-slim-workdir"

mkdir -p "$WORKDIR"
if [ $# -ge 1 ]; then
  # Use an already built (gzipped) launcher, like the one the CI uploads, rather than building it again
  gunzip -c "$1" > "$WORKDIR/scala-cli"
  chmod +x "$WORKDIR/scala-cli"
else
  ./mill -i copyTo --task 'cli[]'.nativeImageMostlyStatic --dest "$WORKDIR/scala-cli" 1>&2
fi

cd "$WORKDIR"
docker build -t scala-cli-slim -f "$ROOT/.github/scripts/docker/ScalaCliSlimDockerFile" .
