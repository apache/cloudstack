<!--
 Licensed to the Apache Software Foundation (ASF) under one
 or more contributor license agreements.  See the NOTICE file
 distributed with this work for additional information
 regarding copyright ownership.  The ASF licenses this file
 to you under the Apache License, Version 2.0 (the
 "License"); you may not use this file except in compliance
 with the License.  You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

 Unless required by applicable law or agreed to in writing,
 software distributed under the License is distributed on an
 "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 KIND, either express or implied.  See the License for the
 specific language governing permissions and limitations
 under the License.
 -->

# CloudStack PR preview

Run any open pull request's build locally, with the simulator, in one
container, without building CloudStack or even cloning it:

```bash
curl -fsSL https://raw.githubusercontent.com/apache/cloudstack/main/tools/docker/pr-preview/cs-pr-preview.sh | bash -s -- up 15131
```

From a checkout, `./cs-pr-preview.sh up 15131` does the same. See
[Run without cloning](#run-without-cloning).

This downloads the build that **Simulator CI** (`.github/workflows/ci.yml`)
already made for the PR's latest commit, starts MySQL and the management
server from it, deploys simulator zones and serves the PR's UI.

> **Not an Apache CloudStack release.** These are unreleased development
> builds of unreviewed code, for testing pull requests only. The simulator
> exercises business logic and APIs; there are no real hypervisors, system
> VMs, networking or storage.

## Requirements

- Linux or macOS, with Docker and the Docker Compose plugin
- [GitHub CLI](https://cli.github.com/) **logged in** (`gh auth login`).
  GitHub requires a token to download Actions artifacts, even for public
  repositories. Any account works; no special permissions are needed.
- `curl`, `unzip`, `tar`
- About 2 GB free memory for the container; about 4 GB more while the UI
  builds

## Usage

```bash
./cs-pr-preview.sh up <pr>                 # fetch the PR build and start it
./cs-pr-preview.sh logs <pr>               # follow startup and the management server log
./cs-pr-preview.sh down <pr>               # stop and remove the container
./cs-pr-preview.sh clean [<pr>|--all]      # delete cached builds (--all: also shared caches)
./cs-pr-preview.sh install                 # copy the script to ~/.local/bin/cs-pr-preview
```

When it's up:

| What | Where |
| --- | --- |
| UI | `http://localhost:8080/client/` (admin / password) |
| API | `http://localhost:8080/client/api` |
| Unauthenticated admin API (Marvin, cmk) | `http://localhost:8096/client/api` |

If 8080 or 8096 is taken, the next free port is used and printed. Ports are
bound to `127.0.0.1` only, because 8096 needs no login.

Startup ends with `==> Ready` in `logs`. Management server output is
prefixed `[ms]`; inside the container it is
`/var/log/cloudstack/management/management-server.out`. The same folder has
the full log in `vmops.log` and the API requests in `api.log`.

### Options

| Option | Meaning |
| --- | --- |
| `--zone <cfg>` | Simulator zones to deploy. Default `advdualzone` (two advanced zones, as CI uses). Also `advanced`, `advancedsg`, `basic`, `dualsim` (from `setup/dev/` at the PR commit), a path to your own Marvin `.cfg`, or `none`. |
| `--no-ui` | API only; skips getting the UI. |
| `--run <run-id>` | Use a specific Simulator CI run instead of the one for the PR's latest commit. |
| `--fetch-only` | Download and prepare, but don't start a container. |

| Environment | Default | Meaning |
| --- | --- | --- |
| `HTTP_PORT`, `API_PORT` | first free from 8080 / 8096 | Host ports |
| `BIND` | `127.0.0.1` | Host address to bind; `0.0.0.0` exposes it to your network |
| `CS_PREVIEW_HOME` | `~/.cache/cs-pr-preview` | Cache folder |
| `DL_JOBS` | `8` | Parallel connections for artifact downloads |
| `RUNTIME_ARTIFACT` | `build-runtime` | Small server artifact to download, preferred |
| `ARTIFACT` | `build-artifacts` | Full server artifact, used when a run has no `RUNTIME_ARTIFACT` |
| `KEEP_ARTIFACT` | `false` | Keep the downloaded zip and tarball after extracting |
| `UI_FROM` | `auto` | `artifact`, `build`, or `auto` (artifact, else build); see below |
| `UI_NODE` | `16` | Node version for UI builds (matches `ui.yml`) |
| `UI_BUILD_MEM_MB` | `8192` | Node heap for UI builds |
| `UI_BUILD_CPUS` | unlimited | CPU limit for the UI build container |
| `KEEP_UI_SRC` | `false` | Keep the fetched `ui/` source after building |
| `JAVA_OPTS` | `-Xmx2G` | Management server JVM options |
| `RUNNER_IMAGE` | from a checkout: unset; otherwise the hosted image | Runner image to pull, e.g. `ghcr.io/<owner>/cloudstack-pr-preview-runner:main`; unset or empty builds it locally |
| `RUNNER_REF` | the PR's base branch | Without a checkout: branch or commit to fetch the runner files from |
| `TOOL_REPO` | `apache/cloudstack` | Without a checkout: repository to fetch the runner files (and `install`) from |
| `INSTALL_DIR` | `~/.local/bin` | Where `install` puts `cs-pr-preview` |

Several PRs can run at once; each is its own Compose project
(`cs-pr-<pr>`) on its own ports.

## Run without cloning

The script runs on its own, piped from curl or installed:

```bash
curl -fsSL https://raw.githubusercontent.com/apache/cloudstack/main/tools/docker/pr-preview/cs-pr-preview.sh | bash -s -- up <pr>
curl -fsSL …/cs-pr-preview.sh | bash -s -- install    # then: cs-pr-preview up|logs|down|clean <pr>
curl -fsSL …/cs-pr-preview.sh | bash -x -s -- up <pr> # traced
```

- Replace `main` in the URL with a commit SHA to know exactly which version
  of the script you run.
- Without a checkout, the runner files (`docker-compose.yml`, `Dockerfile`,
  `entrypoint.sh`) are fetched from the tip of the **PR's base branch**,
  never from the PR, so a PR can't change how its container is set up. The
  hosted runner image is used by default; if it can't be pulled, the image
  is built from those files.
- To test a PR that changes these runner files, run the script from a
  checkout of that PR, which uses the files next to it.
- Environment variables go to `bash`, not `curl`, e.g.
  `curl -fsSL … | TOOL_REPO=<owner>/cloudstack RUNNER_REF=<branch> bash -s -- up <pr>`
  to take the runner files from a fork's branch.

## How it works

1. `gh` finds the PR's latest commit and the Simulator CI run for it.
2. The run's `build-runtime` artifact (about 150 MB) is downloaded, or for
   older runs the full `build-artifacts` (about 1 GB), in parallel ranged
   chunks and checked against the SHA-256 GitHub reports.
   Artifact storage limits each connection (about 200 KB/s has been seen),
   so one connection can take over an hour; eight take a few minutes.
3. Only what the runner needs is kept (about 160 MB): the shaded
   management server jar and `client/target/lib`, config, database scripts,
   system VM template metadata and Marvin. A few small source files
   (`developer-prefill.sql`, zone configs) come from
   `raw.githubusercontent.com` at the PR merged into its base branch,
   the commit CI builds (the PR head if it can't be merged).
4. The UI for that commit is put in `ui/dist` (see below).
5. The runner container mounts it all read-only, deploys the schema with
   `DatabaseCreator` (what `mvn -Pdeveloper -Ddeploydb` runs), starts
   `ServerDaemon` the way the packages do, and deploys zones with Marvin.

### Runner image

The runner image (`Dockerfile`) holds no CloudStack code: one image serves
every PR. Set `RUNNER_IMAGE` to pull a hosted copy (about 1 minute, 282 MB
compressed); otherwise it is built locally on first use (about 7 minutes).
Without a checkout the hosted copy below is the default.

A public copy is currently hosted, temporarily, on a personal account:

- Image: `ghcr.io/shwstppr/cloudstack-pr-preview-runner:main`
- Page: <https://github.com/users/shwstppr/packages/container/package/cloudstack-pr-preview-runner>

To publish one elsewhere:

```bash
docker build -t ghcr.io/<owner>/cloudstack-pr-preview-runner:main .
docker push ghcr.io/<owner>/cloudstack-pr-preview-runner:main
```

### Cache layout

```
$CS_PREVIEW_HOME/
  pr-<pr>/<commit>/   extracted build + ui/dist for one commit; reused by later `up`s
  ui-cache/           node_modules per package-lock.json hash (shared between PRs)
  npm-cache/          npm download cache (shared)
  runner/             runner files fetched when running without a checkout
```

A new commit on the PR gets its own folder. `clean <pr>` removes one PR,
`clean` all PRs, `clean --all` also the shared UI caches.

## UI

The UI always ends up as `pr-<pr>/<commit>/ui/dist`, which the container
serves at `/client/` exactly as the packages do. Where it comes from is
swappable with `UI_FROM`:

- **`build`**: fetch `ui/` at the commit from `codeload.github.com` and run
  `npm install && npm run build` in a throwaway `node:16` container, the
  same steps as `ui.yml`. `node_modules` is shared between PRs with the same
  `package-lock.json`, which skips `npm install`. Webpack's build cache is
  not kept, as it can mix up files of different PRs.
- **`artifact`**: download an artifact named `ui-dist` (override with
  `UI_ARTIFACT`) from the `ui.yml` run for the commit, containing the
  contents of `ui/dist`. See [CI artifacts](#ci-artifacts).

- **`auto`** (default): `artifact` if it exists, otherwise `build`.

## CI artifacts

Two artifacts that CI uploads for every run make this tool fast:

| Artifact | Workflow | Contents | Size | Kept |
| --- | --- | --- | --- | --- |
| `build-runtime` | `ci.yml` | Only what the runner needs: the shaded client jar, `client/target/{lib,conf,utilities}`, `developer/target/db`, `utils/conf`, `tools/marvin/dist`, `engine/schema/dist` | ~150 MB | 30 days |
| `ui-dist` | `ui.yml` | The contents of `ui/dist` after `npm run build` | ~15 MB | 30 days |
| `build-artifacts` | `ci.yml` | Unchanged: every `target/` directory and the CloudStack part of `~/.m2`, for the test jobs | ~1 GB | 7 days |

- `build-runtime` is a separate, additional upload. `build-artifacts` and
  the test jobs that use it are unchanged apart from the shorter retention,
  which only needs to cover re-running failed test jobs. Before this, it had
  no `retention-days`, so the repository default applied (about 1,650
  artifacts, roughly 1.7 TB).
- `ui-dist` is uploaded only if "Build UI" succeeds, which includes lint and
  unit tests.
- The script prefers `build-runtime` and falls back to `build-artifacts`
  for runs made before it existed. With `UI_FROM=auto` (the default) it uses
  `ui-dist` when the commit has one and builds the UI locally otherwise.
- For `pull_request` runs, GitHub uses the workflows merged with the base
  branch, so any PR against `main` gets both artifacts on its next CI run
  once these changes are in `main`.

Effect, measured on PR 15131 (12-core laptop, about 8.5 MB/s total
download over 8 connections), in minutes to UI login:

| Step | Before: UI built locally, first time | Before: UI built locally, caches warm | `ui-dist` only | `ui-dist` and `build-runtime` |
| --- | --- | --- | --- | --- |
| Server artifact download | 5 (1 GB) | 5 | 5 | under 1 (~150 MB) |
| UI download | — | — | about 1, in parallel | about 1, in parallel |
| Extract | 0.5 | 0.5 | 0.5 | 0.2 |
| UI build | 12.5 | 4.7 | — | — |
| Schema and management server start | 5 | 5 | 5 | 5 |
| **Time to UI login** | **~23** | **~15** | **~10.5** | **~6** (estimate) |
| Node and npm on the tester's machine | needed | needed | not needed | not needed |
| Disk for UI caches | ~1.4 GB | ~1.4 GB | none | none |

All columns assume the runner image is already present (add about 1 minute
to pull it, or about 7 to build it, once per machine). "First time" means
the first build for a given `package-lock.json`; it also pulls `node:16`
once. Zone deployment (`advdualzone`) adds about 2.5 minutes after login in
every case. The last column is estimated from the download speed.

## Timings seen

PR 15131 on a 12-core laptop, with about 8.5 MB/s total download over 8
connections:

| Step | Time |
| --- | --- |
| Runner image: pull hosted copy / build locally (once) | about 1 min / about 7 min |
| Server artifact download, `build-artifacts` (1 GB, 8 connections) | about 4–6 min |
| UI build: first for a `package-lock.json` / later PRs with the same lock | about 12.5 min / about 4.7 min |
| Container start to `==> Ready` (schema, management server, `advdualzone`) | about 7.5 min, UI login usable after about 5 |

Putting those together, to UI login:

| Scenario | About |
| --- | --- |
| Clean machine, UI built locally | 25 min |
| Warm machine (runner image and UI caches present) | 15 min |
| Warm machine, UI from the `ui-dist` artifact | 10 min |
| Warm machine, `ui-dist` and `build-runtime` (estimate) | 6 min |
| Same commit again (everything cached) | 5 min |

## Troubleshooting

- **`No ci.yml run found` / `has no 'build-runtime' or 'build-artifacts'
  artifact`**: CI hasn't built the PR's latest commit yet. Wait for the Simulator CI build job, or
  use `--run` with an earlier run.
- **Artifact expired**: GitHub deletes artifacts after their retention
  period; push a new commit or re-run CI.
- **Download stopped**: run `up` again; finished chunks are reused.
- **`another download (pid …) is using …`**: a second `up` for the same
  commit is running; wait for it.
- **UI build failed**: see the npm output; `--no-ui` still gives you the API.
- **Debugging**: `docker exec -it cs-pr-<pr>-cloudstack-1 bash`.
