# The control plane's image (ADR 0045): built with Maven, run from Spring Boot's layered jar on Eclipse Temurin's JRE,
# on a base with no shell and no package manager. It runs as 10001 on a read-only root (the chart mounts a tmpfs at
# /tmp, Tomcat's and the JVM's scratch), and sizes its heap from the container's memory limit.
#
#   docker build -f control-plane/Dockerfile -t idleo-control-plane .     (from the repository root: the build reads
#                                                                           proto/, templates/ and api/ too)
#
# There's no HEALTHCHECK: without a shell or an HTTP client in the image, one would start a second JVM every few
# seconds. Kubernetes' probes on /actuator/health/liveness and /readiness are the health check (deploy/helm/idleo).

# The build: Temurin's JDK 25 with the Maven release ./mvnw pins (.mvn/wrapper/maven-wrapper.properties; the pom's
# enforcer refuses any other).
# What the build already has of Maven's repository: nothing, unless a build passes its own as the context
# maven-repository (scripts/k8s/up.sh on a runner, from GitHub's cache), so that it asks Maven Central only for what
# that lacks. The image is the same either way.
FROM scratch AS maven-repository

FROM maven:3.10.0-eclipse-temurin-25-noble@sha256:a5e81a8c9b3ff0e745d8f208d9733ad542cf7d9c83d29fd79b4a5f2467274746 AS build
WORKDIR /src/control-plane
COPY control-plane/pom.xml ./
# Dependencies first, in their own cached step, so a source change doesn't download them again.
RUN --mount=type=cache,target=/root/.m2 --mount=type=bind,from=maven-repository,target=/seed \
    mkdir -p /root/.m2/repository && cp -an /seed/. /root/.m2/repository/ \
    && mvn -B -q dependency:go-offline -DexcludeReactor=true
COPY proto /src/proto
COPY templates/catalog.yaml /src/templates/catalog.yaml
COPY locales /src/locales
COPY api/endings.json api/cuda-drivers.json api/gpu-classes.json api/gpu-speeds.json api/internet-sites.json /src/api/
COPY control-plane/src src
# The tests run in CI's control-plane workflow, not here.
RUN --mount=type=cache,target=/root/.m2 mvn -B -q package -Dmaven.test.skip=true -Djacoco.skip=true \
    && java -Djarmode=tools -jar target/control-plane-*.jar extract --layers --destination /layers \
    && mv /layers/application/control-plane-*.jar /layers/application/control-plane.jar

FROM eclipse-temurin:25.0.5_8-jre-noble@sha256:a98128a57de944a72bd31fbc79b898edd5a5864d3652071d5bbd2160ab7d7dce AS jre

# glibc, CA certificates and time zones, and nothing else: no shell, no package manager, and none of the libraries the
# JRE doesn't use. Measured on 25.0.5+8: every library in Temurin's JRE needs only glibc (libc, libdl, libm, libpthread,
# librt), libzip.so carries its own zlib, the one native library in the app (Netty's epoll) needs only glibc, and a run
# under LD_DEBUG loads no libz, libssl, libstdc++ or libgcc_s. So distroless's cc image's zlib1g, OpenSSL, libzstd and
# libstdc++ were only ever findings for the scanner. The JRE's own text layout (AWT's HarfBuzz, which shapes the PDFs' Indian
# and Arabic letters) runs here without fontconfig or a system font: PdfText gives it its faces from the jar. A new native
# dependency is checked the same way before it ships.
FROM gcr.io/distroless/base-nossl-debian13:nonroot@sha256:a6d287ece9070d33e24682f426e24c95f3ee30ca5a5ffc0826d6be87aba0441b
ARG VERSION=development
ARG REVISION=unknown
LABEL org.opencontainers.image.title="idleo-control-plane" \
      org.opencontainers.image.description="IdleO's control plane" \
      org.opencontainers.image.source="https://github.com/GaMeBoY-21/IdleO" \
      org.opencontainers.image.licenses="LicenseRef-IdleO-All-Rights-Reserved" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.revision="${REVISION}"
COPY --from=jre /opt/java/openjdk /opt/java/openjdk
WORKDIR /app
# Least-changing layer first: a release that changes only our code ships one small layer.
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
USER 10001:10001
ENV JAVA_HOME=/opt/java/openjdk IDLEO_RELEASE=${VERSION}
# The web API, the agents' gRPC port and the scanner's internal API.
EXPOSE 8080 9443 8095
# The heap is half the container's limit, and Netty's direct buffers at most 200 MB: the rest is metaspace, code and threads
# (measured under load, docs/reference/capacity.md). G1 by name, because in a container under 1.8 GB the JVM picks the serial
# collector, which stops every agent's stream for its whole collection. glibc keeps two arenas of freed memory, not eight a core.
# Out of memory, the JVM exits and Kubernetes restarts it, instead of limping on.
ENV MALLOC_ARENA_MAX=2
ENTRYPOINT ["/opt/java/openjdk/bin/java", "-XX:MaxRAMPercentage=50", "-XX:MaxDirectMemorySize=200m", "-XX:+UseG1GC", "-XX:+UseCompactObjectHeaders", "-XX:+ExitOnOutOfMemoryError", "-Djava.io.tmpdir=/tmp"]
# The control plane. The chart's migration Job runs `-cp /app/control-plane.jar com.idleo.migration.DatabaseMigration`
# instead, and an operator command `-jar /app/control-plane.jar <command>` on the ops profile.
CMD ["-jar", "/app/control-plane.jar"]
