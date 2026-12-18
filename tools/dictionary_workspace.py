"""Maintain compressed JSONL dictionaries and build independent read-only releases."""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import os
import shutil
import sqlite3
import tempfile
import zipfile
from contextlib import closing
from pathlib import Path

import dictionary_pack as pack
import dictionary_sources as sources
import dictionary_source_fields as source_fields

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_DATA = ROOT / "dictionaries/data"
DEFAULT_OUTPUT = ROOT / "build/dictionaries/releases"


def records(path):
    opener = gzip.open if path.suffix == ".gz" else open
    with opener(path, "rb") as stream:
        for number, raw in enumerate(stream, 1):
            pack.require(len(raw) <= 1024 * 1024, f"维护记录过大：{path.name}:{number}")
            row = pack.load_json(raw.decode("utf8"))
            yield source_fields.expand(row) if "fieldEncoding" in row else row


def write_records(path, values):
    path.parent.mkdir(parents=True, exist_ok=True)
    count, size = 0, 0
    with path.open("wb") as raw:
        with gzip.GzipFile(filename="",mode="wb",fileobj=raw,mtime=0,compresslevel=9) as stream:
            for value in values:
                data=pack.json_bytes(value)
                stream.write(data)
                count+=1
                size+=len(data)
    return {"rows":count,"uncompressedBytes":size,"bytes":path.stat().st_size,"sha256":sources.sha256_file(path)}


def metadata(path):
    return {"bytes":path.stat().st_size,"sha256":sources.sha256_file(path)}


def refresh(data):
    path=data/"manifest.json"
    manifest=pack.load_json(path.read_text(encoding="utf8"))
    datasets = [(info, data/info["path"]/"entries") for info in manifest["dictionaries"].values()]
    datasets.extend((info, data/"sources"/name/"records") for name, info in manifest.get("sources", {}).items())
    for info, folder in datasets:
        total=0;shards=[]
        for file in sorted(folder.glob("*.jsonl.gz")):
            rows_count=0;raw_bytes=0
            with gzip.open(file,"rb") as stream:
                for raw in stream:rows_count+=1;raw_bytes+=len(raw)
            shards.append({"file":file.name,"rows":rows_count,"uncompressedBytes":raw_bytes,**metadata(file)})
            total+=rows_count
        info["records"]=total;info["shards"]=shards
    manifest["files"]={p.relative_to(data).as_posix():metadata(p) for p in sorted(data.rglob("*")) if p.is_file() and p!=path}
    sources.write_json(path,manifest)
    return manifest


def verify(data, *, deep=True):
    manifest=pack.load_json((data/"manifest.json").read_text(encoding="utf8"))
    actual={p.relative_to(data).as_posix() for p in data.rglob("*") if p.is_file() and p!=data/"manifest.json"}
    pack.require(actual==set(manifest["files"]),"维护数据的文件集合不一致")
    for name, expected in manifest["files"].items():
        path=(data/name).resolve()
        pack.require(path.is_relative_to(data.resolve()) and metadata(path)==expected,"维护文件校验失败："+name)
    for source, info in manifest.get("sources", {}).items():
        folder = data/"sources"/source/"records"
        pack.require({p.name for p in folder.glob("*.jsonl.gz")} == {s["file"] for s in info["shards"]}, "来源分片清单不一致："+source)
        for shard in info["shards"]:
            name = (folder/shard["file"]).relative_to(data).as_posix()
            pack.require({k:shard[k] for k in ("bytes", "sha256")} == manifest["files"][name], "来源分片元数据不一致："+name)
        pack.require(sum(s["rows"] for s in info["shards"]) == info["records"], "来源条数清单不一致："+source)
    counts={}
    for key,info in manifest["dictionaries"].items():
        folder=data/info["path"]
        dictionary=pack.load_json((folder/"manifest.json").read_text(encoding="utf8"))
        ids=pack.validate_manifest(dictionary)
        seen=set()
        for file in sorted((folder/"entries").glob("*.jsonl.gz")):
            for row in records(file):
                pack.require(type(row.get("isExcluded",False)) is bool,"排除标记必须为布尔值")
                if manifest.get("maintenanceProfile")=="final-dictionaries-only":
                    pack.require(set(row)=={"entry"},"最终维护记录只能包含 entry")
                    pack.require(bool(row["entry"]["senses"]),"最终维护词条必须有解释")
                entry=row["entry"]
                pack.validate_entry(entry,ids)
                pack.require(entry["id"] not in seen,"维护词条 ID 重复")
                pack.require(entry["headword"]!="𱎚","用户删除的词头被重新引入")
                seen.add(entry["id"])
        counts[key]=len(seen)
    if deep:
        for file in sorted((data/"sources").rglob("*.jsonl.gz")):
            for _ in records(file):pass
        for file in sorted((data/"reviews").glob("*.jsonl.gz")):
            for _ in records(file):pass
    return {"verified":True,"files":len(actual),"dictionaryEntries":counts}


def compact_entry(entry):
    entry=json.loads(json.dumps(entry,ensure_ascii=False))
    def short(kind,value):
        return value if len(value)<=18 else kind+"_"+hashlib.sha256(value.encode()).hexdigest()[:16]
    original=entry["id"]
    entry["id"]=short("e",original)
    readings={r["id"]:short("r",r["id"]) for r in entry["readings"]}
    pack.require(len(set(readings.values()))==len(readings),"运行时读音 ID 冲突")
    sense_ids={s["id"]:short("s",s["id"]) for s in entry["senses"]}
    pack.require(len(set(sense_ids.values()))==len(sense_ids),"运行时义项 ID 冲突")
    for r in entry["readings"]:r["id"]=readings[r["id"]]
    for s in entry["senses"]:
        s["id"]=sense_ids[s["id"]]
        s["readingIds"]=[readings[x] for x in s["readingIds"]]
    return entry,{"sourceEntryId":original,"runtimeEntryId":entry["id"],"readings":readings,"senses":sense_ids}


def build(data,output,version,dictionary=None):
    data,output=data.resolve(),output.resolve()
    pack.require(not output.is_relative_to(data) and not data.is_relative_to(output),"发布目录不能与维护数据重叠")
    verify(data,deep=False)
    pack.require(not output.exists(),"发布目录已存在，请使用新目录")
    pack.integer(version,"dataVersion")
    manifest=pack.load_json((data/"manifest.json").read_text(encoding="utf8"))
    output.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="dictionary-release-",dir=output.parent) as tmp:
        root=Path(tmp); staged=root/"release"; staged.mkdir()
        catalog={"format":"dictionary-release-catalog","version":1,"dataVersion":version,"dictionaries":{}}
        final_only=manifest.get("maintenanceProfile")=="final-dictionaries-only"
        if not final_only:(staged/"provenance").mkdir()
        for key,info in manifest["dictionaries"].items():
            if dictionary is not None and key!=dictionary:continue
            folder=data/info["path"]
            source=root/key
            (source/"entries").mkdir(parents=True)
            shutil.copytree(folder/"licenses",source/"licenses")
            spec=pack.load_json((folder/"manifest.json").read_text(encoding="utf8"))
            spec.update(dataVersion=version,sampleData=False)
            sources.write_json(source/"manifest.json",spec)
            maps=[];count=0;omitted=0;keys=set()
            with (source/"entries/part-0001.jsonl").open("wb") as stream:
                for path in sorted((folder/"entries").glob("*.jsonl.gz")):
                    for row in records(path):
                        entry=row["entry"]
                        if row.get("isExcluded",False) or not entry["senses"]:
                            omitted+=1;continue
                        entry,mapping=compact_entry(entry)
                        pack.require(entry["id"] not in keys,"运行时词条 ID 冲突")
                        keys.add(entry["id"])
                        if not final_only:maps.append(mapping)
                        stream.write(pack.json_bytes(entry));count+=1
            print("正在构建 "+key+"："+str(count)+" 条",flush=True)
            target=staged/(key+".dictpack")
            release=pack.build(source,target)
            with zipfile.ZipFile(target) as z:
                pack.require(z.testzip() is None,"词典包损坏")
                extracted=root/(key+"-check")
                z.extract("dictionary.sqlite",extracted)
                with closing(sqlite3.connect(extracted/"dictionary.sqlite")) as db:
                    pack.require(db.execute("PRAGMA integrity_check").fetchone()[0]=="ok","SQLite 校验失败")
                    pack.require(db.execute("SELECT count(*) FROM entries").fetchone()[0]==count,"条目计数错误")
            if not final_only:write_records(staged/"provenance"/(key+"-ids.jsonl.gz"),maps)
            catalog["dictionaries"][key]={"dictionaryId":spec["dictionaryId"],"file":target.name,"entries":count,"omitted":omitted,
                **metadata(target),"sqliteBytes":release["files"]["dictionary.sqlite"]["bytes"],"dataVersion":version}
        catalog["maintenanceManifestSha256"]=sources.sha256_file(data/"manifest.json")
        sources.write_json(staged/"index.json",catalog)
        staged.replace(output)
    return catalog


def find(data,key,word):
    root=data/"dictionaries"/key/"entries"
    matches=[]
    for path in sorted(root.glob("*.jsonl.gz")):
        for row in records(path):
            if pack.key_for(word) in pack.lookup_keys(row["entry"]):matches.append(row)
    reviews=[]
    review=data/"reviews"/("en-targets.jsonl.gz" if key=="en-zh" else "zh-targets.jsonl.gz")
    if review.exists():
        for row in records(review):
            if pack.key_for(row["headword"])==pack.key_for(word):reviews.append(row)
    return {"dictionary":key,"matches":matches,"reviews":reviews}


def update(data,key,entry_file,excluded):
    """Replace or append a maintenance entry; publisher operation, never an app user edit."""
    value=pack.load_json(entry_file.read_text(encoding="utf8"))
    final_only=pack.load_json((data/"manifest.json").read_text(encoding="utf8")).get("maintenanceProfile")=="final-dictionaries-only"
    folder=data/"dictionaries"/key
    spec=pack.load_json((folder/"manifest.json").read_text(encoding="utf8"))
    pack.validate_entry(value,pack.validate_manifest(spec))
    if final_only and not excluded:pack.require(bool(value["senses"]),"最终维护词条必须有解释")
    paths=sorted((folder/"entries").glob("*.jsonl.gz"))
    chosen=None
    for path in paths:
        for row in records(path):
            if row["entry"]["id"]==value["id"]:
                pack.require(chosen is None,"维护 ID 不唯一")
                chosen=path
    chosen=chosen or paths[-1]
    chosen_excluded=excluded
    if chosen_excluded is None:
        chosen_excluded=False
        review=data/"reviews"/("en-targets.jsonl.gz" if key=="en-zh" else "zh-targets.jsonl.gz")
        if review.exists():
            for row in records(review):
                if pack.key_for(row["headword"])==pack.key_for(value["headword"]):
                    chosen_excluded=bool(row.get("isExcluded"));break
        for row in records(chosen):
            if row["entry"]["id"]==value["id"]:chosen_excluded=row.get("isExcluded",False)
    with tempfile.TemporaryDirectory(prefix="edit-",dir=folder) as tmp:
        out=Path(tmp)/chosen.name
        def values():
            replaced=False
            for row in records(chosen):
                if row["entry"]["id"]==value["id"]:
                    if final_only:
                        replaced=True
                        if not chosen_excluded:yield {"entry":value}
                        continue
                    row={**row,"entry":value,"isExcluded":bool(chosen_excluded),"reviewStatus":"maintainer-edited","sources":value["sourceRefs"]};replaced=True
                yield row
            if not replaced:
                if final_only:
                    if not chosen_excluded:yield {"entry":value}
                else:yield {"entry":value,"isExcluded":bool(chosen_excluded),"reviewStatus":"maintainer-added","sources":value["sourceRefs"]}
        write_records(out,values())
        out.replace(chosen)
    refresh(data)
    if final_only:return {"updated":value["headword"],"dictionary":key,"removed":bool(chosen_excluded)}
    return {"updated":value["headword"],"dictionary":key,"isExcluded":bool(chosen_excluded)}


def archive(data,output):
    pack.require(not output.resolve().is_relative_to(data.resolve()),"维护备份不能放入维护主目录")
    verify(data,deep=False)
    pack.require(not output.exists(),"维护备份已存在")
    output.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="maintenance-archive-",dir=output.parent) as tmp:
        staged=Path(tmp)/"source.zip"
        with zipfile.ZipFile(staged,"w",compression=zipfile.ZIP_DEFLATED,compresslevel=9) as z:
            for path in sorted(data.rglob("*")):
                if not path.is_file():continue
                info=zipfile.ZipInfo(path.relative_to(data).as_posix(),(1980,1,1,0,0,0))
                info.compress_type=zipfile.ZIP_STORED if path.suffix==".gz" else zipfile.ZIP_DEFLATED
                info.external_attr=0o100644<<16
                with path.open("rb") as f,z.open(info,"w") as dest:shutil.copyfileobj(f,dest)
        with zipfile.ZipFile(staged) as z:pack.require(z.testzip() is None,"维护备份校验失败")
        staged.replace(output)
    return {"archive":str(output),**metadata(output)}


def main():
    p=argparse.ArgumentParser()
    p.add_argument("--data",type=Path,default=DEFAULT_DATA)
    s=p.add_subparsers(dest="command",required=True)
    s.add_parser("verify")
    b=s.add_parser("build");b.add_argument("--output",type=Path,default=DEFAULT_OUTPUT);b.add_argument("--data-version",type=int,required=True)
    b.add_argument("--dictionary",choices=("zh-zh","zh-en","en-zh"))
    f=s.add_parser("find");f.add_argument("dictionary",choices=("zh-zh","zh-en","en-zh"));f.add_argument("word")
    u=s.add_parser("upsert");u.add_argument("dictionary",choices=("zh-zh","zh-en","en-zh"));u.add_argument("entry",type=Path)
    state=u.add_mutually_exclusive_group()
    state.add_argument("--excluded",action="store_const",const=True,default=None)
    state.add_argument("--included",dest="excluded",action="store_const",const=False)
    aparser=s.add_parser("archive");aparser.add_argument("--output",type=Path,required=True)
    a=p.parse_args()
    if a.command=="verify":r=verify(a.data)
    elif a.command=="build":r=build(a.data,a.output,a.data_version,a.dictionary)
    elif a.command=="find":r=find(a.data,a.dictionary,a.word)
    elif a.command=="upsert":r=update(a.data,a.dictionary,a.entry,a.excluded)
    else:r=archive(a.data,a.output)
    print(json.dumps(r,ensure_ascii=False,indent=2))


if __name__=="__main__":main()
