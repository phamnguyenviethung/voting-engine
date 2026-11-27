# One isolated image build per Spring service:
#   docker build -f deploy/docker/spring.Dockerfile --build-arg MODULE=campaign-service .
#
# Only copies the parent POM, platform-common, and the requested MODULE directory so edits
# to sibling services never invalidate this service's Docker build cache.
FROM eclipse-temurin:25-jdk-noble AS build
ARG MODULE
WORKDIR /src
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY platform-common platform-common
COPY ${MODULE} ${MODULE}
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    test -n "${MODULE}" \
 && ./mvnw -B -q -N install \
 && ./mvnw -B -q -f platform-common/pom.xml -DskipTests install \
 && ./mvnw -B -q -f ${MODULE}/pom.xml -DskipTests package \
 && cp ${MODULE}/target/${MODULE}-*-SNAPSHOT.jar /app.jar

FROM eclipse-temurin:25-jre-noble
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* \
 && useradd --system --uid 10001 --no-create-home votee
COPY --from=build /app.jar /app/app.jar
USER votee
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
