FROM eclipse-temurin:21-jre-noble
RUN apt-get update && apt-get install -y --no-install-recommends fuse3 libfuse2t64 \
    && rm -rf /var/lib/apt/lists/*
COPY koonj-fuse.jar /app/koonj-fuse.jar
# Trusts the CAs in KOONJ_CA_BUNDLE, then starts the command
COPY koonj-java-entrypoint.sh /usr/local/bin/koonj-java-entrypoint.sh
RUN chmod 0755 /usr/local/bin/koonj-java-entrypoint.sh
ENTRYPOINT ["/usr/local/bin/koonj-java-entrypoint.sh", "java", "-jar", "/app/koonj-fuse.jar"]
