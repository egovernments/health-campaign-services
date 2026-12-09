#!/bin/sh

# Single-schema envs (URL already picks the schema, or no SCHEMA_NAME): run once, as before
case "$DB_URL" in *currentSchema=*) SCHEMA_NAME="" ;; esac
if [ -z "$SCHEMA_NAME" ]; then
    flyway -url="$DB_URL" -table="$SCHEMA_TABLE" -user="$FLYWAY_USER" -password="$FLYWAY_PASSWORD" -locations="$FLYWAY_LOCATIONS" -baselineOnMigrate=true -outOfOrder=true migrate
    exit $?
fi

# Central instance: migrate each state schema, stop on the first failure
case "$DB_URL" in *\?*) sep="&" ;; *) sep="?" ;; esac
for schemaname in $(echo "$SCHEMA_NAME" | tr ',' ' ')
do
    flyway -url="${DB_URL}${sep}currentSchema=${schemaname}" -table="$SCHEMA_TABLE" -user="$FLYWAY_USER" -password="$FLYWAY_PASSWORD" -locations="$FLYWAY_LOCATIONS" -baselineOnMigrate=true -outOfOrder=true migrate || exit 1
done
