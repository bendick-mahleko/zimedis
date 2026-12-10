FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY src src
RUN mvn -B -DskipTests package
FROM eclipse-temurin:21-jre
RUN groupadd -r zimedis && useradd -r -g zimedis zimedis
WORKDIR /app
COPY --from=build /build/target/core-*.jar /app/app.jar
USER zimedis
EXPOSE 8080
ENTRYPOINT ["java","-jar","/app/app.jar"]
