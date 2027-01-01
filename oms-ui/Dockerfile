# oms-ui includes oms-contracts, which generates the market data API's models (SPEC-0072). The
# contracts arrive as the named build context "oms-contracts" (docker-compose additional_contexts).
FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace/oms-ui
COPY --from=oms-contracts . /workspace/oms-contracts
COPY . .
# gradlew may be checked out with CRLF on Windows; Linux sh needs LF
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew \
    && ./gradlew bootJar --no-daemon \
    && cp build/libs/application.jar /application.jar

FROM eclipse-temurin:25-jre
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
COPY --from=build /application.jar application.jar
HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
  CMD curl -f http://localhost:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-Xmx512M", "-jar", "/application.jar"]
