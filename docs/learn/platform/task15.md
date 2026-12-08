# Task 15: App container images + Compose `apps` profile - learning note

> Task: [task15.md](../../../tasks/platform/task15.md) · Commit: not committed yet · Date: 2026-12-08

## In one minute
Until now the 4 backend apps ran only with `./mvnw spring-boot:run` on your computer. This task
puts each app in a **container**: a small, isolated Linux box with a Java runtime and the app jar.
One shared **Dockerfile** builds all 4 images, and a Compose **profile** called `apps` starts them
next to the infra (Postgres, Kafka, Redis, ...). Now one command starts the whole platform the
same way on every computer. This is also the first step towards running it on a server later.
The images are built in layers so a code change rebuilds only the small top layer, and the apps
do not run as the all-powerful `root` user.

## The big picture

```mermaid
flowchart LR
  A["./mvnw package<br/>builds 4 Boot jars"] --> B["spring-app.Dockerfile stage 1<br/>splits each jar into layers"]
  B --> C["stage 2<br/>JRE 21 image + layers, user campus"]
  C --> D["Compose profile apps<br/>core-app, registration, notification, gateway"]
  D --> E["gateway 127.0.0.1:8080<br/>the only published port"]
  E --> F["smoke.sh MODE=compose<br/>pings + container health"]
```

## The files

### `infra/docker/spring-app.Dockerfile`
- **What it does:** the recipe for an app image. The same file serves all 4 apps; the jar to use
  comes in as a **build argument** (`JAR_FILE`).
- **Why it exists:** without it there is nothing to run in a container. One shared file means one
  place to update the Java version or the security setup.
- **Key lines:**
  ```dockerfile
  ARG JRE_IMAGE=eclipse-temurin:21.0.13.1_2-jre-noble

  FROM ${JRE_IMAGE} AS extract
  ARG JAR_FILE
  COPY ${JAR_FILE} application.jar
  RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted

  FROM ${JRE_IMAGE}
  RUN groupadd --system campus && useradd --system --gid campus --no-create-home campus
  COPY --from=extract /build/extracted/dependencies/ ./
  COPY --from=extract /build/extracted/spring-boot-loader/ ./
  COPY --from=extract /build/extracted/snapshot-dependencies/ ./
  COPY --from=extract /build/extracted/application/ ./
  USER campus
  ENTRYPOINT ["java", "-jar", "application.jar"]
  ```
  - **Multi-stage build:** the first `FROM ... AS extract` stage is a temporary workspace. Only
    what the second stage copies out of it ends up in the final image.
  - **Pinned base image:** `21.0.13.1_2-jre-noble` is an exact version (Temurin JRE 21 on Ubuntu
    24.04 "noble"), not `latest`. The same Dockerfile always gives the same Java. "JRE" (only the
    runtime, no compiler) keeps the image smaller.
  - **`-Djarmode=tools ... extract --layers`:** a Spring Boot tool inside every Boot jar. It splits
    the jar into 4 folders: third-party libraries (`dependencies`), Boot's launcher
    (`spring-boot-loader`), our own `-SNAPSHOT` libraries such as shared-kernel and
    platform-starter (`snapshot-dependencies`), and the app's own classes (`application`). The
    root pom already turns layers on (`<layers><enabled>true</enabled></layers>`, from T2).
  - **One `COPY` per layer, rarely-changing first:** Docker caches each instruction. When the
    input of a `COPY` did not change, Docker reuses the old layer. Libraries rarely change; our
    code changes often. So a code change rebuilds only the last `COPY` (a few hundred KB) and
    keeps the big library layer (tens of MB).
  - **`USER campus`:** the app runs as a normal system user (uid 999), not as `root`. If someone
    breaks into the app, they get fewer rights inside the container.
- **Like in npm:** copying `package.json` and running `npm ci` before copying the source code, so
  `node_modules` stays cached. Same idea, done here with jar layers.

### `.dockerignore`
- **What it does:** says which files Docker may send to the build. Everything is excluded (`*`)
  except the 4 app jars.
- **Why it exists:** the build **context** is the repo root. Without this file, Docker would send
  the whole repo (sources, `node_modules`, `.git`, every `target/` folder) on each build: slow,
  and secrets such as `infra/.env` could leak into the build.
- **Key lines:**
  ```
  *
  !backend/core-app/target/*.jar
  ```
  `!` means "but include this". The build log shows about 31 MB sent, which is the 4 jars.

### `infra/docker-compose.yml`
- **What it does:** adds the 4 apps as services in the profile `apps`.
- **Why it exists:** one command starts infra plus apps, already wired together:
  `docker compose -f infra/docker-compose.yml --profile apps up -d --build --wait`.
  Without `--profile apps`, Compose starts only the infra, as before.
- **Key lines:**
  ```yaml
  x-spring-app: &spring-app
    profiles: ["apps"]
    deploy:
      resources:
        limits:
          memory: 512m
    healthcheck:
      test: ["CMD", "bash", "-c", "exec 3<>/dev/tcp/localhost/$${SERVER_PORT} && ... grep -q '\"status\":\"UP\"' <&3"]

  core-app:
    <<: *spring-app
    environment:
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/${POSTGRES_DB}
      SPRING_DATASOURCE_PASSWORD: ${CORE_APP_DB_PASSWORD}
      SPRING_KAFKA_BOOTSTRAP_SERVERS: kafka:29092
    depends_on:
      postgres:
        condition: service_healthy
  ```
  - **`x-` blocks and YAML anchors:** `&spring-app` names a block; `<<: *spring-app` copies it into a
    service. So the profile, the memory limit and the healthcheck are written once for 4 apps.
  - **Environment variables replace settings:** Spring Boot reads `SPRING_DATASOURCE_URL` as
    `spring.datasource.url` ("relaxed binding"). Inside the Compose network, services find each
    other by name: `postgres:5432`, `kafka:29092` (the INTERNAL Kafka listener), `redis`. The
    passwords come from `infra/.env`, like for the infra containers.
  - **No Spring profile** is active in the containers. So the `dev`-only parts (the outbox probe
    endpoints and tables from T7/T11) stay off, like in production.
  - **`depends_on` + `service_healthy`:** an app starts only after Postgres and Kafka (or Redis,
    for the gateway) report healthy.
  - **Healthcheck:** every 10 s Docker runs a small `bash` command inside the container that asks
    `GET /actuator/health` and looks for `"status":"UP"`. The JRE image has no `curl`, so it uses
    bash's built-in `/dev/tcp` network "file". `$${SERVER_PORT}` is escaped as `$$` so that
    Compose leaves it alone and bash reads the variable inside the container.
  - **Memory:** each container gets a hard limit (512 MiB, core-app 768 MiB), and
    `JAVA_TOOL_OPTIONS: -XX:MaxRAMPercentage=75` lets Java use 75% of that limit for its heap.
    Without it, Java may size the heap from the host's RAM and the container gets killed.
  - **Ports:** only the gateway is published, on `127.0.0.1:8080`. The other apps are reachable
    only inside the Compose network, through the gateway, the same as in production.
  - The gateway gets `CORE_APP_URI: http://core-app:8081` etc. These are the T13 route variables.

### `infra/smoke.sh`
- **What changed:** one line, so that `MODE=compose` works in Git Bash on Windows.
  ```bash
  ROOT="$(cd "$(dirname "$0")/.." && (pwd -W 2>/dev/null || pwd))"
  ```
- **Why:** the script turns off Git Bash's path rewriting (`MSYS_NO_PATHCONV=1`). Then `docker`
  got the path `/c/Smart Campus/...`, which Windows does not understand, so every container
  looked "not running". `pwd -W` gives `C:/Smart Campus`. `replay.sh` (T12) already does this.

### `infra/.env.example`
- **What changed:** a short note that the `apps` profile uses the per-service database passwords
  that are already there. Nothing new to set.

### `SPEC-platform.md`, `tasks/todo.md`, `tasks/plan.md`, `tasks/platform/task15.md`
- **What changed:** K1 is ticked, with the measured memory and the image version. T15 is ticked.

## Decisions and why
- **Temurin `21.0.13.1_2-jre-noble`.** The newest Java 21 JRE tag on Docker Hub when the task ran.
  It is an exact version, as the task asks.
- **Spring Boot's own layer tool, not a hand-made jar split.** It is the method in the Spring Boot
  docs, and it knows which jars are snapshots.
- **Healthcheck in Compose, not in the Dockerfile.** It needs each app's port. Compose knows the
  port (`SERVER_PORT`); a Dockerfile `HEALTHCHECK` would have to hard-code it.
- **No Spring profile in containers.** Containers act like production; dev-only probes stay off.
- **Memory limits 512 MiB / 768 MiB.** Measured use at idle is about 210-300 MiB per app, so the
  limits leave room for load. core-app gets more because all future modules live in it.
- **Context = repo root, filtered by `.dockerignore`.** One Dockerfile for all apps needs one
  common context; the ignore file keeps it to the jars.

## Problems we hit
- **Port 6379 was taken.** Another project's container (`lab-redis-1`) published Redis on 6379,
  so the Compose Redis could not start, and the gateway (which needs Redis) could not start
  either. You stopped that container, and then it worked.
- **"unhealthy" apps that were actually up.** The first healthcheck used `CMD-SHELL`, which runs
  `/bin/sh`. On Ubuntu, `/bin/sh` is `dash`, and `dash` has no `/dev/tcp` (that is a bash feature).
  The log said `cannot create /dev/tcp/localhost/8082: Directory nonexistent`, while the same
  request run with bash inside the container returned `"status":"UP"`. Fix: `["CMD", "bash", "-c", ...]`.
- **`smoke.sh` saw no containers** although `docker compose ps` showed them healthy: the
  Windows path problem described above.
- **The snapshot layer was rebuilt once.** After building only core-app (`-pl backend/core-app`),
  Maven took shared-kernel and platform-starter from `~/.m2`. Those are other jar files than the
  ones in the image, so the `snapshot-dependencies` layer changed. With the full
  `./mvnw package` (as the task says), only the `application` layer was rebuilt.
- **Side finding, not fixed:** `./mvnw package -DskipTests` still runs the unit tests. The root
  pom sets surefire's `skipTests` to `${skipUTs}`, and that setting wins over `-DskipTests`. The
  build still works, only slower.

## How we checked it works
- RED: before the change, `MODE=compose bash infra/smoke.sh` → 7 checks FAILED, exit 1.
- `./mvnw package -DskipTests`, then
  `docker compose -f infra/docker-compose.yml --profile apps up -d --build --wait` → exit 0, and the
  4 apps showed `healthy`.
- `MODE=compose bash infra/smoke.sh` → 3 pings `ok`, 4 containers `healthy`, exit 0.
- `docker compose ... stop notification-service` → smoke.sh showed 2 FAIL lines (503 through the
  gateway, container not running) and exit 1.
- `docker compose ... exec <app> id -u` → `999` (`campus`) for all 4 apps.
- Layer cache: one line of core-app code changed (same behavior), then full `./mvnw package` and
  `docker compose ... build --progress plain core-app` → steps 4/7, 5/7 and 6/7 (`dependencies`,
  `spring-boot-loader`, `snapshot-dependencies`) said `CACHED`; only 7/7 (`application`) ran. The
  change was then undone and the images rebuilt.
- `docker stats --no-stream` → core-app 304 MiB / 768 MiB, gateway 232 MiB, registration-service
  233 MiB, notification-service 214 MiB (each / 512 MiB). About 980 MiB in total.

## Words to know
| Word | Meaning in simple words |
|---|---|
| Container | An isolated box that runs one program with its own files, using the host's Linux kernel. |
| Image | The read-only template a container starts from, built from a Dockerfile. |
| Dockerfile | The recipe for an image: which base to start from, what to copy, what to run. |
| Layer | One step of an image. Docker stores and caches each layer separately. |
| Multi-stage build | A Dockerfile with several `FROM`s; only the last stage becomes the image. |
| Build context | The files Docker sends to the builder. `.dockerignore` filters them. |
| JRE | Java Runtime Environment: enough to run Java, without the compiler. |
| Compose profile | A label on services; they start only when that profile is asked for. |
| Healthcheck | A command Docker runs again and again to see if the app inside works. |
| Non-root user | A normal user with limited rights, instead of the admin user `root`. |
| YAML anchor | `&name` marks a block, `*name` / `<<: *name` reuses it. |

## Test yourself
1. Why does the Dockerfile copy the `dependencies` layer before the `application` layer?
2. Why is only the gateway's port published?
3. What would go wrong without `-XX:MaxRAMPercentage` and a memory limit?
4. Why did the first healthcheck fail although the app answered `UP`?
5. Why does `.dockerignore` start with `*`?

<details>
<summary>Answers</summary>

1. Docker caches layers in order: once one layer changes, every layer after it is rebuilt.
   Libraries change rarely and are big; our code changes often and is small. Putting the code last
   means a code change rebuilds only a small layer.
2. Clients must go through the gateway, which does routing, problem JSON and rate limiting. If the
   apps' ports were published, a client could skip all of that.
3. Java could size its heap from the host's memory and grow beyond what the container may use.
   Docker (the kernel) then kills the container ("OOM killed").
4. `CMD-SHELL` runs `/bin/sh`, which is `dash` on Ubuntu, and only bash has `/dev/tcp`. So the check
   itself failed, not the app.
5. "Allow nothing, then list what is needed" is safer than listing what to exclude. A new folder
   or a secret file is then never sent by accident.
</details>

## Learn more
- [Spring Boot: efficient container images](https://docs.spring.io/spring-boot/reference/packaging/container-images/efficient-images.html) - layered jars and the `jarmode=tools extract` command.
- [Spring Boot: Dockerfiles](https://docs.spring.io/spring-boot/reference/packaging/container-images/dockerfiles.html) - the official multi-stage Dockerfile this one follows.
- [Docker: multi-stage builds](https://docs.docker.com/build/building/multi-stage/) - `FROM ... AS`, `COPY --from`.
- [Docker: build cache](https://docs.docker.com/build/cache/) - when a layer is reused and when it is rebuilt.
- [Docker: .dockerignore](https://docs.docker.com/build/concepts/context/#dockerignore-files) - the build context and how to filter it.
- [Docker Compose: profiles](https://docs.docker.com/compose/how-tos/profiles/) - starting services only on request.
- [Docker Compose: healthcheck](https://docs.docker.com/reference/compose-file/services/#healthcheck) - `test`, `CMD` vs `CMD-SHELL`, intervals.
- [Docker Compose: fragments and extensions](https://docs.docker.com/reference/compose-file/fragments/) - `x-` blocks and YAML anchors.
- [Eclipse Temurin images](https://hub.docker.com/_/eclipse-temurin) - the tags of the Java base image.
