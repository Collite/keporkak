# The template of `just as` for a repository under test (contracts.md §12, Amendment 110; office/README.md, "kp-cred and
# just as"). Copy the recipe below into the repository's justfile as it is: `just` there must find `kp-cred` on its PATH —
# a QA seat's has Keporkak's tools/ — and the repository declares its identities in the file its profile names with the
# key `identities`. Keporkak's own justfile holds the same recipe; a spec keeps the two one text.

# `just as <identity> <recipe…>` — a recipe run as a declared identity (contracts.md §12, Amendment 110; SE-14): it calls
# `kp-cred run <identity>@$KP_LIVE_TARGET -- just <recipe…>`, which mints the identity's token and hands it to the recipe
# as TTR_BEARER, and filters it from what the recipe prints. A QA seat's alone: without KP_LIVE_TARGET it refuses.
[positional-arguments]
as identity +recipe:
    #!/usr/bin/env sh
    set -eu
    if [ -z "${KP_LIVE_TARGET:-}" ]; then
        echo "just as: refused — no KP_LIVE_TARGET: only a QA seat, given the office's live target, runs a recipe as an identity" >&2
        exit 2
    fi
    identity="$1"
    shift
    exec kp-cred run "$identity@$KP_LIVE_TARGET" -- just "$@"
