# syntax=docker/dockerfile:1
# Multi-stage build for order-service (Boot 3.5, Java 21).
# Alternative with no Dockerfile at all: ./mvnw spring-boot:build-image (Cloud Native Buildpacks).
# Stage order matters for layer caching: things that change rarely (dependencies) go in lower layers,
# so a code-only change re-pushes a few hundred KB instead of the whole ~100 MB of jars.

############################
# 1) Build: compile + test-free package
############################
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace
# Copy only the build descriptors first: the dependency download layer is cached until pom.xml changes.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B dependency:go-offline
COPY src/ src/
# Tests run in CI before this step (they need Docker for Testcontainers), hence -DskipTests here.
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B package -DskipTests \
    && cp target/order-service-*.jar /workspace/application.jar

############################
# 2) Extract the jar into layers + CDS training run
############################
FROM eclipse-temurin:21-jdk AS extract
WORKDIR /builder
COPY --from=build /workspace/application.jar application.jar
# Boot 3.3+ "tools" jar mode. --layers splits into dependencies / spring-boot-loader /
# snapshot-dependencies / application directories (layers.idx); the extracted form also starts
# faster than the nested fat jar and is required for CDS / the AOT cache.
RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted

# CDS training run: start the context up to refresh, then exit and dump loaded classes.
# spring.context.exit=onRefresh stops before lifecycle beans start (no web server, no Kafka consumers),
# but bean creation still happens, so anything that talks to infrastructure DURING refresh must be off.
# Verify these switches for your own app (Flyway and Hibernate metadata access are the usual suspects).
# On Java 25+ use the AOT cache instead: -XX:AOTCacheOutput=app.aot (Boot docs: "AOT Cache").
WORKDIR /builder/training
RUN cp -r ../extracted/dependencies/. ./ \
 && cp -r ../extracted/spring-boot-loader/. ./ \
 && cp -r ../extracted/snapshot-dependencies/. ./ \
 && cp -r ../extracted/application/. ./ \
 && java -XX:ArchiveClassesAtExit=application.jsa \
        -Dspring.context.exit=onRefresh \
        -Dspring.flyway.enabled=false \
        -Dspring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect \
        -Dspring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false \
        -Dspring.jpa.hibernate.ddl-auto=none \
        -jar application.jar

############################
# 3) Runtime: JRE only, non-root, layers copied least- to most-frequently changing
############################
FROM eclipse-temurin:21-jre
RUN groupadd --system app && useradd --system --gid app --no-create-home app
WORKDIR /application
COPY --from=extract /builder/extracted/dependencies/ ./
COPY --from=extract /builder/extracted/spring-boot-loader/ ./
COPY --from=extract /builder/extracted/snapshot-dependencies/ ./
COPY --from=extract /builder/extracted/application/ ./
COPY --from=extract /builder/training/application.jsa ./
USER app
EXPOSE 8080 8081

# JVM memory in containers: the JVM reads the cgroup limit. Size the heap as a PERCENTAGE of it and
# leave room for non-heap memory (metaspace, code cache, thread stacks, direct buffers, GC structures).
# 75% is a common starting point; tune with NMT (-XX:NativeMemoryTracking=summary) under real load.
# ExitOnOutOfMemoryError: crash fast so the orchestrator restarts us, instead of limping on.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError -XX:SharedArchiveFile=application.jsa -Xlog:cds=off"

# exec form: java is PID 1 and receives SIGTERM directly -> Boot graceful shutdown runs.
ENTRYPOINT ["java", "-jar", "application.jar"]
