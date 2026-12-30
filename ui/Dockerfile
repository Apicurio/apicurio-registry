# Build a minimal root file system on top of ubi-micro, which ships no package manager. Only
# nginx is installed, instead of the full ubi10/nginx-126 image (+ node.js). The start-up
# configuration scripts run in pure bash, and unused systemd/dbus/expat/util-linux RPMs pulled
# in only by nginx's install-time scriptlets are erased.
FROM registry.access.redhat.com/ubi10/ubi-micro@sha256:1521ee33ad17174d49e378027232eaf0ca114288e4db3a1d9e6a1a73febfd805 AS micro

FROM registry.access.redhat.com/ubi10/ubi@sha256:9eb2c13b59afb3323196fce465fdb9a5c36234f6de3cf3c687798f16fe995184 AS builder
COPY --from=micro / /mnt/rootfs
RUN dnf install -y --installroot /mnt/rootfs --releasever 10 \
        --setopt install_weak_deps=false --setopt tsflags=nodocs --nodocs \
        nginx \
    && rpm -r /mnt/rootfs -qa --qf '%{NAME}\n' \
        systemd systemd-libs systemd-pam dbus dbus-broker dbus-common expat \
        util-linux util-linux-core libblkid libfdisk libmount libsmartcols libuuid \
        pam pam-libs audit-libs libcap-ng libeconf shadow-utils libpwquality \
        cracklib cracklib-dicts sed grep findutils gzip bzip2-libs libutempter \
        libseccomp libsemanage xz-libs \
        | xargs -r rpm -r /mnt/rootfs --erase --nodeps \
    && dnf clean all --installroot /mnt/rootfs \
    && rm -rf /mnt/rootfs/var/cache/* /mnt/rootfs/var/log/dnf* /mnt/rootfs/var/log/yum*

# Generate the self-signed certificate used by the https listener
RUN dnf install -y openssl && \
    mkdir -p /mnt/rootfs/etc/pki/nginx/private && \
    openssl req -x509 -nodes -days 365 -newkey rsa:2048 \
        -keyout /mnt/rootfs/etc/pki/nginx/private/server.key \
        -out /mnt/rootfs/etc/pki/nginx/server.crt --batch && \
    chmod 755 /mnt/rootfs/etc/pki/nginx/private/server.key /mnt/rootfs/etc/pki/nginx/server.crt

# Copy configuration scripts and nginx config, converting them from DOS line endings
# (carriage return + line feed) to Unix line endings to avoid failures on Windows checkouts.
COPY .docker-scripts/create-config.sh .docker-scripts/update-base-href.sh .docker-scripts/entrypoint.sh /mnt/rootfs/usr/local/bin/
COPY .docker-scripts/nginx.conf /mnt/rootfs/etc/nginx/nginx.conf
RUN sed -i 's/\r$//' /mnt/rootfs/usr/local/bin/create-config.sh \
        /mnt/rootfs/usr/local/bin/update-base-href.sh \
        /mnt/rootfs/usr/local/bin/entrypoint.sh \
        /mnt/rootfs/etc/nginx/nginx.conf \
    && chmod 775 /mnt/rootfs/usr/local/bin/*

# Directories that nginx and the start-up scripts write to must be writable by the
# (arbitrary, OpenShift-assigned) container user, which is always in group 0.
RUN mkdir -p /mnt/rootfs/opt/app-root/src /mnt/rootfs/opt/app-root/etc/nginx.d \
        /mnt/rootfs/opt/app-root/etc/nginx.default.d /mnt/rootfs/var/lib/nginx/tmp \
    && ln -sf /dev/stdout /mnt/rootfs/var/log/nginx/access.log \
    && ln -sf /dev/stderr /mnt/rootfs/var/log/nginx/error.log \
    && chown -R 1001:0 /mnt/rootfs/opt/app-root /mnt/rootfs/var/lib/nginx /mnt/rootfs/var/log/nginx \
        /mnt/rootfs/etc/pki/nginx /mnt/rootfs/usr/local/bin /mnt/rootfs/etc/nginx/nginx.conf \
    && chmod -R g=u /mnt/rootfs/opt/app-root /mnt/rootfs/var/lib/nginx /mnt/rootfs/var/log/nginx \
        /mnt/rootfs/usr/local/bin

FROM scratch
COPY --from=builder /mnt/rootfs/ /

ENV LANG="C.utf8" \
    HOME="/opt/app-root/src"

WORKDIR /opt/app-root/src

# Copy dist files
COPY --chown=1001:0 dist/ .

RUN chmod -R g+w /opt/app-root/src

# Expose port 8080 for http and 1337 for https
EXPOSE 8080 1337

USER 1001
CMD ["/usr/local/bin/entrypoint.sh"]
