#!/usr/bin/env bash
# Executes: mvn verify  (unit tests via surefire, integration tests *IT via failsafe)
source "$(dirname "$0")/common.sh"
"$MVN" -B verify
