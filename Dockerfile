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

# ---- The slicers (D115) -----------------------------------------------------
# Their makers' own builds, unpacked and otherwise as they are: see THIRD_PARTY.md, which names the same
# releases. Bambu Lab makes none for arm64, so that image has OrcaSlicer only, and the server says so.
# An AppImage is a small program with a packed folder behind it; the offset is where that begins.
FROM --platform=$BUILDPLATFORM ubuntu:24.04 AS unpack
RUN apt-get update && apt-get install -y --no-install-recommends squashfs-tools
COPY docker/slicers/run.sh /run.sh

FROM unpack AS bambu-amd64
ADD --checksum=sha256:7a94fed5e851157dd6ec18877a7657dd6d6407284c592736d3144555ed5bc04c \
    https://github.com/bambulab/BambuStudio/releases/download/v02.09.02.65/BambuStudio_ubuntu24.04-v02.09.02.65-20261208142859.AppImage /a.AppImage
RUN mkdir -p /out/bambu-studio && cd /out/bambu-studio \
 && unsquashfs -q -n -o 944632 -d app /a.AppImage && chmod -R a+rX app \
 && ln -s app/resources resources && install -m 755 /run.sh run && echo 02.09.02.65 > version

FROM unpack AS orca-amd64
ADD --checksum=sha256:9b54233d2d9bea7f670a5a80db4b4c27c8368e9f07950832caf476ea811586d6 \
    https://github.com/OrcaSlicer/OrcaSlicer/releases/download/v2.5.5/OrcaSlicer_Linux_AppImage_Ubuntu2404_V2.5.5.AppImage /a.AppImage
RUN mkdir -p /out/orca-slicer && cd /out/orca-slicer \
 && unsquashfs -q -n -o 944632 -d app /a.AppImage && chmod -R a+rX app \
 && ln -s app/resources resources && install -m 755 /run.sh run && echo 2.5.5 > version

FROM unpack AS orca-arm64
ADD --checksum=sha256:7ab490c9a528a418dfbc894c34e933bf6d0678f3277bfc2f313d81507b1c1367 \
    https://github.com/OrcaSlicer/OrcaSlicer/releases/download/v2.5.5/OrcaSlicer_Linux_AppImage_Ubuntu2404_aarch64_V2.5.5.AppImage /a.AppImage
RUN mkdir -p /out/orca-slicer && cd /out/orca-slicer \
 && unsquashfs -q -n -o 936456 -d app /a.AppImage && chmod -R a+rX app \
 && ln -s app/resources resources && install -m 755 /run.sh run && echo 2.5.5 > version

# What lets Bambu Studio draw its pictures without a graphics card.
FROM --platform=linux/amd64 ubuntu:24.04 AS shim-amd64
RUN apt-get update && apt-get install -y --no-install-recommends gcc libc6-dev libosmesa6
COPY docker/slicers/osmesa-glew.c /
RUN gcc -shared -fPIC -O2 -o /osmesa-glew.so /osmesa-glew.c -l:libOSMesa.so.8

FROM scratch AS slicers-amd64
COPY --from=orca-amd64 /out /
COPY --from=bambu-amd64 /out /
COPY --from=shim-amd64 /osmesa-glew.so /bambu-studio/osmesa-glew.so

FROM scratch AS slicers-arm64
COPY --from=orca-arm64 /out /

FROM slicers-${TARGETARCH} AS slicers

# ---- Runtime ----------------------------------------------------------------
FROM eclipse-temurin:21-jre-noble
ARG TARGETARCH

# What the slicers need, and a display for each that nobody sees: cage for Bambu Studio, xvfb for
# OrcaSlicer. tini takes in the processes they leave behind, which a JVM as the first process does not.
RUN apt-get update \
 && apt-get install -y --no-install-recommends \
      tini libgl1 libegl1 libopengl0 libsm6 libgtk-3-0t64 libwebkit2gtk-4.1-0 libgstreamer-plugins-base1.0-0 \
      xvfb xauth libgl1-mesa-dri $([ "$TARGETARCH" = amd64 ] && echo cage libosmesa6) \
 && rm -rf /var/lib/apt/lists/*
COPY --from=slicers / /opt/slicers/

RUN groupadd -g 1001 printdesk \
 && useradd -u 1001 -g 1001 -m -s /bin/bash printdesk \
 && mkdir -p /data \
 && chown -R 1001:1001 /data

COPY LICENSE THIRD_PARTY.md /usr/share/doc/printdesk/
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

ENTRYPOINT ["/usr/bin/tini", "--", "/opt/printdesk/bin/printdesk"]
