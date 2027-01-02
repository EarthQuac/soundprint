"""Compare all public sections, app documents and consent revisions before release."""
import argparse
import datetime
import json
from pathlib import Path
import re

root = Path(__file__).resolve().parents[1]
app = root / "app/src/main/java/digital/anchorstudio/soundprint"
parser = argparse.ArgumentParser()
parser.add_argument("publish_date", type=datetime.date.fromisoformat)
date = parser.parse_args().publish_date
web = (root / "cloudflare/worker.js").read_text()
legal = (app / "SoundprintLegalPolicies.kt").read_text()
access = (app / "OnlineAccess.kt").read_text()
migration = (root / "supabase/migrations/20270102072700_guardian_policy.sql").read_text()
label = f"Effective {date.day} {date:%B %Y}"
for source in (web, legal):
    dates = re.findall(r"Effective [0-9]+ [A-Za-z]+ [0-9]{4}", source)
    if not dates or set(dates) != {label}:
        raise SystemExit(f"Expected {label}, found {dates}")
if f'POLICY_REVISION = "{date}"' not in access or f"select '{date}'::text" not in migration:
    raise SystemExit("Update both Android and SQL consent revisions before publishing")
for name, count in (("privacy", 23), ("terms", 26)):
    sections = web.split(f"  {name}: {{", 1)[1].split("    ]", 1)[0]
    pairs = [json.loads(line.strip().rstrip(",")) for line in sections.splitlines()
             if line.strip().startswith('["')]
    document = legal.split(f'id = "{name}"', 1)[1].split("    SoundprintLegalDocument(", 1)[0]
    fields = re.findall(r'^ +SoundprintLegalSection\((.*)\),?$', document, re.M)
    if len(pairs) != count or pairs != [json.loads("[" + row + "]") for row in fields]:
        raise SystemExit(f"App and web differ for {name}")
    print(f"{name}: {count} sections agree, {label}")
