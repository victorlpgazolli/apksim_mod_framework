#!/usr/bin/env bash
# Install a PEM CA certificate into the apksim sysroot trust store
# so MITM proxies (mitmproxy/Charles) are trusted for HTTPS.
#
# Usage: scripts/install_ca.sh /path/to/mitmproxy-ca-cert.pem [sysroot]
# Default sysroot: $APKSIM_SYSROOT or the standard pack path.
set -euo pipefail

if [[ $# -lt 1 ]]; then
    echo "Usage: $(basename "$0") <ca.pem> [sysroot]" >&2
    exit 1
fi

CA_PEM="$1"
if [[ ! -f "$CA_PEM" ]]; then
    echo "CA file not found: $CA_PEM" >&2
    exit 1
fi

# Reject keys mistaken for certs
if ! openssl x509 -in "$CA_PEM" -noout 2>/dev/null; then
    echo "Not a valid PEM X.509 certificate: $CA_PEM" >&2
    exit 1
fi

SYSROOT="${2:-${APKSIM_SYSROOT:-$HOME/.android/cli/packs/1.1.17205650/apksim/lib/apksim/sysroot}}"
if [[ ! -d "$SYSROOT" ]]; then
    echo "Sysroot not found: $SYSROOT" >&2
    exit 1
fi

# Android trust stores: APEX conscrypt (primary on this pack) + legacy system path.
TARGETS=(
    "$SYSROOT/apex/com.android.conscrypt/cacerts"
    "$SYSROOT/system/etc/security/cacerts"
)

# Android uses OpenSSL subject_hash_old (first 8 hex chars) + ".0"
HASH="$(openssl x509 -in "$CA_PEM" -subject_hash_old -noout | head -n1)"
if [[ -z "$HASH" ]]; then
    echo "Failed to compute subject_hash_old for $CA_PEM" >&2
    exit 1
fi
DEST_NAME="${HASH}.0"

SUBJECT="$(openssl x509 -in "$CA_PEM" -noout -subject | sed 's/^subject=//')"
echo "==> CA: $CA_PEM"
echo "    subject: $SUBJECT"
echo "    hash:    $DEST_NAME"

installed=0
for dir in "${TARGETS[@]}"; do
    if [[ ! -d "$dir" ]]; then
        mkdir -p "$dir" 2>/dev/null || true
    fi
    if [[ ! -d "$dir" ]]; then
        echo "    skip (cannot create): $dir"
        continue
    fi
    dest="$dir/$DEST_NAME"
    cp "$CA_PEM" "$dest"
    chmod 644 "$dest"
    echo "    installed: $dest"
    installed=$((installed + 1))
done

if [[ $installed -eq 0 ]]; then
    echo "ERROR: could not install CA into any trust store under $SYSROOT" >&2
    exit 1
fi

echo "==> Done. Restart apksim-shim for the new CA to take effect."
echo "    Combined with Network proxy (controls.json) + okhttp pin bypass."
