# shellcheck shell=bash
# Shared helpers for the River scripts. Source this file; do not execute it.

RIVER_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$RIVER_DIR/../.." && pwd)"

die() { echo "river: $*" >&2; exit 2; }

# river_bwrap_base ARRAY_NAME
# Fills ARRAY_NAME with bwrap arguments for a minimal read-only system root.
# The result has: no host $HOME, an empty environment, a private /tmp, and new
# PID/IPC/UTS/user/cgroup namespaces. The network namespace is also new (no
# network) unless the caller appends --share-net.
river_bwrap_base() {
    local -n _args="$1"
    _args=(
        --unshare-all
        --unshare-user
        --disable-userns
        --cap-drop ALL
        --die-with-parent
        --new-session
        --clearenv
        --ro-bind /usr /usr
        --ro-bind /etc /etc
        --proc /proc
        --dev /dev
        --tmpfs /tmp
        --tmpfs /run
        --setenv PATH /usr/local/bin:/usr/bin:/bin
        --setenv LANG C.UTF-8
        --setenv HOME /tmp/home
        --dir /tmp/home
    )
    local link
    for link in /bin /sbin /lib /lib64; do
        if [ -L "$link" ]; then
            _args+=(--symlink "$(readlink "$link")" "$link")
        elif [ -d "$link" ]; then
            _args+=(--ro-bind "$link" "$link")
        fi
    done
}

# river_bwrap_dns ARRAY_NAME
# Appends the systemd-resolved mounts that DNS needs (/etc/resolv.conf links
# into /run). Use this only with --share-net: the io.systemd.Resolve Unix
# socket crosses network namespaces, so in an offline jail it would leak DNS
# lookups (a DNS exfiltration channel).
river_bwrap_dns() {
    local -n _args="$1"
    if [ -d /run/systemd/resolve ]; then
        _args+=(--ro-bind /run/systemd/resolve /run/systemd/resolve)
    fi
}
