FROM eclipse-temurin:17-jdk AS build
WORKDIR /workspace
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY healthcare-contracts healthcare-contracts
COPY scheduling-service scheduling-service
COPY clinical-service clinical-service
COPY chatbot-service chatbot-service
COPY docker/HealthCheck.java docker/HealthCheck.java
ARG SERVICE
RUN --mount=type=cache,target=/root/.m2,sharing=locked chmod +x mvnw && ./mvnw -B -ntp -pl "$SERVICE" -am -DskipTests package \
    && mkdir -p /out/health \
    && cp "$SERVICE"/target/*.jar /out/application.jar \
    && javac --release 17 -d /out/health docker/HealthCheck.java

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build --chown=10001:10001 /out/application.jar application.jar
COPY --from=build --chown=10001:10001 /out/health health
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/application.jar"]
