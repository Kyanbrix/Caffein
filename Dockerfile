# GraalVM 25: native-maven-plugin 1.1.x ships reachability metadata in a schema GraalVM 21 can't read.
# The code is still compiled for Java 21 (maven.compiler.source/target in pom.xml).
FROM ghcr.io/graalvm/native-image-community:25 AS base

# The GraalVM image has no Maven, so borrow it from the official Maven image.
COPY --from=maven:3.9-eclipse-temurin-21 /usr/share/maven /usr/share/maven
RUN ln -s /usr/share/maven/bin/mvn /usr/bin/mvn

WORKDIR /app

COPY pom.xml .
RUN mvn -Pnative -B dependency:go-offline

COPY src ./src


# Plain shaded jar (target/Caffeine.jar), shared by the tracing agent and the JVM fallback.
FROM base AS jar

RUN mvn -B -DskipTests package


# Tracing agent: runs the plain jar on the JVM and records every reflection, resource and proxy use
# into the mounted metadata folder. Start it with: docker compose --profile agent up --build native-agent
FROM jar AS agent

# Java2D (leveling cards) needs freetype and fonts on the JVM too.
RUN microdnf install -y freetype fontconfig dejavu-sans-fonts && microdnf clean all

# The GraalVM image's entrypoint is native-image itself, so replace it rather than just setting CMD.
ENTRYPOINT ["java", \
     "-agentlib:native-image-agent=config-merge-dir=/metadata,config-write-period-secs=30,config-write-initial-delay-secs=15", \
     "-jar", "target/Caffeine.jar"]
CMD []


# Native executable (target/caffeine), built after the shaded jar in the same run. Needs ~8 GB of Docker memory.
FROM base AS builder

RUN mvn -Pnative -B -DskipTests package


# JVM fallback: the same bot as a plain jar on a regular JVM, for when the native build breaks
# (for example a MissingReflectionRegistrationError). No native build, so it builds in about a minute.
# Start it with: docker compose --profile jvm up --build discord-bot-jvm
FROM eclipse-temurin:21-jre AS jvm

WORKDIR /app

# freetype/fontconfig and a font for Java2D (leveling cards).
RUN apt-get update && \
    apt-get install -y --no-install-recommends libfreetype6 fontconfig fonts-dejavu-core && \
    rm -rf /var/lib/apt/lists/*

RUN groupadd -r botgroup && useradd -r -g botgroup botuser

COPY --from=jar --chown=botuser:botgroup /app/target/Caffeine.jar ./Caffeine.jar

USER botuser

# Tuned for low memory: Serial GC, a 256 MB heap, C1 only, small code cache and thread stacks.
# Override with JAVA_OPTS in compose; exec keeps java as PID 1 so it gets the stop signal.
ENV JAVA_OPTS="-XX:+UseSerialGC -Xmx256m -Xss512k -XX:MaxMetaspaceSize=192m -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=48m"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar Caffeine.jar"]


# Runtime (the default target)
FROM debian:bookworm-slim AS runner

WORKDIR /app

# zlib is linked by the native executable; freetype/fontconfig are needed by Java2D (leveling cards).
RUN apt-get update && \
    apt-get install -y --no-install-recommends ca-certificates zlib1g libfreetype6 libfontconfig1 fonts-dejavu-core && \
    rm -rf /var/lib/apt/lists/*

RUN groupadd -r botgroup && useradd -r -g botgroup botuser

COPY --from=builder --chown=botuser:botgroup /app/target/caffeine ./caffeine
# AWT/Java2D support ships as shared libraries next to the executable (libawt.so, libfontmanager.so, ...).
COPY --from=builder --chown=botuser:botgroup /app/target/*.so ./

USER botuser

# Without -Xmx a native image lets its heap grow to a share of the host's RAM. 256 MB leaves room
# for the in-memory MP4 downloads (/video) and 25 MB audio uploads (/transcribe).
# Override with NATIVE_OPTS in compose; exec keeps the bot as PID 1 so it gets the stop signal.
ENV NATIVE_OPTS="-Xmx256m"
ENTRYPOINT ["sh", "-c", "exec ./caffeine $NATIVE_OPTS"]
