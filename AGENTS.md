# jAER agent notes

jAER 3 (`master`) is an Ant + Ivy Java desktop app for event cameras. Not Maven/Gradle.

## Continuing work across machines

1. For ongoing work, read [HANDOFF.md](HANDOFF.md) if present, then the matching `.cursor/progress-reports/<short_name>.md` before searching or editing. Use the report for current status and the matching `.cursor/plans/*.plan.md` for design. These Dropbox files can be absent in a fresh Git clone.
2. Wait for Dropbox to finish syncing. Check `git status -sb` and the relevant diff, including untracked files. Preserve in-progress changes. If copies conflict, reconcile them before editing. Use one machine at a time for the shared checkout.
3. After substantial debugging or multi-file work that needs follow-up, refresh the report before stopping. Replace stale steps with the aim, current status, affected files, checks run and results, blockers and next action. Update the handoff index if the task or links change. Skip routine one-off edits.

## Pipeline

USB / file / network → typed `PacketBundle` (or legacy `AEPacketRaw` + `extractBundle`) → `AEViewer.ViewLoop` → `FilterChain.filterBundle` → optional AEDAT-4/2 record → `AEChipRenderer` / `ChipCanvas`.

Canonical architecture: `docs/README-jaer3.md`. Cursor attaches that file when Java under `src/` is in context (see `.cursor/rules/jaer3-architecture.mdc`). Read it before changing the live path, filters, or rendering. USB enumeration / EDT / Interface menu: `docs/README-usb.md`. Adding a device and opening a PR: `docs/README-adding-devices.md` (fork, subclass, hardware test plan, log in the PR).

## Where to look

| Area | Path |
|------|------|
| Viewer loop | `src/net/sf/jaer/graphics/AEViewer.java` (`ViewLoop`) |
| Typed packets | `src/net/sf/jaer/event/PacketBundle*.java`, `PacketType` |
| Filters | `src/net/sf/jaer/eventprocessing/` (`FilterChain`, `EventFilter2D`) |
| USB / Interface | `src/net/sf/jaer/hardwareinterface/` |
| Chips | `src/ch/unizh/ini/jaer/chip/`, `src/nrv/`, `src/prophesee/` |
| New device PR | `docs/README-adding-devices.md` |
| Render | `ChipCanvas`, `AEChipRenderer`, `DavisRenderer` |

## Logs

`ant run` / console is **INFO** (`conf/Logging.properties`). USB and ViewLoop detail is **FINE** in the rotating file `%t/jaer/jAER-%g.log` (`java.io.tmpdir/jaer/`; on Windows `%TEMP%\jaer\`). If the console cannot explain a hang, missed hotplug, or USB open failure, read the newest **`jAER-0.log`** there (not `jaer/logs/` in the repo). For USB open/close/multicamera failures, check tmpdir usb-open-trace.log. For issues related to human interface, check for possible interaction log stored in the tmpdir/jaer/interactions log. JVM native crashes write **`hs_err_pid*.log`** (and `replay_pid*.log`) to the same `java.io.tmpdir/jaer/` folder via `-XX:ErrorFile` (attach the text hs_err to GitHub issues; do not attach a binary OS `core.*` dump). If the working directory is not writable and ErrorFile is unset, HotSpot falls back to the OS temp root (`/tmp` or `%TEMP%`), not the `jaer/` subfolder. On Ubuntu, Apport often takes the OS core dump (`/var/crash/`).

## Build

`ant compile` is the source of truth (JDK **25**, `javac.source`/`target` 25; `ant check-jdk` if the JVM is too old). New `AEChip` / `EventFilter2D` types appear in Customize only after `ant compile` (allowlist written into `jAER.jar`). IDE compile-on-save is not enough. Packaged installers load only types from that list.

Keep IDE classes in `.jdt-output/`, separate from Ant's `build/classes/`. Java sources live in `src/` and tests in `test/`. Exclude IDE output from code searches.

## Cursor project rules for Codex

Keep these conventions aligned with [the project rules](.cursor/rules/) and the repository's Cursor ignore files.

- **Architecture** (`jaer3-architecture.mdc`): For `src/**/*.java`, consult `docs/README-jaer3.md`. Read `docs/README-usb.md` for hardware interfaces or live USB.
- **Shell** (`shell-by-platform.mdc`): Use Windows PowerShell 5.1-compatible commands on native Windows. Use cmdlets and guard dependent commands with `if ($?)`. Avoid `&&`, Git Bash and Bash wrappers there. Use Bash on Linux, WSL and macOS, including for `.sh` tests. Avoid zsh.
- **Plans** (`plans-location.mdc`): Write or update `.cursor/plans/<descriptive_name>.plan.md` in the same turn. If Cursor created a user-global plan, mirror its prose here without CreatePlan YAML.
- **Progress** (`progress-reports.mdc`): Keep one current report per task as described above. Store machine-specific trial details in the report, outside tracked files.
- **Secrets** (`local-secrets.mdc`): Never read, list, glob, search or print `packaging/macos/**`, root `signpath/**`, `install4j/license*.txt`, `install4j License key*.txt`, `*.p12`, `*.p8`, `*.pfx`, `*.pem`, `*.keystore` or `*.jks`. Under `packaging/signpath/`, only use `README.txt` and tracked `artifact-configurations/` files. Keep `packaging/macos/` blocked by Git and Cursor. Keep credentials, private signing material and team IDs out of chat, notes and commits.
