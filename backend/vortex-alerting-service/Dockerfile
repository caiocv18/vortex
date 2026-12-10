# 1) Build: JDK 27 and the module's Maven Wrapper (Maven 3.10.0). The Kotlin compiler targets Java 25
# bytecode (kotlin.compiler.jvmTarget in pom.xml, ADR 0013); the jar runs on the JRE 27 below.
# The stage runs on the builder's own platform: the jar is the same for every target
FROM --platform=$BUILDPLATFORM eclipse-temurin:27-jdk AS build

# The wrapper unpacks Maven with unzip, which this image lacks (see the app's Dockerfile)
RUN apt-get update \
    && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends unzip \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

# Optional base URL for the wrapper's Maven download (images.yml passes Google's mirror of Maven Central).
# The zip is still checked against distributionSha256Sum; empty keeps repo.maven.apache.org
ARG MVNW_REPOURL

# The wrapper and pom.xml first, so the dependencies stay in their own cached layer
COPY mvnw ./
COPY .mvn ./.mvn
COPY pom.xml .
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline

# Sources, then the jar (ktlint and tests run in CI, not in the image build)
COPY src ./src
RUN ./mvnw -B -q clean package -DskipTests -Dktlint.skip=true

# 2) Runtime: only the JRE 27 (Alpine) and the jar, with no RUN step
FROM eclipse-temurin:27-jre-alpine AS runtime

WORKDIR /app
COPY --from=build /app/target/*.jar app.jar

# Light-mode flags by default (override JAVA_OPTS to change them)
ENV MALLOC_ARENA_MAX=2 \
    JAVA_OPTS="-XX:+UseSerialGC -Xss512k -XX:ReservedCodeCacheSize=48m -XX:MaxMetaspaceSize=160m -Xmx192m"

EXPOSE 8082
USER 185
ENTRYPOINT ["/bin/sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar \"$@\"", "--"]
