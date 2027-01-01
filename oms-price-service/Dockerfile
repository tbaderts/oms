FROM eclipse-temurin:25-jre-alpine AS build
COPY build/libs/application.jar application.jar

FROM eclipse-temurin:25-jre-alpine
WORKDIR /app
COPY --from=build application.jar app.jar
# The instrument list, learned closes and operator end-of-day files (a volume in docker-compose).
ENV PRICE_DATA_DIR=/data
VOLUME /data
EXPOSE 8098
HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
  CMD wget -qO- http://localhost:8098/actuator/health || exit 1
ENTRYPOINT ["java", "-jar", "app.jar"]
