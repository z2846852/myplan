"""Validate the canonical central feedback state contract."""
import json, sys
from pathlib import Path
VALID={"IDEA","NEW","READY","IN_PROGRESS","PENDING_INTERVENTION","DONE","PENDING_ACCEPTANCE","ACCEPTED","PARKED"}
def check(doc):
    errors=[]
    for row in doc["items"]:
        state=row.get("status")
        if state not in VALID:
            errors.append(f"{row.get('id')}: deprecated or invalid state {state}")
        if state=="PENDING_INTERVENTION":
            for field in ("decision","disposition"):
                if not str(row.get(field) or "").strip():
                    errors.append(f"{row.get('id')}: intervention requires {field}")
    return errors
if __name__=="__main__":
    if "--remote" in sys.argv:
        from claim_feedback import load_inbox
        _, _, _, doc = load_inbox()
    else:
        doc=json.loads(Path("data/requirements/inbox.json").read_text(encoding="utf-8"))
        if doc.get("schema_version")==2:
            raise SystemExit("Inbox moved; use --remote with an authorized PAT, or validate a local data export.")
    errors=check(doc)
    if errors:
        print("\n".join(errors),file=sys.stderr)
        sys.exit(1)
    print("Central feedback states valid")
