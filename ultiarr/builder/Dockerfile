# Builds the Ultiarr TV app on the home server. The Android SDK and Gradle's downloads are kept in the
# mounted /builder folder, so the image itself stays small.
FROM eclipse-temurin:21-jdk
RUN apt-get update && apt-get install -y --no-install-recommends git unzip curl ca-certificates && rm -rf /var/lib/apt/lists/*
COPY run.sh /run.sh
ENV HOME=/builder/home ANDROID_HOME=/builder/sdk GRADLE_USER_HOME=/builder/gradle
CMD ["bash", "/run.sh"]
