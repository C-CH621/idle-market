# syntax=docker/dockerfile:1
FROM --platform=linux/amd64 maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml ./
COPY services/common/pom.xml services/common/pom.xml
COPY services/identity/pom.xml services/identity/pom.xml
COPY services/trade/pom.xml services/trade/pom.xml
COPY services/ai/pom.xml services/ai/pom.xml
COPY services/common/src services/common/src
COPY services/trade/src services/trade/src
# Maven embeds these classpath resources in the executable JAR; no host data mount is needed.
COPY data/catalog.json data/mock-prices.csv data/mock-prices-metadata.json data/
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -pl services/trade -am verify

FROM --platform=linux/amd64 eclipse-temurin:21-jre-jammy AS runtime
WORKDIR /app
COPY --from=build --chown=10001:10001 /workspace/services/trade/target/trade-*.jar /app/app.jar
COPY --chown=10001:10001 scripts/container-health.sh /app/healthcheck.sh
COPY --chown=10001:10001 scripts/container-samples.sh /app/samples.sh
USER 10001:10001
EXPOSE 18082
ENTRYPOINT ["java", "-Dfile.encoding=UTF-8", "-jar", "/app/app.jar"]
