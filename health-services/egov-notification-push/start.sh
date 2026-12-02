#!/bin/sh
set -eu

# JAVA_OPTS contains whitespace-separated JVM options.
exec java ${JAVA_OPTS:--Xmx256m -Xms256m} -jar /opt/egov/application.jar "$@"
