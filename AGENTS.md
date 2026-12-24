# Firefly — Agent Guide

## Project Overview

Firefly is a plugin-powered Spring Boot platform with **8 integrated plugins** + **embedded MCP server** + a **core theme manager**:

**Core (always-on):**
- **Web Dashboard** — Thymeleaf HTML with plugin browser, system status, quick links, theme picker
- **Web Terminal** — xterm.js + pty4j WebSocket bridge for running the TUI
- **REST API** — RESTful service with OpenAPI/Swagger documentation
- **MCP Server** — Model Context Protocol embedded server for AI agent integration
- **Theme Manager** — discovers theme plugins and serves the active theme's CSS at `/api/theme/active.css` (see [Theme Manager](#theme-manager-core))

**Optional Plugins (drop-in runtime JAR loading):**
1. **CLI Plugin** — Terminal UI (TamboUI) with 3-panel explorer, menus, search, output history
2. **Actuator Plugin** — Spring Boot Actuator endpoints (health, metrics, info)
3. **ADO Plugin** — Azure DevOps work item management and querying
4. **MCP Registry Plugin** — external MCP server registry, plus an MCP tree that groups plugin-contributed skills/servers by plugin
5. **Midnight Theme Plugin** — a dark theme for the dashboard (no Java code, just a bundled CSS override)
6. **PlantUML Plugin** — renders PlantUML diagram source to SVG/PNG
7. **Markdown Plugin** — full read/write/preview editor for Markdown files under a configured root directory
8. **WebTUI Browser Plugin** — drives a headless Chromium instance server-side and serves rendered screenshots + click/scroll/type/back/forward controls — a modern, image/JS/CSS-capable take on the 80s terminal browser (lynx/w3m)

All plugins auto-load from `plugins/` directory with zero server restart.

The project supports both JVM execution and GraalVM native-image compilation.

---

## Tech Stack

| Layer | Technology |
|-------|-----------|
| Language | Java 25 |
| Framework | Spring Boot 4.0.6 |
| TUI | tamboui + jline3 + picocli (cli-plugin) |
| Native | GraalVM CE 25.0.2 + native-maven-plugin |
| Terminal | xterm.js + WebSocket + pty4j |

---

## Build Commands

**Every build and test runs in Docker through the scripts in `scripts/` — locally and in CI.** The host needs only Docker; never call a bare `mvnw`/`mvn`/`java`, even if a host JDK is installed (e.g. via asdf). Use `scripts/mvn.sh` for any Maven goal, `scripts/build.sh` / `scripts/run.sh` for the whole project, `scripts/run-app.sh` to run a built jar, and `scripts/quality.sh` for coverage and mutation runs. The build image is `.docker/maven/Dockerfile` (JDK 25 + Maven + the OS libraries Playwright's Chromium needs, on Ubuntu 24.04), pinned by digest and tagged by a hash of its Dockerfile. `scripts/mvn.sh` builds it on first use and runs Maven inside it; the GitHub workflows, `scripts/quality.sh` and the Compose `build` profile all use the same image. The runtime image is `eclipse-temurin:25-jre` (pinned).

### Docker-first Maven — `scripts/mvn.sh`
```bash
scripts/mvn.sh -B -V clean verify                         # core app: build, tests, coverage gate
scripts/mvn.sh -C plugins/cli-plugin -B clean verify      # any plugin
scripts/mvn.sh -B test -Dtest=FireflyApplicationTests#contextLoads
scripts/quality.sh coverage                               # JaCoCo across all modules (uses mvn.sh)
scripts/quality.sh mutation                               # PIT across modules with tests (uses mvn.sh)
scripts/run-app.sh start --plugins && scripts/run-app.sh stop   # run the built jar in the JRE image
scripts/build.sh                                          # core app + all plugins via Compose, stage plugin JARs
scripts/run.sh                                            # build if needed, then `docker compose up app --build`
```
`.mvn/maven.config` raises Maven's download retries (10 attempts, backing off from 10 s; HTTP 429/503 are retried) so the parallel CI plugin matrix rides out Maven Central rate limits. It applies to the app and to every plugin, since Maven finds `.mvn/` by walking up from the module. The Maven repository and Playwright browsers are cached in `~/.m2` (override with `FIREFLY_M2_DIR`). Behind a TLS-intercepting proxy, set `FIREFLY_IMAGE_BUILD_ARGS="--build-arg https_proxy=... --secret id=ca,src=ca.crt"` (the CA is removed again within the same layer) and `FIREFLY_DOCKER_ARGS` for runtime proxy variables. `FIREFLY_LOCAL=1` runs the host's `mvn` instead (unsupported escape hatch).

### Docker Compose — build / run / test
```bash
# Build core app (runs unit tests as part of `mvn install`)
docker compose --profile build run --rm app-build

# Build all plugins
docker compose --profile build run --rm plugin-build

# Run the app (builds from `.docker/java/Dockerfile`, exposes port 17922)
docker compose up app --build
```

Run a single test with `scripts/mvn.sh -B test -Dtest=FireflyApplicationTests#contextLoads` (above). See [Local Pipeline Stages](#local-pipeline-stages-docker-compose) below for the full profile table.

### Native image build
Always through Docker — no local GraalVM install needed; builds inside `ghcr.io/graalvm/native-image-community:25` (toolchain packages installed at container start):
```bash
docker compose --profile native run --rm native-build
./target/firefly
```
The resulting binary targets whatever platform Docker itself is running on (matches `docker compose up app`'s host).

**Docker notes:**
- Base image: `eclipse-temurin:25-jre`
- Build image: `maven:3-eclipse-temurin-25`
- Port: `17922` (mapped `17922:17922` in `compose.yaml`)
- `SERVER_PORT=17922` is passed as an environment variable
- **Plugins**: `plugins/` directory is mounted to `/app/plugins` and loaded via `PropertiesLauncher` at runtime

#### Local Pipeline Stages (Docker Compose)
The `compose.yaml` mirrors the GitHub Actions pipeline stages so they can be run locally using Docker Compose profiles:

| Stage | CI Equivalent | Local Command |
|-------|--------------|---------------|
| Build App | `build-app.yml` | `docker compose --profile build run --rm app-build` |
| Build Plugins | `build-plugins.yml` | `docker compose --profile build run --rm plugin-build` |
| Run App | `run-app.yml` | `docker compose --profile verify up app verify` |
| Run App with Plugin | `run-app-with-plugin.yml` | `docker compose --profile plugin up app verify-plugin` |
| Showcase All Plugins | — | `docker compose --profile showcase up app-all-plugins showcase --build` |
| Native Image Build | — | `docker compose --profile native run --rm native-build` |
| Release (Maven + Docker) | `release.yml` | triggered by pushing a release tag — see [Releases](#releases-maven-release-plugin) below |
| Pre-Merge Quality Gate | `pr-quality-gate.yml` | see [Pre-Merge Quality Gate](#pre-merge-quality-gate) below |

**Notes:**
- Use `--abort-on-container-exit` with `up` to auto-stop services after verification completes.
- The `app` service builds the JAR inside Docker; `app-build` builds against the host-mounted source.
- The `app-all-plugins` service bakes all plugin JARs into the image (no host volume mount).
- The `showcase` service verifies the dashboard, Swagger, Actuator, ADO, CLI, and MCP Registry plugins collectively.
- Maven dependencies are cached in a `maven-cache` volume for faster rebuilds.
- `build-plugins.yml` and `plugin-build` build and test all 4 plugins (`cli`, `actuator`, `ado`, `mcp-registry`) on every push/PR; `plugin-build` also flattens the built JARs into `plugins/*.jar` so the `app-all-plugins`/`showcase` Docker build can bake them in (see `.dockerignore` — plugin source subdirectories are excluded from the Docker build context, only the flattened `plugins/*.jar` files and `plugins/README.md` are copied).

#### Executable jar
The root pom's `exec-maven-plugin` execution prepends a `#!/bin/sh` launcher to the repackaged jar after `spring-boot:repackage` runs, so `target/firefly-<version>.jar` is directly runnable (`./target/firefly-<version>.jar`) instead of requiring `java -jar`. Spring Boot 4 dropped its own built-in "fully executable jar" feature (the old `<executable>true</executable>` config is a no-op now), so this replicates it manually. Same caveat the original feature had: relies on zip readers that seek the end-of-central-directory record from EOF (true for `java`, `unzip`, `jar`) rather than requiring the archive to start at offset 0 — works on Linux/macOS, not guaranteed for every zip tool.

#### Releases (maven-release-plugin)
Each of the 5 Maven projects in this repo (root `firefly`, `ado-plugin`, `actuator-plugin`, `cli-plugin`, `mcp-registry-plugin`) is independently releasable — they're separate artifacts, not reactor modules, so version/tag per project.

Releasing is the one step that still runs on the host toolchain: `release:prepare` commits and tags with your git identity, which the build container does not have. Run a full `scripts/mvn.sh -B clean verify` for the module first.

```bash
# Root app (tag: v<version>)
JAVA_HOME=$(asdf where java) ./mvnw release:prepare release:perform
git push origin main --follow-tags   # pushChanges=false by default — push is a separate, explicit step

# A plugin (tag: <plugin-name>-<version>), e.g. ado-plugin
cd plugins/ado-plugin
mvn release:prepare release:perform
cd ../.. && git push origin main --follow-tags
```

`release:prepare` bumps the version, commits, and tags locally only (`pushChanges=false`) — nothing reaches the remote until you `git push --follow-tags` yourself. Pushing a tag matching `v*`/`ado-plugin-*`/`actuator-plugin-*`/`cli-plugin-*`/`mcp-registry-plugin-*` triggers `.github/workflows/release.yml`, which deploys that artifact to GitHub Packages (`https://maven.pkg.github.com/munafsheikh/firefly`) using the workflow's built-in `GITHUB_TOKEN` — no manual credential setup needed for CI.

Pushing a `v*` tag (root app release) additionally builds and pushes two Docker images to GHCR (`ghcr.io/munafsheikh/firefly` and `ghcr.io/munafsheikh/firefly-all-plugins`, each tagged `<version>` and `latest`), via the `release-docker-app` and `release-docker-all-plugins` jobs — no separate tag needed for these, and no extra secrets: both jobs authenticate with the workflow's built-in `GITHUB_TOKEN` against GHCR.
- `release-docker-app`: plain core-app image, no plugins baked in (mirrors `docker compose up app`).
- `release-docker-all-plugins`: builds all 4 plugins fresh from source and bakes their JARs into the image (mirrors the `showcase` compose profile) — note this bundles whatever plugin *source* is on `main` at release time, not necessarily the last-published plugin JAR versions from GitHub Packages.

For a **local** `mvn deploy` (outside CI), add a `<server>` entry to `~/.m2/settings.xml` with a [GitHub PAT](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-apache-maven-registry) that has `write:packages` scope:
```xml
<server>
  <id>github</id>
  <username>YOUR_GITHUB_USERNAME</username>
  <password>YOUR_GITHUB_PAT</password>
</server>
```

---

#### Pre-Merge Quality Gate

`.github/workflows/pr-quality-gate.yml` runs on every PR to `main`/`master` and blocks merge unless the core app **and every plugin** (including any new one added by the PR — plugins are discovered dynamically by scanning `plugins/*/pom.xml`, so nothing in the workflow needs editing when a plugin is added) are documented, tested, and pass coverage/mutation thresholds. It has four jobs feeding one required check:

- **`docs-and-tests-check`** — runs `./scripts/check-plugin-completeness.sh`, which requires every `plugins/<name>/` directory to have a `README.md`, a `META-INF/plugin.properties`, and (if it ships any `.java` under `src/main/java`) at least one test class under `src/test/java`. A plugin with no Java source at all (e.g. `midnight-theme-plugin`, pure CSS) is exempt from the test-class requirement — there's nothing to unit test.
- **`app-quality-gate`** — `./mvnw clean verify` (compiles, unit tests, packages, then `jacoco:check` fails the build if line coverage drops below the module's `jacoco.line.ratio` property), followed by `./mvnw org.pitest:pitest-maven:mutationCoverage` (fails the build if the mutation score drops below `pitest.mutation.threshold`).
- **`discover-plugins`** — lists `plugins/*/pom.xml` directories into a JSON array consumed as a dynamic matrix by the next job.
- **`plugin-quality-gate`** — the same `mvn verify` + `mvn org.pitest:pitest-maven:mutationCoverage` cycle, run per-plugin in that matrix (working directory `plugins/<name>`). A plugin with no Java source only needs to `mvn package` cleanly.
- **`quality-gate`** — the actual required status check: green only if every job above succeeded. Point branch protection's required check at this job, not at the individual sub-jobs.

**Thresholds**: each `pom.xml` (root + per-plugin) defines its own `jacoco.line.ratio` and `pitest.mutation.threshold` properties, set just below each module's actual measured coverage at the time this gate was added. They intentionally vary by module — e.g. `cli-plugin` is set low (0.12 / 10) because `FireflyCommand` is almost entirely terminal-rendering code that needs a live `Frame`/`TuiRunner` and can't be exercised headlessly (see that plugin's README), while `ado-plugin` and `actuator-plugin` are set high (0.90 / 45 and 0.80 / 60) because they're fully unit-testable. **These are a starting baseline, not a ceiling** — ratchet them up over time as coverage improves; never lower them to make a failing PR pass.

**"Release-ready", not deployed**: the gate proves each artifact builds, tests, and packages cleanly (`mvn verify` produces the jar). It does **not** run `mvn deploy` or push Docker images on PRs — that stays tag-triggered via `release.yml` (see [Releases](#releases-maven-release-plugin) above), so this gate never needs deploy credentials and is safe to run on PRs from forks.

**Running it locally** (mirrors the CI job exactly):
```bash
# Docs/test completeness
./scripts/check-plugin-completeness.sh

# App: build + coverage gate, then mutation gate
scripts/mvn.sh -B clean verify
scripts/mvn.sh -B org.pitest:pitest-maven:mutationCoverage

# One plugin: build + coverage gate, then mutation gate
scripts/mvn.sh -C plugins/ado-plugin -B clean verify
scripts/mvn.sh -C plugins/ado-plugin -B org.pitest:pitest-maven:mutationCoverage
```

Coverage/mutation HTML reports land at `target/site/jacoco/index.html` and `target/pit-reports/index.html` (per module) and are uploaded as CI artifacts on every run.

**Adding a new plugin**: give it a `README.md`, a `META-INF/plugin.properties`, at least one test class if it has Java source, and copy the `jacoco-maven-plugin`/`pitest-maven` `<plugin>` blocks (with a `jacoco.line.ratio`/`pitest.mutation.threshold` pair under `<properties>`) from an existing plugin's `pom.xml` — the workflow picks it up automatically, no CI changes required.

---

## Objectives & Roadmap (PlantUML Gantt)

```plantuml
@startgantt
!theme plain

project starts 2026-04-30
saturday are closed
sunday are closed

[Web API Foundation] as [F1] starts 2026-04-30 and lasts 1 days
[Web API Foundation] -> [Actuator & Docs]

[Actuator & Docs] as [F2] starts after [F1] and lasts 1 days
[Actuator & Docs] -> [TUI Core]

[TUI Core] as [F3] starts after [F2] and lasts 2 days
[TUI Core] -> [Maven Shade Fix]

[Maven Shade Fix] as [F4] starts after [F3] and lasts 1 days
[Maven Shade Fix] -> [GraalVM Native Image]

[GraalVM Native Image] as [F5] starts after [F4] and lasts 2 days
[GraalVM Native Image] -> [Web Terminal Integration]

[Web Terminal Integration] as [F6] starts after [F5] and lasts 3 days
[Web Terminal Integration] -> [Jediterm Evaluation]

[Jediterm Evaluation] as [F7] starts after [F6] and lasts 1 days

-- Feature Breakdown --

[Web API Foundation] requires {
  [Spring Boot starter]
  [Port configuration 17922]
}

[TUI Core] requires {
  [tamboui dependencies]
  [FireflyCommand CLI]
  [Frame class fix]
}

[Maven Shade Fix] requires {
  [Execution ID isolation]
  [CLI classifier jar]
}

[GraalVM Native Image] requires {
  [GraalVM 25 install]
  [JAVA_HOME switch]
  [native-maven-plugin profile]
  [AOT processing]
}

[Web Terminal Integration] requires {
  [spring-boot-starter-websocket]
  [pty4j dependency]
  [Auto-configuration]
  [WebSocket PTY handler]
  [Terminal service]
  [xterm.js frontend]
}

[Jediterm Evaluation] requires {
  [Jediterm repo analysis]
  [Swing vs web feasibility]
  [xterm.js alternative decision]
}

-- Milestones --

[F1] happens at [F1].end
[F3] happens at [F3].end
[F5] happens at [F5].end
[F6] happens at [F6].end

@endgantt
```

---

## Terminal UI (TUI) — 3-Panel Web Interface

**Access:** `http://localhost:17922/terminal`

The TUI runs in your browser via xterm.js connected to the server-side `cli-plugin` (TamboUI) over WebSocket.

### Layout
- **Left Panel** — Explorer with 4 brownable items:
  - `firefly-core` — Core Spring Boot application
  - `actuator-plugin` — Health, metrics, info endpoints
  - `ado-plugin` — Azure DevOps integration
  - `cli-plugin` — This TUI (TamboUI)
- **Center Panel** — Main content view
- **Right Panel** — Status indicators
- **Output Panel (bottom)** — Command history (up to 200 lines)

### Controls
| Key | Action |
|-----|--------|
| `Ctrl+/` | Toggle search mode |
| `↑/↓` | Navigate explorer/menus |
| `Enter` | Select item / activate menu |
| `Esc` | Close menu / exit search |
| Mouse | Full mouse support (click, drag, scroll) |

### Features
- **Menu System** — File, Edit, View menus
- **Toolbar** — RUN, BUILD, TEST, SEARCH action buttons
- **Search Filter** — Type to filter explorer items in real-time
- **Dark Theme** — Configurable appearance toggle
- **Responsive** — Adapts to terminal window size

---

## Coding Conventions

- **Package**: `ai.firefly.*` for all application code
- **Terminal component**: `ai.firefly.terminal.*` — isolated, auto-detected
- **Config**: Use `@ConfigurationProperties` with `firefly.terminal.*` prefix
- **Auto-config**: Use `@AutoConfiguration` + `@ConditionalOnClass` for drop-in behavior
- **Lombok**: Used sparingly; explicit constructors for auto-config beans

---

## Test Doc Screenshots

`ScreenshotDocumentationExtension` (`src/test/java/ai/firefly/testdoc/`) is a JUnit 5 extension that is auto-detected for the whole test run (`src/test/resources/META-INF/services/org.junit.jupiter.api.extension.Extension` + `junit.jupiter.extensions.autodetection.enabled=true` in `junit-platform.properties`) — it requires no per-test wiring, so it covers every existing and future test automatically.

- **What gets screenshotted**: only tests with a visually detectable outcome, i.e. ones that boot a real embedded web server (`@SpringBootTest(webEnvironment = RANDOM_PORT)`/`DEFINED_PORT`, detected via the `local.server.port` Spring property). Plain unit tests, `MOCK`/`NONE` web-environment tests, and anything with no Spring context are silently skipped — there is nothing to render.
- **Default page**: `/`. Override per test class/method with `@DocScreenshot(paths = {...})` (`src/test/java/ai/firefly/testdoc/DocScreenshot.java`) to capture additional/different pages (e.g. `/swagger-ui/index.html`, `/terminal`).
- **When**: after every applicable test, pass or fail — output file names are suffixed `PASS`/`FAIL`.
- **Output**: `target/test-screenshots/<TestClass>/<testMethod>__<PASS|FAIL>__<path>.png` — a build artifact (`target/` is gitignored), not committed.
- **Failure handling**: any Playwright problem (Chromium not installed, no network for the first download, etc.) is caught and logged as a warning; it never fails a test. The extension disables itself for the rest of the run after the first such failure rather than spamming logs.
- **Browser provisioning**: `Playwright.create()` lazily installs browsers on first use if its cache (`~/.cache/ms-playwright`) is empty — and it installs Chromium, Firefox, *and* WebKit even though this extension only launches Chromium, so the first run needs network access to all three CDNs. Pre-install just Chromium once to skip that: `scripts/mvn.sh exec:java -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.classpathScope=test -Dexec.args="install chromium"`, then set `PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1` so later runs never attempt the Firefox/WebKit downloads. Without either step the extension still degrades safely (see failure handling above) — it just retries the full three-browser install attempt every run until one succeeds. See `DashboardScreenshotTests` (`src/test/java/ai/firefly/dashboard/`) for a working example against the dashboard and Swagger UI.

---

## Postman Collections from Tests

`@PostmanTests` (`src/test/java/ai/firefly/testdoc/postman/`) on a test class turns each `@Test` into a
Postman v2.1 folder (suite → test → requests). `PostmanCollectionExtension` is auto-detected like the
screenshot extension; `PostmanContextCustomizerFactory` (`src/test/resources/META-INF/spring.factories`)
adds `PostmanRecordingFilter` first in the chain of every Spring web test context, so `@SpringBootTest`
(any web environment) needs no wiring. Standalone MockMvc must add `.addFilters(new PostmanRecordingFilter())`.

- **Captured**: method, `{{baseUrl}}` URL + query, request headers (transport noise dropped, bearer tokens
  replaced by `{{accessToken}}`), pretty JSON request body, the response as a saved example.
- **Assertions**: `pm.test` for status, content type and every JSON leaf (≤25) the test observed; volatile
  fields (`*token`, `*secret`, `*_at`, `id`, timestamps…) are asserted by type. A response carrying
  `access_token` sets the `accessToken` collection variable so later requests replay authenticated.
- **Output**: `target/postman/<Suite>.postman_collection.json` + run-wide `firefly.postman_collection.json`.
- **Limits**: assumes sequential tests (global recorder, because `RANDOM_PORT` serves on other threads);
  assertions come from observed responses, not from introspecting JUnit/MockMvc matchers.

---

## Logging, Observability, Security, Secrets (core)

- **JSON logging**: `logging.structured.format.{console,file}=logstash`. MDC and SLF4J key/values become top-level JSON fields. `RequestIdFilter` sets/echoes `X-Request-Id` → MDC `requestId`.
- **`@Logged`** (`ai.firefly.logging`): `LoggedAspect` logs `method.entry` / `method.exit` / `method.error` with `durationMs`; MDC `logged.invocationId` + `logged.method` during the call; sensitive-named args masked. Give records holding secrets a masking `toString()` (see `AuthController.TokenRequest`).
- **Metrics**: actuator + Prometheus in core; `management.observations.annotations.enabled=true` makes `@Timed`/`@Observed` work on any bean. Core controllers carry `@Timed("firefly.api.*" / "firefly.page.*")`. Tests asserting on `/actuator/prometheus` need `@AutoConfigureMetrics` (Boot disables export in tests).
- **JWT** (`ai.firefly.security`): stateless HS256 via Spring Security OAuth2 resource server. `firefly.security.{enabled,protected-paths,admin-paths,jwt.secret,jwt.issuer,jwt.ttl,users}`. Only `ROLE_*` authorities go into the token's `roles` claim (Security 7 adds `FACTOR_*` per login). CSRF is disabled because nothing trusts cookies/sessions. The `/ws/terminal` WebSocket is **not** behind JWT yet.
- **Secrets** (`ai.firefly.secrets`): `EncryptedPropertiesEnvironmentPostProcessor` (registered in `META-INF/spring.factories`) decrypts the winning `ENC(v1:...)` value of every property (AES-256-GCM) into a top-precedence source; master key from `FIREFLY_MASTER_KEY` → `FIREFLY_MASTER_KEY_FILE` → `~/.firefly/master.key`. `SecretsCli` (`generate-key|encrypt|decrypt`, value on stdin) via `-Dloader.main=ai.firefly.secrets.SecretsCli`. `POST /api/secrets/encrypt` is ADMIN-only; there is no decrypt endpoint.

---

## Directory Structure

```
src/main/java/ai/firefly/
├── FireflyApplication.java
├── dashboard/                        # Root dashboard (Thymeleaf)
│   ├── DashboardController.java
│   ├── DashboardService.java
│   └── PluginInfo.java
└── terminal/                         # Web terminal component (drop-in)
    ├── TerminalAutoConfiguration.java
    ├── TerminalController.java
    ├── TerminalProperties.java
    ├── TerminalService.java
    └── TerminalWebSocketHandler.java

src/main/resources/
├── META-INF/spring/
│   └── org.springframework.boot.autoconfigure.AutoConfiguration.imports
├── static/
│   └── terminal.html                 # xterm.js frontend
├── templates/
│   └── dashboard.html                # Thymeleaf dashboard
└── application.yaml
```

---

## Plugin System

Firefly supports runtime plugin loading via Spring Boot's `PropertiesLauncher`. Drop plugin JARs into `plugins/` and they are automatically added to the classpath.

### CLI Plugin (`plugins/cli-plugin/`)

- **Build**: `scripts/mvn.sh -C plugins/cli-plugin -B clean package`
- **Install**: `cp target/cli-plugin-1.0.0.jar ../../plugins/`
- **Nature**: Standalone executable fat JAR (not a Spring Boot auto-config plugin)
- **Launch**: open the web terminal at `http://localhost:17922/terminal` with the app running (`scripts/run-app.sh start --plugins` or `docker compose up app --build`)
- **Web terminal integration**: The terminal service auto-detects `cli-plugin*.jar` in the plugins directory and launches it automatically

### Actuator Plugin (`plugins/actuator-plugin/`)

- **Build**: `scripts/mvn.sh -C plugins/actuator-plugin -B clean package`
- **Install**: `cp target/actuator-plugin-1.0.0.jar ../../plugins/`
- **Properties prefix**: `firefly.plugin.actuator.*`
- **Auto-config**: `ActuatorPluginAutoConfiguration` registers via `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- **Endpoints**: Standard Spring Boot Actuator endpoints at `/actuator/*`

### Azure DevOps Plugin (`plugins/ado-plugin/`)

- **Build**: `scripts/mvn.sh -C plugins/ado-plugin -B clean package`
- **Install**: `cp target/ado-plugin-1.0.0.jar ../../plugins/`
- **Config**: `plugins/ado-plugin.yaml` or env vars (`ADO_ORG`, `ADO_PROJECT`, `ADO_PAT`)
- **Properties prefix**: `firefly.plugin.ado.*`
- **Auto-config**: `AdoPluginAutoConfiguration` registers beans via `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- **REST endpoints**: `/api/ado/*` — see README.md for full endpoint list

### MCP Registry Plugin (`plugins/mcp-registry-plugin/`)

Registers external MCP servers, and groups plugin-contributed skills/MCP-server definitions into a tree.

- **Build**: `scripts/mvn.sh -C plugins/mcp-registry-plugin -B clean package`
- **Install**: `cp target/mcp-registry-plugin-1.0.1-SNAPSHOT.jar ../../plugins/`
- **Properties prefix**: `firefly.plugin.mcp-registry.*`
- **Storage**: JSON file-based registry (persisted to disk, path via `firefly.plugin.mcp-registry.store-path`)
- **Auto-config**: `McpRegistryAutoConfiguration` via `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- **External MCP server registry** (`McpRegistryController`):
  - `GET/POST /api/mcp-registry/mcps`, `GET/DELETE /api/mcp-registry/mcps/{id}`, `POST /api/mcp-registry/mcps/{id}/refresh`
  - `GET /mcp-registry` — Thymeleaf UI listing registered MCP servers and the plugin tree (below)
- **MCP plugin tree** (`McpTreeController`, `McpPluginTreeScanner`, `McpPluginConfigResolver`): any plugin JAR in `plugins/` may bundle a `META-INF/firefly/mcp-plugin.json` manifest declaring `skills` and/or `servers` it contributes (see `actuator-plugin`, `ado-plugin`, `plantuml-plugin`, and `markdown-plugin` for examples — each declares one skill + one server pointing at its own REST surface). The scanner groups these by owning plugin (id/name/version from that plugin's `plugin.properties`) into parent nodes with skills/servers as children.
  - `GET /api/mcp-registry/tree` — grouped tree: `[{pluginId, pluginName, pluginVersion, skills: [...], servers: [...]}, ...]`
  - `GET /api/mcp-registry/tree/{pluginId}/config` — that plugin's resolved `firefly.plugin.<pluginId>.*` configuration (read live off the Spring `Environment`, not just the plugin's static defaults); values whose key contains `token`/`password`/`secret`/`pat`/`key`/`credential` are masked (`****`) before being returned, since this is served over an unauthenticated local API
  - The `/mcp-registry` page renders this as an expandable tree with a "Settings" button per skill/server that fetches and displays that plugin's config

### Theme Manager (core)

Core-owned (`src/main/java/ai/firefly/theme/`), not a plugin — discovers **theme plugins** the same way `DashboardService` discovers regular plugins, and serves the active theme's CSS dynamically so switching themes needs no template rebuild.

- **`ThemeManager`**: scans `plugins/*.jar` for a bundled `META-INF/firefly/theme.css` alongside `META-INF/plugin.properties`; the built-in `default` theme (id `default`) is always present and needs no plugin. Active theme id persisted to `firefly.theme.state-path` (default `~/.firefly/theme.state`); falls back to `default` if the previously-active theme's plugin JAR is later removed.
- **`ThemeController`**:
  - `GET /api/theme` — `{activeThemeId, themes: [...]}`
  - `POST /api/theme/{id}` — activate a theme (400 if unknown)
  - `GET /api/theme/active.css` — raw CSS for the active theme; `dashboard.html` links this (`<link rel="stylesheet" href="/api/theme/active.css">`) after its own inline `<style>` block, so a theme's `:root` custom-property overrides win by cascade order without any server-side template changes
- **Theming contract**: `dashboard.html`'s inline stylesheet defines the palette as CSS custom properties (`--firefly-bg`, `--firefly-surface`, `--firefly-text`, `--firefly-text-muted`, `--firefly-border`, `--firefly-accent`, `--firefly-accent-2`, `--firefly-header-text`, `--firefly-link-list-bg`, `--firefly-link-list-bg-hover`) with the current look as defaults; a theme plugin's `theme.css` only needs to override the variables it cares about. A theme needs zero Java code — pure CSS + `plugin.properties` metadata.
- **Dashboard UI**: a "🎨 Themes" card lists all installed themes with an Activate button; activating posts to `/api/theme/{id}` and reloads.

### Midnight Theme Plugin (`plugins/midnight-theme-plugin/`)

A minimal example theme plugin proving the shape above — no Java code at all.

- **Build**: `scripts/mvn.sh -C plugins/midnight-theme-plugin -B clean package`
- **Install**: `cp target/midnight-theme-plugin-1.0.0-SNAPSHOT.jar ../../plugins/`
- **Contents**: `META-INF/plugin.properties` (id `midnight-theme`) + `META-INF/firefly/theme.css` overriding the palette to a dark scheme

### PlantUML Plugin (`plugins/plantuml-plugin/`)

Bundles the PlantUML library and renders diagram source to an image, so diagrams (like the roadmap Gantt chart above) can be authored/previewed without an external PlantUML install.

- **Build**: `scripts/mvn.sh -C plugins/plantuml-plugin -B clean package`
- **Install**: `cp target/plantuml-plugin-1.0.0-SNAPSHOT.jar ../../plugins/`
- **Properties prefix**: `firefly.plugin.plantuml.*` (`enabled`, `renderTimeoutSeconds` default 10, `maxSourceLength` default 20000)
- **Auto-config**: `PlantumlPluginAutoConfiguration`
- **REST endpoints**: `GET /api/plantuml/health`; `POST /api/plantuml/render?format=svg|png` (body: raw PlantUML source, `text/plain`) → image bytes with the matching content type, or a clean 400/JSON error for invalid/oversized input (never a stack trace) — rendering runs on a bounded worker thread so a pathological diagram can't hang the request past `renderTimeoutSeconds`
- **Web UI**: `/pages/plantuml` — textarea + debounced live SVG/PNG preview

### Markdown Plugin (`plugins/markdown-plugin/`)

Fully functional Markdown file editor, scoped to a configured root directory.

- **Build**: `scripts/mvn.sh -C plugins/markdown-plugin -B clean package`
- **Install**: `cp target/markdown-plugin-1.0.0-SNAPSHOT.jar ../../plugins/`
- **Properties prefix**: `firefly.plugin.markdown.*` (`enabled`, `rootDir` default `~/.firefly/markdown`, auto-created)
- **Auto-config**: `MarkdownPluginAutoConfiguration`
- **Path safety**: `MarkdownFileService` resolves every relative path against the root, normalizes it, requires the result to stay under the root, and additionally resolves the nearest existing ancestor's *real* path to reject symlink escapes — any traversal attempt (`../`, absolute paths) is rejected before touching the filesystem
- **REST endpoints**: `GET /api/markdown/health`, `GET /api/markdown/files` (list), `GET/PUT/DELETE /api/markdown/files/**` (read/write/delete one file), `POST /api/markdown/preview` (raw markdown → rendered HTML via flexmark, CommonMark + GFM tables)
- **Web UI**: `/pages/markdown` — file-tree sidebar, raw-markdown textarea, debounced live HTML preview, Save/New/Delete

### WebTUI Browser Plugin (`plugins/webtui-plugin/`)

A modern take on the 80s-style terminal browser (lynx/w3m): rather than degrading to text/ANSI art the way real ttys must, this drives a real headless Chromium instance (Playwright) server-side with full JS/CSS execution and serves the rendered page as an actual PNG screenshot to a normal web page — genuine image/CSS/JS-rendered browsing, not an approximation. A scoped-down single-shared-page MVP, not a full remote-desktop protocol.

- **Build**: `scripts/mvn.sh -C plugins/webtui-plugin -B clean package`
- **Install**: `cp target/webtui-plugin-1.0.0-SNAPSHOT.jar ../../plugins/`
- **Properties prefix**: `firefly.plugin.webtui.*` (`enabled`, `homepage` default `https://example.com`, `viewportWidth`/`viewportHeight` default 1280x800, `navigationTimeoutSeconds` default 15)
- **Auto-config**: `WebtuiPluginAutoConfiguration` — additionally gated by `@ConditionalOnClass(Playwright.class)`, mirroring how `ai.firefly.terminal.TerminalAutoConfiguration` only activates when `pty4j` is on the classpath
- **Graceful degradation**: `BrowserSessionService` lazily launches headless Chromium on first use; if launch fails (e.g. the slim JRE runtime image lacks Chromium's native shared libraries — no OS deps are baked into the core Docker image for this), every endpoint returns a clean `503` with `browserAvailable: false` instead of a stack trace or crash. Playwright's Java bindings aren't thread-safe, so all browser calls are pinned to one dedicated background thread.
- **REST endpoints**: `GET /api/webtui/health` (`{"plugin":"webtui","status":"ok","browserAvailable":bool}`), `POST /api/webtui/navigate` (`{"url":...}`), `GET /api/webtui/screenshot` (`image/png`), `POST /api/webtui/click` (`{"x":..,"y":..}`), `POST /api/webtui/scroll` (`{"deltaY":..}`), `POST /api/webtui/type` (`{"text":".."}`), `POST /api/webtui/back`, `POST /api/webtui/forward`
- **Web UI**: `/pages/webtui` — URL bar + Go/Back/Forward, an `<img>` showing the latest screenshot (re-polled after each action), clicks on the image translated to viewport coordinates and forwarded as `/click`, wheel events forwarded as `/scroll`
- **Note**: running this plugin in the default Docker runtime image requires Chromium's OS-level shared libraries, which aren't installed there by default (keeping the core image lean) — it works out of the box wherever those are present (e.g. this repo's dev sandbox has Chromium pre-installed for Playwright).

---

## Notes for Agents

1. **Java version**: Currently 25 (downgraded from 26 for GraalVM compatibility)
2. **Native image**: Built with `graalvm-community-25.0.2`
3. **Port**: Default server port is 17922
4. **Terminal**: The web terminal is auto-detected — it only activates when `pty4j` and Spring WebSocket are on the classpath
5. **TUI classpath**: The web terminal auto-detects `cli-plugin*.jar` in the plugins directory and launches it directly
6. **Plugin architecture**: Plugins are standalone Maven projects. Spring-based plugins use `provided` Spring Boot deps and auto-configuration imports. The CLI plugin is a standalone fat JAR.
7. **Dashboard**: The root URL (`/`) renders a Thymeleaf dashboard showing installed plugins, actuator endpoints (if plugin loaded), and quick links
