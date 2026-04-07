# JDK + Maven so patch compile validation (mvn compile) can run inside the container
FROM maven:3.9.9-eclipse-temurin-21-alpine
WORKDIR /app
COPY target/*.jar app.jar
EXPOSE 8090
ENTRYPOINT ["java", "-jar", "app.jar"]
