FROM maven:3.9.9-eclipse-temurin-21 AS java-build
WORKDIR /src
COPY pom.xml .
COPY framework-pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -f framework-pom.xml dependency:copy-dependencies -DoutputDirectory=/spring-runtime
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B package dependency:copy-dependencies -DoutputDirectory=target/dependency

FROM ubuntu:24.04
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends \
    openjdk-21-jdk-headless python3 gcc g++ \
    autoconf bison flex git libprotobuf-dev libnl-route-3-dev libtool make pkg-config protobuf-compiler \
    ca-certificates && rm -rf /var/lib/apt/lists/*
RUN git clone --depth 1 --branch 3.6 https://github.com/google/nsjail.git /opt/nsjail \
    && make -C /opt/nsjail -j2 \
    && install -m 0755 /opt/nsjail/nsjail /usr/local/bin/nsjail
RUN mkdir -p /sandbox-root/usr /sandbox-root/lib /sandbox-root/lib64 /sandbox-root/bin /sandbox-root/dev /sandbox-root/work /sandbox-root/tmp /sandbox-root/etc/java-21-openjdk /worker \
    && chmod 1777 /sandbox-root/tmp \
    && touch /sandbox-root/dev/null /sandbox-root/dev/urandom
RUN apt-get update && apt-get install -y --no-install-recommends python3-fastapi python3-httpx python3-pytest nodejs npm \
    && npm install --prefix /usr/share/online-judge/node --omit=dev express@4.21.2 node-mocks-http@1.16.2 \
    && rm -rf /var/lib/apt/lists/* /root/.npm
COPY --from=java-build /spring-runtime /usr/share/online-judge/spring
COPY --from=java-build /src/target/classes /worker/classes
COPY --from=java-build /src/target/dependency /worker/lib
COPY seccomp.policy /worker/seccomp.policy
WORKDIR /worker
ENTRYPOINT ["java","-cp","/worker/classes:/worker/lib/*","org.bhantar.judge.WorkerApplication"]
