#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 6 && $# != 7 ]]; then
    echo "Usage: $0 manifest.json plugin.jar publisher.pk8 output.mpx sdk.jar gson.jar [publisher-public.der]" >&2
    exit 2
fi
args=("$1" "$2" "$3" "$4")
if [[ $# == 7 ]]; then
    args+=("$7")
fi
java --module-path "$5:$6" \
    --module de.richmarkdown.plugins/de.richmarkdown.plugins.PluginPackager "${args[@]}"
