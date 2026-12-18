"""Measure source directory, isolated Git blob pack and full JSON maintenance SQLite."""
import argparse
import gzip
import json
import sqlite3
import subprocess
import tempfile
from pathlib import Path

import dictionary_pack as pack
import dictionary_sources as sources
import dictionary_workspace as workspace


def measure(data,report):
    files=sorted(p for p in data.rglob("*") if p.is_file())
    result={"sourceFiles":len(files),"sourceDirectoryBytes":sum(p.stat().st_size for p in files)}
    with tempfile.TemporaryDirectory(prefix="dictionary-storage-") as tmp:
        root=Path(tmp);repo=root/"git";repo.mkdir()
        subprocess.run(["git","init","--quiet",str(repo)],check=True,capture_output=True)
        hashes=subprocess.run(["git","-C",str(repo),"hash-object","-w","--stdin-paths"],
            input="".join(str(p.resolve())+"\n" for p in files),text=True,capture_output=True,check=True).stdout.splitlines()
        with (root/"source.pack").open("wb") as stream:
            subprocess.run(["git","-C",str(repo),"pack-objects","--stdout","--window=0"],
                input=("\n".join(sorted(set(hashes)))+"\n").encode(),stdout=stream,stderr=subprocess.PIPE,check=True)
        result["gitInitialBlobPackBytes"]=(root/"source.pack").stat().st_size
        result["gitUniqueBlobs"]=len(set(hashes))
        print("临时 Git 打包完成",flush=True)
        database=root/"maintenance.sqlite"
        db=sqlite3.connect(database)
        try:
            db.executescript("""PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA cache_size=-32768;
                CREATE TABLE records(dataset TEXT,ordinal INTEGER,headword TEXT,entry_id TEXT,is_excluded INTEGER,payload_json TEXT NOT NULL,
                PRIMARY KEY(dataset,ordinal)) WITHOUT ROWID;
                CREATE TABLE files(path TEXT PRIMARY KEY,body BLOB NOT NULL) WITHOUT ROWID;""")
            count=0;unpacked=0
            for path in files:
                rel=path.relative_to(data).as_posix()
                if path.name.endswith(".jsonl.gz"):
                    for number,row in enumerate(workspace.records(path),1):
                        entry=row.get("entry") or {}
                        if not isinstance(entry,dict):entry={}
                        head=row.get("headword",row.get("word",entry.get("headword")))
                        entry_id=row.get("entryId",entry.get("id"))
                        head=head if isinstance(head,str) else None
                        entry_id=entry_id if isinstance(entry_id,str) else None
                        payload=pack.json_bytes(row).decode().strip()
                        db.execute("INSERT INTO records VALUES (?,?,?,?,?,?)",(rel,number,head,entry_id,int(bool(row.get("isExcluded"))),payload))
                        count+=1;unpacked+=len(payload.encode())
                elif path.suffix==".jsonl":
                    for number,row in enumerate(workspace.records(path),1):
                        payload=pack.json_bytes(row).decode().strip()
                        db.execute("INSERT INTO records VALUES (?,?,?,?,?,?)",(rel,number,row.get("headword"),row.get("id"),int(bool(row.get("isExcluded"))),payload))
                        count+=1;unpacked+=len(payload.encode())
                else:db.execute("INSERT INTO files VALUES (?,?)",(rel,path.read_bytes()))
            db.executescript("CREATE INDEX headword_lookup ON records(headword,dataset); CREATE INDEX entry_lookup ON records(entry_id,dataset);")
            db.commit();db.execute("VACUUM")
            pack.require(db.execute("PRAGMA integrity_check").fetchone()[0]=="ok","测量数据库完整性失败")
            result["sqliteObjects"]=[{"name":name,"pagesBytes":pages,"payloadBytes":payload,"unusedBytes":unused}
                for name,pages,payload,unused in db.execute("SELECT name,sum(pgsize),sum(payload),sum(unused) FROM dbstat GROUP BY name ORDER BY sum(pgsize) DESC")]
        finally:db.close()
        result.update(sqliteRecords=count,sqliteBytes=database.stat().st_size,sqliteJsonPayloadBytes=unpacked)
    result["notes"]=["Git 仅在临时仓库存储数据文件的唯一 blob，无历史版本，不含少量树/提交/索引开销。",
                     "SQLite 保存全部来源、正式词条、审核和溯源 JSON，加词头/ID索引；是可编辑全量维护库估计，不是阅读器词库。"]
    sources.write_json(report,result)
    return result


if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--data",type=Path,default=workspace.DEFAULT_DATA)
    p.add_argument("--report",type=Path,default=workspace.DEFAULT_OUTPUT/"maintenance-storage-report.json")
    a=p.parse_args()
    print(json.dumps(measure(a.data,a.report),ensure_ascii=False,indent=2))
