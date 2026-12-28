FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY src ./src
COPY catalog/default.json ./catalog/default.json
RUN mvn -B -ntp clean verify

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /build/target/order-recognition.jar /app/service.jar
ENV BIND_ADDRESS=0.0.0.0
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java","-Djava.awt.headless=true","-jar","/app/service.jar"]
