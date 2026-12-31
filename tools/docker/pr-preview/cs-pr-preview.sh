#!/bin/bash
# Licensed to the Apache Software Foundation (ASF) under one
# or more contributor license agreements.  See the NOTICE file
# distributed with this work for additional information
# regarding copyright ownership.  The ASF licenses this file
# to you under the Apache License, Version 2.0 (the
# "License"); you may not use this file except in compliance
# with the License.  You may obtain a copy of the License at
#
#   http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing,
# software distributed under the License is distributed on an
# "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
# KIND, either express or implied.  See the License for the
# specific language governing permissions and limitations
# under the License.
#
# Fetch a PR's Simulator CI build and run it in the pr-preview runner container.
# Requires: gh (logged in), docker with compose, curl, unzip, tar.
# Runs from a checkout, or without one:
#   curl -fsSL https://raw.githubusercontent.com/apache/cloudstack/main/tools/docker/pr-preview/cs-pr-preview.sh | bash -s -- up <pr>

set -euo pipefail

REPO=${REPO:-apache/cloudstack}
WORKFLOW=${WORKFLOW:-ci.yml}
ARTIFACT=${ARTIFACT:-build-artifacts}
RUNTIME_ARTIFACT=${RUNTIME_ARTIFACT:-build-runtime}
CACHE=${CS_PREVIEW_HOME:-$HOME/.cache/cs-pr-preview}
TOOL_REPO=${TOOL_REPO:-$REPO}
TOOL_PATH=tools/docker/pr-preview
DEFAULT_RUNNER_IMAGE=ghcr.io/shwstppr/cloudstack-pr-preview-runner:main

# From a checkout the runner files sit next to the script. Piped from curl, or installed on its
# own, they are fetched from the PR's base branch (reviewed code), never from the PR itself.
SELF=${BASH_SOURCE[0]:-}
if [ -n "$SELF" ] && [ -f "$SELF" ] && [ -f "$(dirname "$SELF")/docker-compose.yml" ]; then
    HERE=$(cd "$(dirname "$SELF")" && pwd); STANDALONE=false
else
    HERE=""; STANDALONE=true
    RUNNER_IMAGE=${RUNNER_IMAGE-$DEFAULT_RUNNER_IMAGE}
fi
if [ -n "$SELF" ] && [ -f "$SELF" ]; then
    if [ "$(command -v "$(basename "$SELF")" 2>/dev/null)" = "$SELF" ]; then CMD=$(basename "$SELF"); else CMD=$SELF; fi
else
    CMD="curl -fsSL https://raw.githubusercontent.com/$TOOL_REPO/${RUNNER_REF:-main}/$TOOL_PATH/cs-pr-preview.sh | bash -s --"
fi

usage() {
    cat <<EOF
Usage: $CMD <command> [args]
  up <pr-number> [--run <run-id>] [--zone <cfg>] [--no-ui] [--fetch-only]
                                                   fetch the PR build and start it
  down <pr-number>                                 stop and remove the PR container
  logs <pr-number>                                 follow the container log
  clean [<pr-number>|--all]                        delete cached PR builds (one PR, all PRs, or
                                                   --all: also the shared npm/node_modules caches)
  install                                          install as ~/.local/bin/cs-pr-preview (INSTALL_DIR)
--zone: simulator config deployed after start (default: advdualzone, two advanced zones)
  advanced | advancedsg | basic | advdualzone | dualsim  (setup/dev/<name>.cfg at the PR commit)
  <path-to-file.cfg>                                     your own Marvin zone config
  none                                                   start without a zone
--no-ui: skip building the PR's UI (API only)
Env: HTTP_PORT, API_PORT (default: first free from 8080 / 8096), BIND (127.0.0.1),
     DL_JOBS (8), KEEP_ARTIFACT (false), CS_PREVIEW_HOME ($CACHE)
     RUNTIME_ARTIFACT (build-runtime, preferred), ARTIFACT (build-artifacts, fallback for older runs)
     UI_FROM (auto|artifact|build), UI_NODE (16), UI_BUILD_MEM_MB (8192), UI_BUILD_CPUS, KEEP_UI_SRC (false)
     RUNNER_IMAGE (from a checkout unset: build locally; otherwise $DEFAULT_RUNNER_IMAGE)
     RUNNER_REF (without a checkout: branch/sha for the runner files, default the PR's base branch),
     TOOL_REPO ($TOOL_REPO)
EOF
    exit 1
}

# Step timings, printed at the end of `up`.
T0=$SECONDS; T_LAST=$SECONDS; TIMINGS=()
fmt_time() { printf '%dm%02ds' $(($1 / 60)) $(($1 % 60)); }
mark() { TIMINGS+=("$(printf '%-24s %s' "$1" "$(fmt_time $((SECONDS - T_LAST)))")"); T_LAST=$SECONDS; }
print_timings() {
    echo "==> Time taken"
    [ ${#TIMINGS[@]} -eq 0 ] || printf '  %s\n' "${TIMINGS[@]}"
    printf '  %-24s %s\n' total "$(fmt_time $((SECONDS - T0)))"
}

need() { command -v "$1" >/dev/null || { echo "Missing required tool: $1"; exit 1; }; }

# BSD (macOS) and GNU (Linux) stat take the "size in bytes" flag differently.
# On GNU, -f is a no-arg flag, so a failed `-f %z` also writes a bogus filesystem-info block
# to stdout (not just stderr) -- capture it and only use it once we know it actually succeeded.
filesize() {
    local out
    out=$(stat -f %z "$1" 2>/dev/null) && { printf '%s\n' "$out"; return 0; }
    stat -c %s "$1" 2>/dev/null
}

# Portable stand-in for `du -sb`, which BSD du doesn't support.
dir_bytes() {
    local f total=0
    for f in "$1"/*; do
        [ -f "$f" ] || continue
        total=$((total + $(filesize "$f" 2>/dev/null || echo 0)))
    done
    echo "$total"
}

# Artifact storage throttles each connection (~200 KB/s seen), so fetch ranged chunks in parallel.
# Each attempt gets a fresh signed URL (valid ~10 min); finished chunks are kept, so reruns resume.
signed_url() {
    # Don't follow the redirect: we want the signed blob URL, not the body.
    curl -sS -o /dev/null -w '%{redirect_url}' -H "Authorization: Bearer $GH_TOKEN_DL" \
         "https://api.github.com/repos/$REPO/actions/artifacts/$1/zip"
}

fetch_chunk() {
    local aid=$1 i=$2 parts=$3 total=$4 csize=$5 start end len have url
    start=$((i * csize)); end=$((start + csize - 1)); [ $end -lt $total ] || end=$((total - 1))
    len=$((end - start + 1))
    for attempt in $(seq 1 10); do
        have=$(filesize "$parts/$i" 2>/dev/null || echo 0)
        [ "$have" -ne "$len" ] || return 0
        # Oversized means corrupt (e.g. two writers); start the chunk again.
        [ "$have" -lt "$len" ] || { rm -f "$parts/$i"; have=0; }
        url=$(signed_url "$aid")
        [ -n "$url" ] || { sleep 5; continue; }
        curl -sf -r "$((start + have))-$end" --speed-limit 10240 --speed-time 30 "$url" >> "$parts/$i" || sleep 2
    done
    [ "$(filesize "$parts/$i" 2>/dev/null || echo 0)" -eq "$len" ]
}

download_artifact() {
    local aid=$1 out=$2 meta total digest csize=$((32 * 1024 * 1024)) jobs=${DL_JOBS:-8}
    meta=$(gh api "repos/$REPO/actions/artifacts/$aid" --jq '"\(.size_in_bytes) \(.digest // "")"')
    read -r total digest <<<"$meta"
    local n=$(( (total + csize - 1) / csize )) parts="$out.parts" lock="$out.lock"
    mkdir -p "$parts"

    # One downloader per folder: a second writer would corrupt chunks.
    if ! mkdir "$lock" 2>/dev/null; then
        local owner; owner=$(cat "$lock/pid" 2>/dev/null || true)
        if [ -n "$owner" ] && kill -0 "$owner" 2>/dev/null; then
            echo "  another download (pid $owner) is using $parts"; return 1
        fi
        echo "  taking over stale lock from pid ${owner:-unknown}"
    fi
    echo $$ > "$lock/pid"

    export GH_TOKEN_DL REPO; GH_TOKEN_DL=$(gh auth token)
    export -f signed_url fetch_chunk filesize

    echo "  $((total / 1024 / 1024)) MB in $n chunks, $jobs parallel connections"
    ( while sleep 5; do
          printf '  %d / %d MB\r' $(( $(dir_bytes "$parts") / 1024 / 1024 )) $((total / 1024 / 1024))
      done ) &
    local progress=$! t0=$SECONDS rc=0 workers wpgid
    # Own process group, so stopping this script also stops every chunk worker and curl.
    # `setsid` isn't available on macOS; `set -m` makes bash put the backgrounded pipeline in its
    # own process group on both platforms, but (unlike setsid) its PGID isn't always $!, so look it up.
    set -m
    seq 0 $((n - 1)) | xargs -P "$jobs" -I{} bash -c "fetch_chunk $aid {} '$parts' $total $csize" &
    workers=$!
    set +m
    wpgid=$(ps -o pgid= -p "$workers" 2>/dev/null | tr -d ' ') || wpgid=""
    trap 'kill -- -'"${wpgid:-$workers}"' '"$progress"' 2>/dev/null; rm -rf "'"$lock"'"; exit 130' INT TERM
    wait "$workers" || rc=1
    trap - INT TERM
    kill "$progress" 2>/dev/null; wait "$progress" 2>/dev/null
    rm -rf "$lock"
    [ $rc -eq 0 ] || { echo "  some chunks failed; rerun to resume"; return 1; }

    for i in $(seq 0 $((n - 1))); do cat "$parts/$i"; done > "$out.tmp"
    [ "$(filesize "$out.tmp")" -eq "$total" ] || { echo "  size mismatch"; rm -f "$out.tmp"; return 1; }
    if [ -n "$digest" ]; then
        # Chunks are kept on mismatch so they can be inspected; clean removes them.
        [ "sha256:$(sha256sum "$out.tmp" | cut -d' ' -f1)" = "$digest" ] \
            || { echo "  checksum mismatch; chunks kept in $parts"; rm -f "$out.tmp"; return 1; }
        echo "  checksum ok"
    fi
    mv "$out.tmp" "$out"
    rm -rf "$parts"
    echo "  downloaded in $((SECONDS - t0))s"
}

port_free() { ! (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null; }

# First free port at or above $1, skipping $2 (so the two ports never collide).
pick_port() {
    local p=$1
    while ! port_free "$p" || [ "$p" = "${2:-}" ]; do p=$((p + 1)); done
    echo "$p"
}

# Small downloads sometimes stall, so give up early and try again.
small_get() { curl -fsSL --connect-timeout 10 --max-time 30 --retry 5 --retry-connrefused "$@"; }

# GNU tar needs --wildcards to match patterns when extracting; bsdtar (macOS) always does and rejects it.
tar_wildcards() { ! tar --version 2>/dev/null | grep GNU >/dev/null || echo --wildcards; }

# Small source files that the CI artifact does not carry; raw.githubusercontent.com needs no login.
fetch_source() {
    local sha=$1 f=$2 dir=$3
    mkdir -p "$dir/$(dirname "$f")"
    small_get "https://raw.githubusercontent.com/$REPO/$sha/$f" -o "$dir/$f"
}

# UI for the PR, always delivered as <dir>/ui/dist. Two interchangeable sources:
#   artifact: a "ui-dist" artifact uploaded by ui.yml (drop-in once CI publishes it)
#   build:    build ui/ at the commit in a throwaway node container
# The ui.yml run is looked up by the PR head; a local build uses the source commit.
get_ui() {
    local sha=$1 src_sha=$2 dir=$3
    case ${UI_FROM:-auto} in
        auto)     fetch_ui_artifact "$sha" "$dir" || build_ui "$src_sha" "$dir" ;;
        artifact) fetch_ui_artifact "$sha" "$dir" ;;
        build)    build_ui "$src_sha" "$dir" ;;
        *) echo "Unknown UI_FROM '$UI_FROM' (auto|artifact|build)"; return 1 ;;
    esac
}

fetch_ui_artifact() {
    local sha=$1 dir=$2 name=${UI_ARTIFACT:-ui-dist} run aid
    run=$(gh api "repos/$REPO/actions/workflows/${UI_WORKFLOW:-ui.yml}/runs?head_sha=$sha&per_page=10" \
          --jq '.workflow_runs | sort_by(.created_at) | reverse | .[0].id // empty')
    [ -n "$run" ] && aid=$(gh api "repos/$REPO/actions/runs/$run/artifacts" \
          --jq ".artifacts[] | select(.name==\"$name\" and .expired==false) | .id" | head -1)
    if [ -z "${aid:-}" ]; then
        echo "  no '$name' artifact from ${UI_WORKFLOW:-ui.yml} for this commit"
        return 1
    fi
    echo "==> Downloading UI artifact $aid from run $run"
    download_artifact "$aid" "$dir/ui-dist.zip" || return 1
    rm -rf "$dir/ui/dist" && mkdir -p "$dir/ui/dist"
    unzip -q -o "$dir/ui-dist.zip" -d "$dir/ui/dist"
    [ "${KEEP_ARTIFACT:-false}" = "true" ] || rm -f "$dir/ui-dist.zip"
    [ -f "$dir/ui/dist/index.html" ] || { echo "  UI artifact has no index.html"; return 1; }
}

# Same steps as ui.yml (npm install + build). node_modules is shared between PRs with the same
# package-lock.json, but not webpack's cache in node_modules/.cache: it compares file times, and
# GitHub gives all files of a commit the same time, so PRs could get each other's files.
build_ui() {
    local sha=$1 dir=$2 src="$dir/ui-src" node=${UI_NODE:-16} lockhash nm t0=$SECONDS
    rm -rf "$src" && mkdir -p "$src"
    echo "==> Fetching ui/ source at $sha"
    # shellcheck disable=SC2046
    curl -fsSL --connect-timeout 10 --speed-limit 1024 --speed-time 30 "https://codeload.github.com/$REPO/tar.gz/$sha" \
        | tar -xz -C "$src" --strip-components=1 $(tar_wildcards) '*/ui/*' || return 1
    lockhash=$(sha256sum "$src/ui/package-lock.json" | cut -c1-12)
    nm="$CACHE/ui-cache/node$node-$lockhash"
    # Pre-create the mount point so docker doesn't create it as root.
    mkdir -p "$nm" "$CACHE/npm-cache" "$src/ui/node_modules"
    local install='npm install --no-audit --no-fund --loglevel=error && touch node_modules/.cs-installed'
    [ -f "$nm/.cs-installed" ] && install=true && echo "  reusing node_modules for lock $lockhash"
    echo "==> Building UI in node:$node (${UI_BUILD_CPUS:-all} CPUs, ${UI_BUILD_MEM_MB:-8192} MB heap)"
    docker run --rm --user "$(id -u):$(id -g)" ${UI_BUILD_CPUS:+--cpus "$UI_BUILD_CPUS"} \
        -e HOME=/tmp -e npm_config_cache=/npm-cache \
        -e NODE_OPTIONS="--max-old-space-size=${UI_BUILD_MEM_MB:-8192}" \
        -v "$src/ui:/ui" -v "$nm:/ui/node_modules" -v "$CACHE/npm-cache:/npm-cache" \
        -w /ui "node:$node" sh -c "$install && rm -rf node_modules/.cache && npm run build" || return 1
    rm -rf "$dir/ui/dist" && mkdir -p "$dir/ui" && mv "$src/ui/dist" "$dir/ui/dist"
    [ "${KEEP_UI_SRC:-false}" = "true" ] || rm -rf "$src"
    echo "  UI built in $((SECONDS - t0))s: $(du -sh "$dir/ui/dist" | cut -f1)"
}

# Runner files (compose file, Dockerfile, entrypoint) for a standalone script, at a branch or sha.
fetch_runner() {
    local ref=$1 dir f
    dir="$CACHE/runner/$(tr '/' '_' <<<"$TOOL_REPO@$ref")"
    mkdir -p "$dir"
    for f in docker-compose.yml Dockerfile entrypoint.sh; do
        small_get "https://raw.githubusercontent.com/$TOOL_REPO/$ref/$TOOL_PATH/$f" -o "$dir/$f.tmp" || {
            echo "Could not fetch $TOOL_PATH/$f from $TOOL_REPO at '$ref'." >&2
            echo "Set RUNNER_REF (and TOOL_REPO) to a branch that has it, e.g. TOOL_REPO=<owner>/cloudstack RUNNER_REF=<branch>." >&2
            rm -f "$dir/$f.tmp"; return 1; }
        mv "$dir/$f.tmp" "$dir/$f"
    done
    chmod +x "$dir/entrypoint.sh"
    echo "$dir"
}

cmd_install() {
    local dest=${INSTALL_DIR:-$HOME/.local/bin}
    mkdir -p "$dest"
    if [ -n "$SELF" ] && [ -f "$SELF" ]; then
        cp "$SELF" "$dest/cs-pr-preview"
    else
        small_get "https://raw.githubusercontent.com/$TOOL_REPO/${RUNNER_REF:-main}/$TOOL_PATH/cs-pr-preview.sh" \
            -o "$dest/cs-pr-preview"
    fi
    chmod +x "$dest/cs-pr-preview"
    echo "Installed $dest/cs-pr-preview"
    case ":$PATH:" in *":$dest:"*) ;; *) echo "  $dest is not in PATH; add it to run 'cs-pr-preview'" ;; esac
}

cmd_up() {
    local pr=$1; shift
    local run_id="" fetch_only=false zone=advdualzone ui=true
    while [ $# -gt 0 ]; do
        case $1 in
            --run) run_id=$2; shift 2 ;;
            --zone) zone=$2; shift 2 ;;
            --fetch-only) fetch_only=true; shift ;;
            --no-ui) ui=false; shift ;;
            *) usage ;;
        esac
    done
    need gh; need curl; need unzip; need tar
    $fetch_only || need docker

    local info sha branch base state mergeable merge_sha title err
    # gh prints usage hints on stderr for PR lookups; show stderr only on failure.
    err=$(mktemp)
    info=$(gh api "repos/$REPO/pulls/$pr" \
           --jq '.head.sha, .head.ref, .base.ref, .state, (.mergeable|tostring), (.merge_commit_sha // ""), .title' 2>"$err") \
        || { cat "$err" >&2; rm -f "$err"; exit 1; }
    rm -f "$err"
    { read -r sha; read -r branch; read -r base; read -r state; read -r mergeable; read -r merge_sha; IFS= read -r title; } <<<"$info"
    echo "PR #$pr: $title"
    echo "  head $sha ($branch -> $base), state $state"

    if [ -z "$run_id" ]; then
        run_id=$(gh api "repos/$REPO/actions/workflows/$WORKFLOW/runs?head_sha=$sha&per_page=20" \
                 --jq '[.workflow_runs[] | select(.event=="pull_request")] | sort_by(.created_at) | reverse | .[0].id // empty')
        [ -n "$run_id" ] || { echo "No $WORKFLOW run found for the PR head $sha. CI may not have started yet."; exit 1; }
    fi
    local run_sha
    run_sha=$(gh api "repos/$REPO/actions/runs/$run_id" --jq .head_sha)
    [ "$run_sha" = "$sha" ] || echo "  NOTE: run $run_id built $run_sha, not the current PR head"
    # CI builds the PR merged into its base; source files come from that merge when it matches the run.
    local src_sha=$run_sha
    if [ "$run_sha" = "$sha" ] && [ "$mergeable" = true ] && [ -n "$merge_sha" ]; then src_sha=$merge_sha; fi

    # The small runtime artifact is preferred; runs from before it existed only have the full one.
    local arts line aname aid asize tarball
    arts=$(gh api "repos/$REPO/actions/runs/$run_id/artifacts?per_page=100" \
           --jq '.artifacts[] | select(.expired==false) | "\(.name) \(.id) \(.size_in_bytes)"')
    line=$(awk -v a="$RUNTIME_ARTIFACT" '$1==a' <<<"$arts" | head -1)
    [ -n "$line" ] || line=$(awk -v a="$ARTIFACT" '$1==a' <<<"$arts" | head -1)
    read -r aname aid asize <<<"$line"
    if [ -z "$aid" ]; then
        echo "Run $run_id has no '$RUNTIME_ARTIFACT' or '$ARTIFACT' artifact (status: $(gh api "repos/$REPO/actions/runs/$run_id" --jq .status))."
        echo "The build job uploads it after compiling; wait for it to finish and retry. Artifacts also expire."
        exit 1
    fi
    if [ "$aname" = "$RUNTIME_ARTIFACT" ]; then tarball=runtime.tar.gz; else tarball=targets.tar.gz; fi
    mark "PR and run lookup"

    local dir="$CACHE/pr-$pr/${run_sha:0:10}"
    if [ ! -f "$dir/.ready" ]; then
        mkdir -p "$dir"
        # A verified zip or tarball from an earlier attempt is reused.
        if [ ! -f "$dir/$tarball" ] && [ ! -f "$dir/$aname.zip" ]; then
            echo "==> Downloading $aname ($((asize / 1048576)) MB) from run $run_id"
            download_artifact "$aid" "$dir/$aname.zip" || { echo "Download failed"; exit 1; }
            mark "artifact download"
        fi
        echo "==> Extracting only what the runner needs"
        [ -f "$dir/$tarball" ] || unzip -o -q "$dir/$aname.zip" "$tarball" -d "$dir"
        if [ "$tarball" = runtime.tar.gz ]; then
            tar -xzf "$dir/$tarball" -C "$dir"
        else
            # target dirs are archived as ./x/target, the explicit paths without ./
            # shellcheck disable=SC2046
            tar -xzf "$dir/$tarball" -C "$dir" $(tar_wildcards) \
                './client/target/cloud-client-ui-*.jar' './client/target/lib' './client/target/conf' './client/target/utilities' \
                './developer/target/db' 'utils/conf' 'tools/marvin/dist' 'engine/schema/dist'
        fi
        # Only the extracted runtime files are kept; KEEP_ARTIFACT=true keeps the download too.
        [ "${KEEP_ARTIFACT:-false}" = "true" ] || rm -f "$dir/$aname.zip" "$dir/$tarball"
        rm -f "$dir"/client/target/original-cloud-client-ui-*.jar
        echo "==> Fetching small source files at $src_sha"
        fetch_source "$src_sha" developer/developer-prefill.sql "$dir"
        printf 'PR #%s: %s\ncommit %s, CI run %s\n' "$pr" "$title" "$run_sha" "$run_id" > "$dir/PR_INFO"
        touch "$dir/.ready"
        echo "  cached in $dir ($(du -sh "$dir" | cut -f1))"
        mark "extract and fetch sources"
    else
        echo "==> Using cached build in $dir"
    fi

    local zone_cfg="" deploy_zone=true
    case $zone in
        none) deploy_zone=false ;;
        advanced|advancedsg|basic|advdualzone|dualsim)
            [ -f "$dir/setup/dev/$zone.cfg" ] || fetch_source "$src_sha" "setup/dev/$zone.cfg" "$dir"
            zone_cfg=/artifacts/setup/dev/$zone.cfg ;;
        *.cfg)
            [ -f "$zone" ] || { echo "Zone config not found: $zone"; exit 1; }
            mkdir -p "$dir/zones" && cp "$zone" "$dir/zones/$(basename "$zone")"
            zone_cfg=/artifacts/zones/$(basename "$zone") ;;
        *) echo "Unknown --zone '$zone'"; usage ;;
    esac
    echo "  zone: $zone"
    if $ui && [ ! -f "$dir/ui/dist/index.html" ]; then
        need docker
        get_ui "$run_sha" "$src_sha" "$dir" || { echo "No UI; rerun with --no-ui for API only"; exit 1; }
        mark "UI (${UI_FROM:-auto})"
    fi
    $fetch_only && { print_timings; return 0; }

    if $STANDALONE; then
        echo "==> Fetching runner files from $TOOL_REPO@${RUNNER_REF:-$base}"
        HERE=$(fetch_runner "${RUNNER_REF:-$base}") || exit 1
        echo "$HERE" > "$CACHE/pr-$pr/.runner"
    fi
    echo "==> Starting container (project cs-pr-$pr)"
    # Free this PR's own ports first so a restart keeps the same numbers.
    compose_for "$pr" down >/dev/null 2>&1 || true
    local http_port api_port
    http_port=${HTTP_PORT:-$(pick_port 8080)}
    api_port=${API_PORT:-$(pick_port 8096 "$http_port")}
    # A hosted runner image is pulled; without one (or if the pull fails) it is built locally.
    local build=--build
    if [ -n "${RUNNER_IMAGE:-}" ]; then
        echo "==> Pulling runner image $RUNNER_IMAGE"
        if docker pull -q "$RUNNER_IMAGE" >/dev/null; then build=--no-build
        else echo "  pull failed; building locally"; fi
    fi
    HTTP_PORT=$http_port API_PORT=$api_port ZONE_CFG="$zone_cfg" DEPLOY_ZONE="$deploy_zone" ARTIFACTS_DIR="$dir" \
        docker compose -f "$HERE/docker-compose.yml" -p "cs-pr-$pr" up -d $build --force-recreate
    mark "runner image and start"
    print_timings
    echo "  The container then needs about 5 min until the UI works; it prints its own times."
    echo "Follow startup with: $CMD logs $pr"
    $ui && echo "UI:  http://localhost:$http_port/client/ (admin/password)"
    echo "API: http://localhost:$http_port/client/api (admin/password)"
    echo "     http://localhost:$api_port/client/api (unauthenticated admin API, bound to ${BIND:-127.0.0.1})"
}

compose_for() {
    local f="$HERE/docker-compose.yml"
    # Standalone: the compose file `up` used for this PR (any fetched copy will do for down/logs).
    if [ -z "$HERE" ]; then
        f="$(cat "$CACHE/pr-$1/.runner" 2>/dev/null || true)/docker-compose.yml"
        [ -f "$f" ] || f=$(ls -t "$CACHE"/runner/*/docker-compose.yml 2>/dev/null | head -1 || true)
        [ -f "$f" ] || { echo "No runner files cached; run 'up' first" >&2; return 1; }
    fi
    ARTIFACTS_DIR=/nonexistent docker compose -f "$f" -p "cs-pr-$1" "${@:2}"
}

# Everything runs from here, so a script piped into bash is read in full before anything starts.
main() {
    case ${1:-} in
        up)   [ $# -ge 2 ] || usage; shift; cmd_up "$@" ;;
        down) [ $# -eq 2 ] || usage; compose_for "$2" down -v ;;
        logs) [ $# -eq 2 ] || usage; compose_for "$2" logs -f ;;
        install) cmd_install ;;
        clean)
            case ${2:-} in
                "") rm -rf "${CACHE:?}"/pr-* ;;
                --all) rm -rf "${CACHE:?}"/pr-* "${CACHE:?}/ui-cache" "${CACHE:?}/npm-cache" "${CACHE:?}/runner" ;;
                *) rm -rf "${CACHE:?}/pr-$2" ;;
            esac ;;
        *) usage ;;
    esac
}

main "$@"
