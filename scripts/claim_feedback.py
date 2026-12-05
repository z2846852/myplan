#!/usr/bin/env python3
"""CAS-backed task claims for My Dev. No background runner."""
import argparse, base64, datetime, json, os, sys, urllib.request, urllib.error, urllib.parse, uuid
URL="https://api.github.com/repos/z2846852/mydev/contents/data/requirements/inbox.json"
def now():
    return datetime.datetime.now(datetime.timezone.utc).isoformat()
def target(row):
    return None if row.get("unassigned") else (row.get("target_repo") or "z2846852/mydev").lower()
def transition(doc, action, owner, id=None, state=None, note="", timestamp=None, project=None, question=None):
    timestamp=timestamp or now()
    rows=doc["items"]
    active=[r for r in rows if r["status"]=="IN_PROGRESS"]
    if action=="claim":
        if any(r.get("claim",{}).get("owner")==owner for r in active):
            raise ValueError("owner already has active task")
        occupied={target(r) for r in active}
        candidates=[r for r in rows if r["status"] in ("READY", "IDEA", "NEW") and (id is None or r["id"]==id) and (target(r) is None or target(r) not in occupied)]
        if not candidates: raise ValueError("no claimable READY, IDEA or NEW task")
        row=next((r for r in candidates if r["status"]=="READY"), candidates[0])
        row["status"]="IN_PROGRESS"
        row["claim"]={"owner":owner,"claimed_at":timestamp,"heartbeat_at":timestamp}
    else:
        row=next((r for r in active if r["id"]==id and r.get("claim",{}).get("owner")==owner),None)
        if row is None: raise ValueError("claim not owned by this window")
        if action=="heartbeat":
            if project:
                if not row.get("unassigned"): raise ValueError("project already assigned")
                if any(r is not row and target(r)==project.lower() for r in active): raise ValueError("target repository occupied")
                row["target_repo"]=project
                row["unassigned"]=False
            row["claim"]["heartbeat_at"]=timestamp
            if note: row["progress"]=note
        else:
            if state not in ("READY","PENDING_INTERVENTION","PENDING_ACCEPTANCE") or not note.strip(): raise ValueError("finish requires READY, PENDING_INTERVENTION or PENDING_ACCEPTANCE and note; hand off to PENDING_ACCEPTANCE immediately after main merge, regardless of CI")
            if state=="PENDING_INTERVENTION" and not (question or "").strip():
                raise ValueError("intervention requires explicit user action via --question")
            if state=="PENDING_INTERVENTION":
                row["decision"]=question.strip()
            row.setdefault("claim_history",[]).append(dict(row.pop("claim"),released_at=timestamp,state=state))
            row["status"]=state
            row["disposition"]=note
    return row
DIARY_BASE="https://api.github.com/repos/z2846852/mydiary"
DIARY_PATH="data/mydev/requirements/inbox.json"

def request(method,payload=None,url=URL,branch=None):
    token=os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if not token: raise ValueError("set GH_TOKEN or GITHUB_TOKEN")
    suffix="?ref="+urllib.parse.quote(branch,safe="") if method=="GET" and branch else ""
    req=urllib.request.Request(url+suffix,data=None if payload is None else json.dumps(payload).encode(),method=method,headers={"Authorization":"Bearer "+token,"Accept":"application/vnd.github+json","Content-Type":"application/json","User-Agent":"mydev-claim","X-GitHub-Api-Version":"2022-11-28"})
    with urllib.request.urlopen(req,timeout=30) as response: return json.load(response)

def load_inbox():
    url,branch=URL,"main"
    remote=request("GET",url=url,branch=branch)
    doc=json.loads(base64.b64decode(remote["content"]))
    if doc.get("schema_version")==2:
        if doc != {"schema_version":2,"storage":"private-mydiary","repo":"z2846852/mydiary","path":DIARY_PATH}:
            raise ValueError("invalid My Dev inbox migration pointer")
        meta=request("GET",url=DIARY_BASE)
        if meta.get("full_name","").lower()!="z2846852/mydiary" or meta.get("private") is not True or meta.get("visibility")!="private":
            raise ValueError("My Dev inbox can only be moved to the designated private mydiary")
        branch=meta.get("default_branch")
        if not branch: raise ValueError("mydiary default branch is unavailable")
        url=DIARY_BASE+"/contents/"+DIARY_PATH
        remote=request("GET",url=url,branch=branch)
        doc=json.loads(base64.b64decode(remote["content"]))
    if doc.get("schema_version")!=1 or not isinstance(doc.get("items"),list):
        raise ValueError("invalid My Dev feedback document")
    return url,branch,remote,doc
def main():
    p=argparse.ArgumentParser()
    p.add_argument("action",choices=("claim","heartbeat","finish"))
    p.add_argument("--owner",required=True)
    p.add_argument("--id")
    p.add_argument("--state")
    p.add_argument("--note",default="")
    p.add_argument("--project")
    p.add_argument("--question",help="specific user action; required for PENDING_INTERVENTION")
    a=p.parse_args()
    uuid.UUID(a.owner)
    if a.action!="claim" and not a.id: p.error("--id required")
    for _ in range(5):
        url,branch,remote,doc=load_inbox()
        row=transition(doc,a.action,a.owner,a.id,a.state,a.note,project=a.project,question=a.question)
        payload={"message":"data: "+a.action+" "+row["id"],"branch":branch,"sha":remote["sha"],"content":base64.b64encode((json.dumps(doc,ensure_ascii=False,indent=2)+"\n").encode()).decode()}
        try: request("PUT",payload,url=url)
        except urllib.error.HTTPError as e:
            if e.code in (409,422): continue
            raise
        _,_,_,verified=load_inbox()
        actual=next(r for r in verified["items"] if r["id"]==row["id"])
        if a.action in ("claim","heartbeat") and (actual["status"]!="IN_PROGRESS" or actual.get("claim",{}).get("owner")!=a.owner): raise ValueError("claim verification failed")
        if a.action=="finish" and not any(c.get("owner")==a.owner and c.get("state")==a.state for c in actual.get("claim_history",[])): raise ValueError("finish verification failed")
        print(json.dumps(actual,ensure_ascii=False,indent=2))
        return
    raise ValueError("CAS conflict; no confirmed change")
if __name__=="__main__":
    try: main()
    except (ValueError,urllib.error.URLError,KeyError) as e:
        print(str(e),file=sys.stderr);sys.exit(1)
