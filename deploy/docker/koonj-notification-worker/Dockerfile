FROM eclipse-temurin:21-jre-alpine

LABEL org.opencontainers.image.title="koonj-notification-worker"

RUN addgroup -S koonj && adduser -S -G koonj -h /opt/koonj koonj
WORKDIR /opt/koonj
COPY koonj-notification-worker.jar app.jar
# Trusts the CAs in KOONJ_CA_BUNDLE, then starts the command
COPY koonj-java-entrypoint.sh /usr/local/bin/koonj-java-entrypoint.sh
RUN chmod 0755 /usr/local/bin/koonj-java-entrypoint.sh
USER koonj

ENTRYPOINT ["/usr/local/bin/koonj-java-entrypoint.sh", "java", "-XX:MaxRAMPercentage=70.0", "-jar", "/opt/koonj/app.jar"]
