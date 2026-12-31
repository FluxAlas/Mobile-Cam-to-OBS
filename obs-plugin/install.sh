#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SO_FILE="$SCRIPT_DIR/build/mobile-cam-to-obs.so"
LOCALE_FILE="$SCRIPT_DIR/data/locale/en-US.ini"

if [[ ! -f "$SO_FILE" ]]; then
    echo "Error: $SO_FILE not found. Run 'make' first." >&2
    exit 1
fi

install_to() {
    local base_dir="$1"
    mkdir -p "$base_dir/bin/64bit" "$base_dir/data/locale"
    install -m 0755 "$SO_FILE" "$base_dir/bin/64bit/mobile-cam-to-obs.so"
    install -m 0644 "$LOCALE_FILE" "$base_dir/data/locale/en-US.ini"
    echo "Installed to: $base_dir"
}

# Flatpak OBS Studio user plugin directory
if [[ -d "$HOME/.var/app/com.obsproject.Studio" ]]; then
    install_to "$HOME/.var/app/com.obsproject.Studio/config/obs-studio/plugins/mobile-cam-to-obs"
fi

# Native Linux OBS Studio user plugin directory
install_to "$HOME/.config/obs-studio/plugins/mobile-cam-to-obs"

echo "Done! Restart OBS Studio and add 'Mobile Cam to OBS' under Sources."
