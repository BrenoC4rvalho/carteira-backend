FROM eclipse-temurin:21.0.8_9-jdk-jammy AS build
WORKDIR /workspace
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -q -DskipTests dependency:go-offline
COPY src src
COPY checkstyle.xml ./
COPY docker/HealthProbe.java docker/HealthProbe.java
RUN ./mvnw -q -DskipTests package && javac -d /workspace/health docker/HealthProbe.java

FROM eclipse-temurin:21.0.8_9-jre-jammy
WORKDIR /app
COPY --from=build /workspace/target/carteira-backend-0.1.0-SNAPSHOT.jar /app/app.jar
COPY --from=build /workspace/health /app/health
RUN groupadd --gid 10001 carteira && useradd --uid 10001 --gid 10001 --no-create-home carteira \
    && chown -R carteira:carteira /app
USER 10001:10001
EXPOSE 8080
STOPSIGNAL SIGTERM
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
