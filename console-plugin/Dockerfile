# Stage 1: Build frontend
FROM registry.access.redhat.com/ubi9/nodejs-20:latest AS web-builder

USER 0
WORKDIR /opt/app-root/src

COPY package.json package-lock.json* yarn.lock* ./
RUN npm install --legacy-peer-deps

COPY console-extensions.json tsconfig.json webpack.config.js webpack.config.ts* .swcrc ./
COPY src/ src/
COPY locales/ locales/
RUN npm run build

# Stage 2: Build Quarkus backend
FROM registry.access.redhat.com/ubi9/openjdk-25:latest AS java-builder

USER 0
WORKDIR /opt/app-root/src

COPY root-pom.xml /opt/pom.xml
COPY backend/pom.xml pom.xml
COPY backend/src/ src/

# Copy frontend assets into Quarkus static resources
COPY --from=web-builder /opt/app-root/src/dist/ src/main/resources/META-INF/resources/

# Build Quarkus app (fast-jar packaging)
RUN mvn package -DskipTests -Dmaven.javadoc.skip -Dcheckstyle.skip

# Stage 3: Final image
# Build a minimal root file system on top of ubi-micro, which ships no package manager. Only
# the JRE and the few tools used by the run-java.sh launcher script (gawk, grep, sed, findutils)
# are installed, instead of the ~120 packages of the ubi10/openjdk-25-runtime image.
FROM registry.access.redhat.com/ubi10/openjdk-25-runtime@sha256:b7d1c040cd97532a15b1a26bf274fc8a0c57ff01effca0b3866bbb76f5433daf AS launcher
FROM registry.access.redhat.com/ubi10/ubi-micro@sha256:1521ee33ad17174d49e378027232eaf0ca114288e4db3a1d9e6a1a73febfd805 AS micro

FROM registry.access.redhat.com/ubi10/ubi@sha256:9eb2c13b59afb3323196fce465fdb9a5c36234f6de3cf3c687798f16fe995184 AS builder
COPY --from=micro / /mnt/rootfs
RUN dnf install -y --installroot /mnt/rootfs --releasever 10 \
        --setopt install_weak_deps=false --setopt tsflags=nodocs --nodocs \
        java-25-openjdk-headless gawk grep sed findutils \
    && rpm -r /mnt/rootfs -qa --qf '%{NAME}\n' \
        alsa-lib cups-libs cups-filesystem avahi-libs dbus-libs systemd-libs \
        libevent gnutls libidn2 libunistring lksctp-tools \
        pam-libs audit-libs libcap-ng libeconf \
        | xargs -r rpm -r /mnt/rootfs --erase --nodeps \
    && dnf clean all --installroot /mnt/rootfs \
    && rm -rf /mnt/rootfs/var/cache/* /mnt/rootfs/var/log/dnf* /mnt/rootfs/var/log/yum* \
    && mkdir -p /mnt/rootfs/deployments /mnt/rootfs/home/default \
    && chown -R 1001:0 /mnt/rootfs/deployments /mnt/rootfs/home/default \
    && chmod -R "ug=rwx" /mnt/rootfs/deployments /mnt/rootfs/home/default
COPY --from=launcher /opt/jboss/container /mnt/rootfs/opt/jboss/container

FROM scratch AS runtime
COPY --from=builder /mnt/rootfs/ /

ENV LANG="C.utf8" \
    HOME="/home/default" \
    JAVA_HOME="/usr/lib/jvm/java-25-openjdk" \
    JAVA_VENDOR="openjdk" \
    JAVA_VERSION="25" \
    JAVA_DATA_DIR="/deployments/data" \
    JBOSS_CONTAINER_JAVA_PROXY_MODULE="/opt/jboss/container/java/proxy" \
    JBOSS_CONTAINER_JAVA_JVM_MODULE="/opt/jboss/container/java/jvm" \
    JBOSS_CONTAINER_UTIL_LOGGING_MODULE="/opt/jboss/container/util/logging/" \
    JBOSS_CONTAINER_UTIL_PATHFINDER_MODULE="/opt/jboss/container/util/pathfinder" \
    JBOSS_CONTAINER_JAVA_RUN_MODULE="/opt/jboss/container/java/run"

USER 185

COPY --chown=185 --from=java-builder /opt/app-root/src/target/quarkus-app/ /deployments/

EXPOSE 9443

ENV JAVA_OPTS_APPEND="-Dquarkus.http.host=0.0.0.0"

ENTRYPOINT ["java", "-jar", "/deployments/quarkus-run.jar"]
