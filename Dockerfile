FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S villagov && adduser -S villagov -G villagov
COPY --from=build /app/target/villagov-*.jar app.jar
USER villagov
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
