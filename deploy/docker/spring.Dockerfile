# One image per Spring service: docker build -f deploy/docker/spring.Dockerfile --build-arg MODULE=campaign-service .
FROM eclipse-temurin:25-jdk-noble AS build
ARG MODULE
WORKDIR /src
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY platform-common platform-common
COPY campaign-service campaign-service
COPY credit-service credit-service
COPY identity-service identity-service
COPY payment-service payment-service
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    ./mvnw -B -q -pl ${MODULE} -am -DskipTests package \
 && cp ${MODULE}/target/${MODULE}-*-SNAPSHOT.jar /app.jar

FROM eclipse-temurin:25-jre-noble
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* \
 && useradd --system --uid 10001 --no-create-home votee
COPY --from=build /app.jar /app/app.jar
USER votee
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
