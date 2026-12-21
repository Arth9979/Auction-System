
# One Dockerfile for all three services. Pick the service with a build argument:
#   docker build --build-arg SERVICE=auction-service -t auction-system/auction-service .
# The build context is the repository root, because every service needs the shared Gradle files and :proto.

# ---------- stage 1: build the jar (JDK + Gradle; thrown away afterwards) ----------
FROM eclipse-temurin:21-jdk AS build
ARG SERVICE
WORKDIR /src

# The Gradle wrapper and build files. settings.gradle.kts includes all four modules, and Gradle refuses
# to start if an included module's folder is missing, so every module's build file is copied.
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle gradle
COPY auction-service/build.gradle.kts auction-service/
COPY wallet-service/build.gradle.kts wallet-service/
COPY gateway-service/build.gradle.kts gateway-service/
# Sources: the shared :proto module, and only the service being built.
COPY proto proto
COPY ${SERVICE}/src ${SERVICE}/src

# bootJar = the runnable jar. Tests are not run here: they run on your machine (and later in CI).
# --mount=type=cache keeps Gradle's download folder between builds (outside the image), so Gradle itself
# and the libraries are downloaded once, not on every build. sharing=locked: when Compose builds the three
# images in parallel, they take turns with that folder (Gradle cannot share it between running builds).
RUN --mount=type=cache,target=/root/.gradle,sharing=locked ./gradlew :${SERVICE}:bootJar --no-daemon -q \
 && cp ${SERVICE}/build/libs/${SERVICE}-*[0-9].jar /app.jar

# Split the jar into layers (libraries / Spring Boot loader / our code), so an image rebuilt after a
# code change shares the big, unchanged library layer with the previous image.
WORKDIR /extract
RUN java -Djarmode=tools -jar /app.jar extract --layers --launcher --destination .

# ---------- stage 2: what actually runs (JRE only, no JDK, no Gradle, no sources) ----------
FROM eclipse-temurin:21-jre
# Never run as root inside the container.
RUN useradd --system --uid 10001 app
USER app
WORKDIR /app

# Least-often-changing layers first.
COPY --from=build /extract/dependencies/ ./
COPY --from=build /extract/spring-boot-loader/ ./
COPY --from=build /extract/snapshot-dependencies/ ./
COPY --from=build /extract/application/ ./

# The JVM sizes its heap from the container's memory limit; use 75% of it (default is only 25%).
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
# Exec form (a JSON list): java runs as PID 1 and receives SIGTERM directly on "docker stop".
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
