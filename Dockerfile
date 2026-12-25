# syntax=docker/dockerfile:1

FROM eclipse-temurin:25-jdk-noble AS build
WORKDIR /src
# First what changes rarely. Without any source this only fetches Gradle, the compiler and the libraries, in a layer that stays.
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle gradle
COPY core/build.gradle.kts core/
COPY service/build.gradle.kts service/
COPY devdb/build.gradle.kts devdb/
RUN ./gradlew --no-daemon -q :service:installDist
COPY core/src/main core/src/main
COPY service/src/main service/src/main
# The program that reads the receipts comes along for Windows and Mac too; nobody needs that here.
RUN ./gradlew --no-daemon -q :service:installDist && cd service/build/install/masroof/lib && rm ./*-windows-*.jar ./*-macosx-*.jar
# Tesseract lies inside of its library. It is unpacked here, and an image on which it does not run is never finished.
COPY scripts/UnpackTesseract.java scripts/
RUN java --enable-native-access=ALL-UNNAMED -Dorg.bytedeco.javacpp.cachedir=/natives \
  -cp "service/build/install/masroof/lib/*" scripts/UnpackTesseract.java

# Ubuntu and not Alpine: Tesseract, which reads the receipts, is built for glibc.
FROM eclipse-temurin:25-jre-noble
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* \
  && useradd --system --uid 10001 --create-home --home-dir /app --shell /usr/sbin/nologin masroof
WORKDIR /app
COPY --from=build --chown=masroof /src/service/build/install/masroof/lib lib
COPY --from=build --chown=masroof /natives natives
USER masroof

# Made for 512 MB: this much for Java, and the rest is for Tesseract, which keeps its memory outside of it. A server that has no memory
# left ends at once and is started again, instead of answering nothing for hours.
ENV APP_ENV=production PORT=4017 \
    JDK_JAVA_OPTIONS="--enable-native-access=ALL-UNNAMED -Dorg.bytedeco.javacpp.cachedir=/app/natives -XX:+UseSerialGC -XX:+UseCompactObjectHeaders -Xmx256m -Xss512k -XX:MaxMetaspaceSize=128m -XX:ReservedCodeCacheSize=48m -XX:MaxDirectMemorySize=32m -XX:+ExitOnOutOfMemoryError"
EXPOSE 4017
HEALTHCHECK --interval=30s --timeout=5s --start-period=120s CMD curl -fsS "http://127.0.0.1:${PORT}/api/health" || exit 1
CMD ["java", "-cp", "lib/*", "masroof.service.MainKt"]
