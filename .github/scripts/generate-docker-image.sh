#!/usr/bin/env bash
set -eu

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
WORKDIR="$ROOT/out/docker-workdir"

mkdir -p "$WORKDIR"
if [ $# -ge 1 ]; then
  # Use an already built (gzipped) launcher, like the one the CI uploads, rather than building it again
  gunzip -c "$1" > "$WORKDIR/scala-cli"
  chmod +x "$WORKDIR/scala-cli"
else
  ./mill -i copyTo --task 'cli[]'.nativeImageStatic --dest "$WORKDIR/scala-cli" 1>&2
fi

# The image build runs Scala CLI, which downloads from Maven Central. Forward CI to it, which the
# build steps don't inherit otherwise: on CI, coursier waits out the rate limits of Maven Central
# (its local defaults give up on a Retry-After of more than 5 seconds), and Scala CLI marks its
# User-Agent with "ci".
BUILD_ARGS=()
if [ -n "${CI:-}" ]; then
  BUILD_ARGS+=(--build-arg "CI=$CI")
fi

cd "$WORKDIR"
docker build ${BUILD_ARGS[@]+"${BUILD_ARGS[@]}"} -t scala-cli -f "$ROOT/.github/scripts/docker/ScalaCliDockerFile" .
