# ai.md

Guidance for AI agents working in this repository. LLM and agent settings: `ai/llm.env.example` (values in the untracked `ai/llm.env`).

## Project

Firefly — Spring Boot app, plugin-based architecture. Core always-on: web dashboard (Thymeleaf), web terminal (xterm.js + pty4j over WebSocket), Swagger/OpenAPI. Optional features ship as separate Maven modules under `plugins/`, built independently and loaded at runtime via Spring Boot's `PropertiesLauncher` (drop JAR in `plugins/`, app picks it up off classpath — no rebuild of core app needed).

See `AGENTS.md` for full roadmap, CI/Docker Compose profile mapping, and per-plugin build/install/config instructions — don't duplicate that here, read it directly when touching plugins or compose profiles.

## Commands

**Build, test and run only through Docker, using the scripts in `scripts/`.** The host needs only Docker. Never call a bare `./mvnw`, `mvn` or `java` on the host, even if a JDK is installed there (for example through asdf): it may not match the pinned toolchain, and results won't match CI. The scripts build and run inside the same pinned images that CI uses (`.docker/maven/Dockerfile` for builds, `eclipse-temurin:25-jre` for running).

```bash
# Maven, any goal, any module (builds the image on first use)
scripts/mvn.sh -B -V clean verify                                  # core app: build, tests, coverage gate
scripts/mvn.sh -C plugins/ado-plugin -B clean verify               # one plugin
scripts/mvn.sh -B test -Dtest=FireflyApplicationTests#contextLoads # single test

# Whole project
scripts/build.sh                     # core app + all plugins, then stage plugin JARs into plugins/
scripts/run.sh                       # build if no plugin JARs are staged, then `docker compose up app --build`
scripts/run-app.sh start --plugins   # run the built jar in the JRE image (localhost:17922); also logs | stop
scripts/quality.sh coverage          # JaCoCo across every module
scripts/quality.sh mutation          # PIT mutation testing
scripts/check-plugin-completeness.sh # README / plugin.properties / tests per plugin
```

Docker Compose profiles mirror the CI stages, and the scripts above call them where needed:

```bash
docker compose --profile build run --rm app-build                       # CI "Build App"
docker compose --profile build run --rm plugin-build                    # CI "Build Plugins"
docker compose --profile verify up app verify                           # CI "Run App"
docker compose --profile plugin up app verify-plugin                    # CI "Run App with Plugin"
docker compose --profile showcase up app-all-plugins showcase --build   # all plugins baked in, smoke-tested together
docker compose --profile native run --rm native-build                   # GraalVM native image
```

Each plugin is its own Maven project under `plugins/<name>-plugin/`. Build one with `scripts/mvn.sh -C plugins/<name>-plugin -B clean package`, then copy its JAR into `plugins/` (`scripts/build.sh` does this for all of them) so the running app picks it up.

`FIREFLY_LOCAL=1` makes `scripts/mvn.sh` use the host's `mvn`. That is an unsupported escape hatch, so don't use it unless the user asks.

App listens on port **17922** (not Spring Boot's default 8080) — set in `application.yaml` and mirrored via `SERVER_PORT` in Docker Compose. Full profile-to-CI mapping is in `AGENTS.md`.

## Architecture

- **Java 25** (downgraded from 26 for GraalVM compatibility), Spring Boot 4.0.6, `spring-boot-starter-webmvc` + `spring-boot-starter-restclient` (no WebClient/RestTemplate).
- Base package `ai.firefly`; entry point `FireflyApplication`.
- **Plugins are independent Maven projects**, not modules of the root `pom.xml`. Each builds its own JAR with its own `pom.xml` under `plugins/<name>-plugin/`. They are *not* on the compile classpath of the core app — discovery happens at runtime by scanning the `plugins/` directory.
- Two plugin shapes:
  - **Spring auto-config plugins** (`actuator-plugin`, `ado-plugin`): declare Spring Boot as `provided`, register via `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`, gated by `@ConditionalOnProperty(prefix = "firefly.plugin.<name>", name = "enabled", matchIfMissing = true)`. Each carries a `META-INF/plugin.properties` (id/name/version/description/author) that `DashboardService.readPluginMetadata` reads to list it on the dashboard.
  - **Standalone CLI plugin** (`cli-plugin`): a self-contained fat JAR (TamboUI + jline3 + picocli), not Spring-managed. `TerminalService.findCliPluginJar()` auto-detects `cli-plugin*.jar` in the plugins directory and launches it as the PTY's child process — this is how the web terminal at `/terminal` gets a TUI to run.
- **Terminal component** (`ai.firefly.terminal`): `TerminalAutoConfiguration` is itself conditional — `@ConditionalOnClass(PtyProcess.class)` + `@ConditionalOnProperty(firefly.terminal.enabled)` — so it only activates when `pty4j` and Spring WebSocket are present. `TerminalWebSocketHandler` bridges the WebSocket to a `TerminalService.PtySession`, which spawns the PTY process and streams stdout via a virtual thread.
- **Dashboard** (`ai.firefly.dashboard`): root `/` renders `templates/dashboard.html`, listing installed plugins (scanned from `plugins/*.jar` metadata) and, if the actuator plugin is loaded, fetches `/actuator` endpoints via `RestClient` to surface them.
- `compose.yaml` defines profile-gated services (`build`, `verify`/`test`, `plugin`, `showcase`) that mirror the GitHub Actions workflows in `.github/workflows/`; check that file before assuming a `docker compose` invocation needs flags not already encoded in a profile.
- `TestcontainersConfiguration` (`src/test`) is currently an empty shared `@TestConfiguration` — no infra containers (DB/queue/cache) are wired up yet; add bean definitions there if/when persistence or messaging lands.
- `graphify-out/` and `app.log` are generated artifacts, not source — ignore when reasoning about architecture.
