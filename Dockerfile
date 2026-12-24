# Run ./mvnw package first.
FROM eclipse-temurin:25-jre
WORKDIR /app
COPY target/pixel-canvas-0.0.1-SNAPSHOT.jar app.jar
USER 1000
ENTRYPOINT ["java", "-jar", "app.jar"]
