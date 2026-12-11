# Build a minimal root file system on top of ubi-micro, which ships no package manager. Only
# git, ssh, jq and the tools used by entrypoint.sh are installed.
FROM registry.access.redhat.com/ubi10/ubi-micro@sha256:ac15ee06158c6e68d17dafba8725ffd865d06fa7f809e3ff62d87342d16709c5 AS micro

FROM registry.access.redhat.com/ubi10/ubi@sha256:ded6adfa7b51d83bb97f5584dca763f72f4a9c3aa2fb3a210f17c3195159ad07 AS builder
COPY --from=micro / /mnt/rootfs
RUN dnf install -y --installroot /mnt/rootfs --releasever 10 \
        --setopt install_weak_deps=false --setopt tsflags=nodocs --nodocs \
        git-core openssh-clients openssh-server jq grep sed findutils \
    && rpm -r /mnt/rootfs -qa --qf '%{NAME}\n' \
        systemd systemd-pam dbus dbus-broker dbus-common expat \
        util-linux util-linux-core libblkid libfdisk libmount libsmartcols libuuid \
        authselect authselect-libs popt shadow-utils libpwquality \
        cracklib cracklib-dicts libutempter bzip2-libs less libsemanage \
        | xargs -r rpm -r /mnt/rootfs --erase --nodeps \
    && dnf clean all --installroot /mnt/rootfs \
    && rm -rf /mnt/rootfs/var/cache/* /mnt/rootfs/var/log/dnf* /mnt/rootfs/var/log/yum*

# Create a dedicated 'git' user for SSH push operations.
# The user's shell is git-shell to restrict access to git commands only.
#
# OpenShift compatibility:
#
# OCP runs containers with arbitrary UIDs (e.g., 1000830000) in group 0 (root).
# The Dockerfile's USER directive is ignored — the actual UID is assigned by OCP.
# To support this:
#
#   1. Directories are made group-writable (chgrp 0, chmod g=u) so the arbitrary
#      UID can create files via group permissions.
#   2. /etc/passwd is made writable so the entrypoint can add a passwd entry
#      mapping the arbitrary UID to the 'git' username (required for SSH/git-shell).
#   3. The entrypoint replaces the original git:x:1000 entry (not appends) because
#      sshd looks up the user by name and tries setuid to the first match.
#   4. sshd runs with StrictModes=no because StrictModes rejects group-writable
#      home directories, which are required for the arbitrary UID to write runtime
#      files (SSH host keys, config). See sshd_config.template for details.
#   5. Runtime chmod calls in the entrypoint tolerate failures (2>/dev/null || true)
#      because the arbitrary UID cannot change permission bits on files owned by
#      UID 1000 — it can only read/write via group permissions.
#
# shadow-utils is only needed to create the user, so it runs from the builder (--root) and is
# not installed in the final image.
RUN useradd --root /mnt/rootfs -u 1000 -U -m -d /home/git -s /usr/bin/git-shell git && \
    cd /mnt/rootfs && \
    mkdir -p home/git/.ssh home/git/.sshd repos && \
    chown -R 1000:1000 home/git repos && \
    chmod 700 home/git/.ssh && \
    chgrp -R 0 home/git repos && \
    chmod -R g=u home/git repos && \
    chmod g=u etc/passwd

COPY entrypoint.sh /mnt/rootfs/usr/local/bin/entrypoint.sh
COPY ssh_config.template sshd_config.template /mnt/rootfs/usr/local/share/apicurio-gitops/
RUN chmod 755 /mnt/rootfs/usr/local/bin/entrypoint.sh

FROM scratch
COPY --from=builder /mnt/rootfs/ /

ENV LANG="C.utf8"

USER git

VOLUME ["/repos"]

ENTRYPOINT ["/usr/local/bin/entrypoint.sh"]
