"""Create a bounded cleanup manifest after final source and packages are verified."""
import argparse
import json
from pathlib import Path

import dictionary_pack as pack
import dictionary_sources as sources
import dictionary_workspace as workspace
import verify_dictionary_release as release_check

ROOT=Path(__file__).resolve().parents[1]


def plan(output,archive):
    data=workspace.DEFAULT_DATA;release=workspace.DEFAULT_OUTPUT
    result=release_check.verify(data,release,archive)
    candidates=[]
    pool=[ROOT/"build/dictionary-sources",ROOT/"build/dictionary-maintenance",ROOT/"build/dictionary-reports"]
    pool.extend(p for p in (ROOT/"build/dictionaries").iterdir() if p.resolve()!=release.resolve())
    pool.extend(p for p in (ROOT/"tmp").glob("dictionary-*") if p.is_file() and (p.suffix in (".zip",".gz")))
    for p in pool:
        if not p.exists():continue
        resolved=p.resolve()
        pack.require(resolved.is_relative_to(ROOT) and not resolved.is_relative_to(data) and not resolved.is_relative_to(release),"清理路径越界")
        paths=[p,*list(p.rglob("*"))] if p.is_dir() else [p]
        pack.require(not any(x.is_symlink() or (hasattr(x,"is_junction") and x.is_junction()) for x in paths),"清理目录包含符号链接或连接点")
        size=sum(x.stat().st_size for x in paths if x.is_file())
        candidates.append({"relativePath":p.relative_to(ROOT).as_posix(),"bytes":size,"kind":"directory" if p.is_dir() else "file"})
    manifest={"workspace":str(ROOT),"verified":result,"dataManifestSha256":sources.sha256_file(data/"manifest.json"),
              "sourceArchive":str(archive.resolve()),"sourceArchiveSha256":sources.sha256_file(archive),
              "candidates":candidates,"totalBytes":sum(x["bytes"] for x in candidates),
              "keep":[str(data),str(release)],"note":"仅清理词典研究与构建材料；维护数据、当前发布包、独立源备份、工具与格式样例保留。"}
    sources.write_json(output,manifest)
    return {"plan":str(output),"targets":len(candidates),"totalBytes":manifest["totalBytes"]}


if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--archive",type=Path,required=True)
    p.add_argument("--output",type=Path,default=workspace.DEFAULT_OUTPUT/"cleanup-plan.json")
    a=p.parse_args()
    print(json.dumps(plan(a.output,a.archive),ensure_ascii=False,indent=2))
