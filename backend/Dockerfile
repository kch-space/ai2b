FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml ./
COPY src/main ./src/main
RUN mvn -B -ntp -Dmaven.test.skip=true package \
    && cp target/crypto-intelligence-backend-*.jar /build/ai2b.jar

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S ai2b && adduser -S -G ai2b ai2b
WORKDIR /app
COPY --from=build --chown=ai2b:ai2b /build/ai2b.jar ./ai2b.jar
USER ai2b
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/ai2b.jar"]
