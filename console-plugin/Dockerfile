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
FROM registry.access.redhat.com/ubi9/openjdk-21:latest AS java-builder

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
# are installed, instead of the ~120 packages of the ubi10/openjdk-21-runtime image.
FROM registry.access.redhat.com/ubi10/openjdk-21-runtime@sha256:eb823ca58ec970c5c964c75c188f245c969ffe393e5c10d8b0b632891128d594 AS launcher
FROM registry.access.redhat.com/ubi10/ubi-micro@sha256:ac15ee06158c6e68d17dafba8725ffd865d06fa7f809e3ff62d87342d16709c5 AS micro

FROM registry.access.redhat.com/ubi10/ubi@sha256:ded6adfa7b51d83bb97f5584dca763f72f4a9c3aa2fb3a210f17c3195159ad07 AS builder
COPY --from=micro / /mnt/rootfs
RUN dnf install -y --installroot /mnt/rootfs --releasever 10 \
        --setopt install_weak_deps=false --setopt tsflags=nodocs --nodocs \
        java-21-openjdk-headless gawk grep sed findutils \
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
    JAVA_HOME="/usr/lib/jvm/java-21-openjdk" \
    JAVA_VENDOR="openjdk" \
    JAVA_VERSION="21" \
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
