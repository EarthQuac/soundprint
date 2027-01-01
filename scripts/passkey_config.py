"""Print the Digital Asset Links statement and Supabase settings for the Play app signing certificate."""
import argparse
import base64
import json
import re

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("fingerprint", help="Public SHA-256 from Play Console > App signing key certificate")
args = parser.parse_args()
digest = args.fingerprint.strip().replace(":", "")
if not re.fullmatch(r"[0-9A-Fa-f]{64}", digest):
    parser.error("Expected a SHA-256 fingerprint (32 bytes)")
raw = bytes.fromhex(digest)
origin = base64.urlsafe_b64encode(raw).decode().rstrip("=")
print("Merge into https://soundprint.anchorstuds.com/.well-known/assetlinks.json (application/json, no redirects)")
print(json.dumps([{
    "relation": ["delegate_permission/common.get_login_creds"],
    "target": {
        "namespace": "android_app",
        "package_name": "com.anchorstudios.soundprint",
        "sha256_cert_fingerprints": [raw.hex(":").upper()]
    }
}], indent=2))
print("After verifying the website, enable passkeys in Supabase Authentication")
print("Display name: SoundPrint")
print("RP ID: soundprint.anchorstuds.com")
print("Android origin: android:apk-key-hash:" + origin)
