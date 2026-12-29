#!/bin/sh
# Runs every test, including the ones that need ClickHouse and Postgres. Needs only Docker.
set -e
cd "$(dirname "$0")/../../.."
trap 'docker compose -f src/test/docker/compose.yml down' EXIT
docker compose -f src/test/docker/compose.yml up -d --wait
mkdir -p "${M2_DIR:-$HOME/.m2/repository}"
docker run --rm --network host -u "$(id -u):$(id -g)" -e HOME=/tmp -e MAVEN_CONFIG= \
  -v "$PWD:/app" -v "${M2_DIR:-$HOME/.m2/repository}:/m2" -w /app \
  -e TEST_CLICKHOUSE_URL=http://localhost:58123 -e TEST_POSTGRES_URL=jdbc:postgresql://localhost:55432/postgres \
  maven:3.9-eclipse-temurin-25 mvn -B -Dmaven.repo.local=/m2 test "$@"
