#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 6 ]]; then
    echo "Usage: $0 manifest.json plugin.jar publisher.pk8 output.mpx sdk.jar gson.jar" >&2
    exit 2
fi
java --module-path "$5:$6" \
    --module de.richmarkdown.plugins/de.richmarkdown.plugins.PluginPackager "$1" "$2" "$3" "$4"
