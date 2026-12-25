FROM eclipse-temurin:25-jre AS build
ARG JAR_FILE=build/libs/*-SNAPSHOT.jar
COPY ${JAR_FILE} application.jar

FROM eclipse-temurin:25-jre
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
COPY --from=build application.jar application.jar
# A start takes minutes when the whole stack starts on a small host; oms-core-2 waits for this check.
HEALTHCHECK --start-period=240s --interval=30s --timeout=5s --retries=3 \
  CMD curl -f http://localhost:8090/actuator/health || exit 1
ENTRYPOINT ["java", "-Xmx2048M", "-jar", "/application.jar"]
