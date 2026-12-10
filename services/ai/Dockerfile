# syntax=docker/dockerfile:1
FROM --platform=linux/amd64 maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml ./
COPY services/common/pom.xml services/common/pom.xml
COPY services/identity/pom.xml services/identity/pom.xml
COPY services/trade/pom.xml services/trade/pom.xml
COPY services/ai/pom.xml services/ai/pom.xml
COPY services/common/src services/common/src
COPY services/ai/src services/ai/src
COPY data/catalog.json data/catalog.json
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -pl services/ai -am verify

FROM --platform=linux/amd64 eclipse-temurin:21-jre-jammy AS runtime
WORKDIR /app
COPY --from=build --chown=10001:10001 /workspace/services/ai/target/ai-*.jar /app/app.jar
COPY --chown=10001:10001 scripts/container-health.sh /app/healthcheck.sh
USER 10001:10001
EXPOSE 18083
ENTRYPOINT ["java", "-Dfile.encoding=UTF-8", "-jar", "/app/app.jar"]
