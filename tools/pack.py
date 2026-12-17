# Puts the phone-side code inside the page, so her Code room can show it. Only source files: no keys, no keystore.
import base64, glob, gzip, json, sys
page = sys.argv[1]
files = {f: open(f, encoding="utf-8").read() for f in sorted(glob.glob("*.kt") + glob.glob("*.java")) if not f.endswith(".gradle.kts")}
pack = base64.b64encode(gzip.compress(json.dumps(files).encode(), 9)).decode()
html = open(page, encoding="utf-8").read()
tag = '<script type="application/octet-stream" id="srcpack"></script>'
assert html.count(tag) == 1, "srcpack tag missing"
open(page, "w", encoding="utf-8").write(html.replace(tag, tag.replace("></script>", ">" + pack + "</script>")))
print("packed", len(files), "files,", len(pack) // 1024, "KB")
