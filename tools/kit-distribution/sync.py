#!/usr/bin/env python3
"""Synchronize explicitly registered MyKit snapshots after tested main. Dry-run by default."""
import argparse, base64, hashlib, json, os, re, sys, urllib.request, urllib.error
from pathlib import Path
ROOT = Path(os.environ.get("KIT_SNAPSHOT_DIR", "kit-source")).resolve()
LOCK = "mykit-components.lock.json"
SOURCE = "z2846852/mykit"
def git_sha(data):
    return hashlib.sha1(("blob %d\0" % len(data)).encode()+data).hexdigest()
def render(root, item):
    p = item["source"]
    if not (p.startswith("mykit/src/main/") or p.startswith("compat/legacy-native/") or p=="scripts/check_update_version_contract.py"):
        raise ValueError("unapproved source: "+p)
    if ".." in Path(p).parts: raise ValueError("invalid path")
    file=root/p
    if file.is_symlink() or root not in file.resolve().parents: raise ValueError("unsafe source file")
    data=file.read_bytes()
    if len(data)>524288:raise ValueError("component too large")
    if "profile" in item:
        profile_file=root/"compat/legacy-native/profiles.json"
        if profile_file.is_symlink() or root not in profile_file.resolve().parents:raise ValueError("unsafe profile")
        profiles=json.loads(profile_file.read_text())
        data=re.sub(r"@([A-Z_0-9]+)@",lambda m:profiles[item["profile"]][m[1]],data.decode()).encode()
    if re.search(rb"github_pat_[A-Za-z0-9_]{20,}|gh[pousr]_[A-Za-z0-9]{24,}|-----BEGIN [A-Z ]*PRIVATE KEY-----|AKIA[A-Z0-9]{16}",data):raise ValueError("credential-like content in approved component")
    return data
def classify(actual, desired, baseline):
    if actual==desired: return "current"
    if actual is None or actual!=baseline: return "conflict"
    return "outdated"
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):return None

def api(repo, path, method="GET", body=None):
    if repo==SOURCE and method!="GET":raise RuntimeError("source is read only")
    token=os.environ.get("KIT_READ_TOKEN" if repo==SOURCE else "KIT_HOST_TOKEN","")
    if not token: raise RuntimeError("GH_TOKEN missing")
    url="https://api.github.com/repos/"+repo+"/"+path
    req=urllib.request.Request(url,method=method,data=None if body is None else json.dumps(body).encode(),headers={"Authorization":"Bearer "+token,"Accept":"application/vnd.github+json","X-GitHub-Api-Version":"2022-11-28","Content-Type":"application/json","User-Agent":"MyKit-sync"})
    with urllib.request.build_opener(NoRedirect()).open(req,timeout=60) as response: return json.load(response)
def file_json(repo,path,head,optional=False):
    try:
        f=api(repo,"contents/"+path+"?ref="+head)
        return json.loads(base64.b64decode(f["content"]))
    except urllib.error.HTTPError as e:
        if optional and e.code==404:return None
        raise
def tree(repo,head):
    c=api(repo,"git/commits/"+head)
    t=api(repo,"git/trees/"+c["tree"]["sha"]+"?recursive=1")
    if t.get("truncated"):raise RuntimeError("truncated tree")
    return c["tree"]["sha"],{x["path"]:x for x in t["tree"] if x["type"]=="blob"}
def blob(path, data, mode="100644"):
    return {"path":path,"mode":mode,"type":"blob","content":data.decode("utf-8")}
def as_bytes(x):return (json.dumps(x,ensure_ascii=False,indent=2)+"\n").encode()
def sync_host(name, spec, sha, apply):
    repo="z2846852/"+name; branch=spec["branch"]
    head=api(repo,"git/ref/heads/"+branch)["object"]["sha"]
    tree_sha, files=tree(repo,head)
    old=file_json(repo,LOCK,head,True)
    if old is not None and (old.get("schema")!=1 or old.get("source")!=SOURCE):raise RuntimeError("invalid host lock")
    oldfiles=(old or {}).get("files",{})
    newfiles=dict(oldfiles); entries=[]; report={}; blocked=False
    for group,g in spec["groups"].items():
        if g.get("manual"):report[group]="manual";continue
        group_changes=[]; group_rows=[]
        for item in g["files"]:
            dest=item["destination"]
            if dest.startswith("/") or ".." in Path(dest).parts:raise ValueError("invalid destination")
            data=render(ROOT,item); desired=git_sha(data)
            actual=files.get(dest,{}).get("sha")
            baseline=oldfiles.get(dest,{}).get("sha",item["baseline"])
            state=classify(actual,desired,baseline);group_rows.append(state)
            if state=="outdated":group_changes.append(blob(dest,data,files[dest]["mode"]))
            if state!="conflict":
                if state=="outdated" or dest not in oldfiles:
                    newfiles[dest]={"sha":desired,"source":item["source"],"commit":sha}
        if "conflict" in group_rows:
            report[group]="conflict";blocked=True;continue
        report[group]="outdated" if group_changes else "current"
        entries.extend(group_changes)
        if group_changes and g.get("legacyLock"):
            lp=g["legacyLock"];legacy=file_json(repo,lp,head)
            if legacy.get("source")!=SOURCE:raise RuntimeError("invalid legacy lock")
            legacy["commit"]=sha
            if "files" in legacy:
                for row in legacy["files"]:
                    match=next((x for x in g["files"] if x["destination"]==row["destination"]),None)
                    if match:row["sha"]=git_sha(render(ROOT,match))
            elif "sha" in legacy:
                match=next(x for x in g["files"] if x["destination"]==legacy["destination"])
                legacy["sha"]=git_sha(render(ROOT,match))
            entries.append(blob(lp,as_bytes(legacy),files[lp]["mode"]))
    print(name+": "+json.dumps(report,ensure_ascii=False),flush=True)
    if blocked: raise RuntimeError("local edits/missing paths; no writes to this host")
    if not apply or not entries:return report
    entries.append(blob(LOCK,as_bytes({"schema":1,"source":SOURCE,"files":newfiles})))
    # Never force; a concurrent divergent commit makes the final update fail.
    if api(repo,"git/ref/heads/"+branch)["object"]["sha"]!=head:raise RuntimeError("host HEAD changed")
    if api(SOURCE,"git/ref/heads/main")["object"]["sha"]!=sha:raise RuntimeError("source moved before write")
    t=api(repo,"git/trees","POST",{"base_tree":tree_sha,"tree":entries})
    c=api(repo,"git/commits","POST",{"message":"chore(mykit): sync tested component snapshots "+sha[:12],"tree":t["sha"],"parents":[head]})
    api(repo,"git/refs/heads/"+branch,"PATCH",{"sha":c["sha"],"force":False})
    print("  committed "+c["sha"],flush=True)
    return report
def approved_specs(registry, policy):
    if registry.get("schema")!=1 or registry.get("source")!=SOURCE:
        raise ValueError("invalid source catalog")
    specs={}
    for dest, allow in policy.items():
        if dest not in {"myplan","mywork","tablegame","bettergame","aw-android","dual-sub-replay"}:raise ValueError("unapproved destination repo")
        spec=registry["hosts"].get(dest) or registry["hosts"][allow["catalog"]]
        branch="master" if dest=="aw-android" else "main"
        if spec.get("branch")!=branch or allow.get("branch","main")!=branch:raise ValueError("unapproved destination branch")
        groups={}
        for name, expected in allow["groups"].items():
            conf=spec["groups"].get(name)
            if not conf or conf.get("manual"):continue
            if conf.get("legacyLock")!=expected["legacyLock"]:raise ValueError("lock scope changed; review required")
            rows=[]
            for expected_row in expected["files"]:
                matches=[item for item in conf["files"] if all(item.get(k)==v for k,v in expected_row.items()) and item.get("profile")==expected_row.get("profile")]
                if len(matches)!=1 or not re.fullmatch(r"[a-f0-9]{40}",matches[0]["baseline"]):
                    raise ValueError("component scope changed; review required")
                rows.append(matches[0])
            if len(rows)!=len(conf["files"]):raise ValueError("new paths require review")
            groups[name]={**conf,"files":rows}
        if any(not g.get("manual") and name not in allow["groups"] for name,g in spec["groups"].items()):
            raise ValueError("new automatic groups require review")
        specs[dest]={"branch":branch,"groups":groups}
    return specs

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--commit",required=True)
    p.add_argument("--mode",choices=["preview","apply"],default="preview")
    p.add_argument("--repo",choices=["all","myplan","mywork","tablegame"],default="all")
    args=p.parse_args()
    if not re.fullmatch("[0-9a-f]{40}",args.commit):p.error("full SHA required")
    import subprocess
    if subprocess.check_output(["git","rev-parse","HEAD"],cwd=ROOT,text=True).strip()!=args.commit:
        raise RuntimeError("checkout does not match snapshot")
    if api(SOURCE,"git/ref/heads/main")["object"]["sha"]!=args.commit:
        raise RuntimeError("snapshot is no longer current main")
    def read_json(path):
        if path.is_symlink() or ROOT not in path.resolve().parents:raise ValueError("unsafe catalog file")
        return json.loads(path.read_text())
    policy=json.loads(Path(__file__).with_name("allowlist.json").read_text())
    specs=approved_specs(read_json(ROOT/"dependencies/hosts.json"),policy)
    for spec in specs.values():
        for g in spec["groups"].values():
            for f in g["files"]:render(ROOT,f) # Verify the complete snapshot before any host write.
    failed=False
    for name,spec in specs.items():
        if args.repo not in {"all",name}:continue
        if not spec["groups"]:print(name+": manual review");continue
        try:sync_host(name,spec,args.commit,args.mode=="apply")
        except (RuntimeError,ValueError) as e:
            print(name+": "+str(e),file=sys.stderr);failed=True
        except urllib.error.HTTPError as e:
            print(name+": GitHub HTTP "+str(e.code),file=sys.stderr);failed=True
        except Exception:
            print(name+": synchronization error; no automatic retry",file=sys.stderr);failed=True
    return int(failed)
if __name__=="__main__":sys.exit(main())
