#!/bin/sh
# The Gradle user home a checkout builds under (S4.20 T7; contracts.md §2.2 "For S4.20", Amendment 89): a linked worktree —
# a stage's — has one of its own, `<worktree>/.gradle/home`, so that its builds, its daemons and their locks are its own; any
# other checkout, the main one and CI's, has Gradle's default, `~/.gradle`. The build cache is not in it: settings.gradle.kts
# keeps one for the office. `just` exports what this prints as GRADLE_USER_HOME, unless the caller has set one.
dir=$(git rev-parse --path-format=absolute --git-dir 2>/dev/null)
common=$(git rev-parse --path-format=absolute --git-common-dir 2>/dev/null)
if [ -n "$dir" ] && [ "$dir" != "$common" ]; then
    echo "$(git rev-parse --show-toplevel)/.gradle/home"
else
    echo "$HOME/.gradle"
fi
