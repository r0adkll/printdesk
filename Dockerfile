# syntax=docker/dockerfile:1

# ---- Build the web app ------------------------------------------------------
# Its types are generated from docs/openapi.json, so that file comes along.
FROM --platform=$BUILDPLATFORM node:22-alpine AS web
WORKDIR /src/web
COPY web/package.json web/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-fund --no-audit
COPY docs/openapi.json /src/docs/openapi.json
COPY web ./
RUN npm run build

# ---- Build the server -------------------------------------------------------
# Runs on the builder's own architecture: the output is JVM bytecode, the same for every target.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-noble AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
COPY shared ./shared
COPY server ./server
# Gradle configures every module the settings file names, so their folders must exist even
# though only the server is built here.
COPY cli ./cli
COPY desktop ./desktop
COPY --from=web /src/web/dist ./web/dist
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon --console=plain :server:installDist

# ---- Runtime ----------------------------------------------------------------
FROM eclipse-temurin:21-jre-noble

RUN groupadd -g 1001 printdesk \
 && useradd -u 1001 -g 1001 -m -s /bin/bash printdesk \
 && mkdir -p /data \
 && chown -R 1001:1001 /data

COPY --from=build /src/server/build/install/printdesk /opt/printdesk
# `podman exec printdesk printdesk create-token <name>` makes the first API token
RUN ln -s /opt/printdesk/bin/printdesk /usr/local/bin/printdesk

ENV LANG=C.UTF-8 \
    LC_ALL=C.UTF-8 \
    PRINTDESK_PORT=8080 \
    PRINTDESK_DATA_DIR=/data

USER 1001:1001
VOLUME ["/data"]
EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=20s \
  CMD curl -fsS http://127.0.0.1:8080/healthz || exit 1

ENTRYPOINT ["/opt/printdesk/bin/printdesk"]
