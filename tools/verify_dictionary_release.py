"""Verify a release against authoritative maintenance data and optional source archive."""
import argparse
import json
import sqlite3
import tempfile
import zipfile
from contextlib import closing
from pathlib import Path

import dictionary_pack as pack
import dictionary_sources as sources
import dictionary_workspace as workspace


def verify(data,release,source_archive=None):
    workspace.verify(data,deep=False)
    index=pack.load_json((release/"index.json").read_text(encoding="utf8"))
    manifest=pack.load_json((data/"manifest.json").read_text(encoding="utf8"))
    pack.require(index["maintenanceManifestSha256"]==sources.sha256_file(data/"manifest.json"),"发布记录与维护源不一致")
    checks={}
    with tempfile.TemporaryDirectory(prefix="release-verify-") as tmp:
        for key,info in index["dictionaries"].items():
            artifact=release/info["file"]
            pack.require(workspace.metadata(artifact)=={k:info[k] for k in ("bytes","sha256")},"发布包校验失败："+key)
            folder=Path(tmp)/key
            with zipfile.ZipFile(artifact) as z:
                pack.require(z.testzip() is None,"ZIP 校验失败")
                spec=pack.load_json(z.read("manifest.json").decode("utf8"))
                for name,expected in spec["files"].items():
                    content=z.read(name)
                    import hashlib
                    pack.require(len(content)==expected["bytes"] and hashlib.sha256(content).hexdigest()==expected["sha256"],"包内文件校验失败")
                z.extract("dictionary.sqlite",folder)
            expected_count=0
            with closing(sqlite3.connect(folder/"dictionary.sqlite")) as db:
                pack.require(db.execute("PRAGMA integrity_check").fetchone()[0]=="ok","数据库损坏")
                db.execute("CREATE INDEX verification_entry_keys ON lookup_keys(entry_id)")
                ids=pack.validate_manifest({k:v for k,v in spec.items() if k not in ("databaseVersion","entryCount","files")})
                for file in sorted((data/manifest["dictionaries"][key]["path"]/"entries").glob("*.jsonl.gz")):
                    for row in workspace.records(file):
                        if row.get("isExcluded",False) or not row["entry"]["senses"]:continue
                        expected,_=workspace.compact_entry(row["entry"])
                        actual=db.execute("SELECT payload_json FROM entries WHERE entry_id=?",(expected["id"],)).fetchone()
                        pack.require(actual and pack.load_json(actual[0])==expected,"运行词条与维护数据不一致："+expected["headword"])
                        pack.validate_entry(expected,ids)
                        expected_keys=set(pack.lookup_keys(expected))
                        keys={x[0] for x in db.execute("SELECT lookup_key FROM lookup_keys WHERE entry_id=?",(expected["id"],))}
                        pack.require(keys==expected_keys,"查询索引不一致："+expected["headword"])
                        expected_count+=1
                count=db.execute("SELECT count(*) FROM entries").fetchone()[0]
                pack.require(count==expected_count==info["entries"]==spec["entryCount"],"发布条目数量不一致")
                checks[key]={"entries":count,"contentAndLookupVerified":True}
    if source_archive:
        with zipfile.ZipFile(source_archive) as z:
            pack.require(z.testzip() is None,"维护源备份损坏")
            archived=pack.load_json(z.read("manifest.json").decode("utf8"))
            pack.require(archived==manifest,"维护备份与当前数据不一致")
            pack.require(set(z.namelist())==set(manifest["files"])|{"manifest.json"},"维护备份文件集合不一致")
    return {"verified":True,"dictionaries":checks,"sourceArchiveVerified":bool(source_archive)}


if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--data",type=Path,default=workspace.DEFAULT_DATA)
    p.add_argument("--release",type=Path,default=workspace.DEFAULT_OUTPUT)
    p.add_argument("--source-archive",type=Path)
    a=p.parse_args()
    print(json.dumps(verify(a.data,a.release,a.source_archive),ensure_ascii=False,indent=2))
