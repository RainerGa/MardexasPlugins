"""Build the signed catalog from the verified Maven outputs."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys

tag, key, public, sdk, gson, destination = sys.argv[1:]
out = Path(destination)
out.mkdir(mode=0o700)
catalog = {"tag": tag, "plugins": []}
for path in sorted(Path("plugins").glob("*/manifest.json")):
    manifest = json.loads(path.read_text())
    info = json.loads(path.with_name("catalog.json").read_text())
    version = manifest["version"]
    jar = path.parent / "target" / f"{path.parent.name}-{version}.jar"
    package = out / f"{manifest['id']}-{version}.mpx"
    subprocess.run(["bash", "scripts/package-plugin.sh", path, jar, key, package,
                    sdk, gson, public], check=True)
    catalog["plugins"].append({
        **info, "id": manifest["id"], "version": version,
        "revision": manifest["minimumApiRevision"],
        "permissions": ", ".join(manifest["permissions"] + manifest.get("optionalPermissions", [])),
        "sha256": hashlib.sha256(package.read_bytes()).hexdigest()
    })
index = out / "catalog.json"
index.write_text(json.dumps(catalog, ensure_ascii=False, indent=2), encoding="utf-8")
subprocess.run(["openssl", "pkeyutl", "-sign", "-rawin", "-inkey", key, "-keyform", "DER",
                "-in", index, "-out", out / "catalog.sig"], check=True)
(out / "SHA256SUMS").write_text("".join(
    f"{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.name}\n" for path in sorted(out.iterdir())))
