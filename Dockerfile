# Builds the app, starts it once to fill Java's start-up cache, and copies the result into a small image.
FROM eclipse-temurin:25-jdk AS build
WORKDIR /build
# Downloads from Google's copy of Maven Central; see maven-settings.xml. The first line is for Maven itself.
ENV MVNW_REPOURL=https://maven-central.storage-download.googleapis.com/maven2
COPY docker/maven-settings.xml /root/.m2/settings.xml
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -B -ntp -q dependency:go-offline
COPY src src
RUN ./mvnw -B -ntp -q package -DskipTests \
    && java -Djarmode=tools -jar target/payments-ledger-*.jar extract --destination app \
    && mv app/payments-ledger-*.jar app/app.jar

FROM eclipse-temurin:25-jre AS base
WORKDIR /app
# For a server with 512 MB. The cache works only with the same settings it was made with, so both use these.
ENV JAVA_TOOL_OPTIONS="-XX:+UseSerialGC -Xms256m -Xmx256m -XX:TieredStopAtLevel=1 -Xss512k"

# The cache holds the classes, already loaded and linked. Filling it needs a database, which is thrown away.
FROM base AS cache
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends postgresql curl >/dev/null
COPY --from=build /build/app .
COPY docker/fill-cache.sh .
RUN ./fill-cache.sh

FROM base
COPY --from=build /build/app .
COPY --from=cache /app/app.aot .
RUN useradd --system ledger
USER ledger
CMD ["java", "-XX:AOTCache=app.aot", "-jar", "app.jar"]
