FROM maven:3.9.16-eclipse-temurin-21 AS build
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B -q -DskipTests dependency:go-offline
COPY src src
RUN ./mvnw -B -q -DskipTests package

FROM eclipse-temurin:21.0.12.1_1-jre
WORKDIR /app
RUN useradd --system --uid 10001 cc
USER cc
COPY --from=build /build/target/authority-control-center-backend-*.jar /app/app.jar
EXPOSE 8081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
