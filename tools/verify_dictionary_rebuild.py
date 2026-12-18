"""Restore a source archive and prove the packages rebuild without research inputs."""
import argparse
import json
import tempfile
import zipfile
from pathlib import Path

import dictionary_pack as pack
import dictionary_sources as sources
import dictionary_workspace as workspace
import verify_dictionary_release as checker


def verify(archive,release,report):
    original=pack.load_json((release/"index.json").read_text(encoding="utf8"))
    with tempfile.TemporaryDirectory(prefix="dictionary-independent-rebuild-") as tmp:
        root=Path(tmp);data=root/"data"
        with zipfile.ZipFile(archive) as z:
            for name in z.namelist():
                path=(data/name).resolve()
                pack.require(path.is_relative_to(data.resolve()),"备份路径越界")
            z.extractall(data)
        source_check=workspace.verify(data)
        rebuilt=workspace.build(data,root/"release",original["dataVersion"])
        verified=checker.verify(data,root/"release")
        comparisons={}
        for key,before in original["dictionaries"].items():
            after=rebuilt["dictionaries"][key]
            pack.require(before["sha256"]==after["sha256"] and before["bytes"]==after["bytes"],"独立重建产物不同："+key)
            comparisons[key]={"entries":after["entries"],"sha256":after["sha256"],"byteIdentical":True}
    result={"verified":True,"sourceArchive":str(archive),"sourceArchiveSha256":sources.sha256_file(archive),
            "sourceCheck":source_check,"packages":comparisons,"contentCheck":verified,
            "note":"在上游下载和旧快照清理后，从备份解压并独立构建，三份产物逐字节一致。"}
    sources.write_json(report,result)
    return result


if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--archive",type=Path,default=workspace.DEFAULT_OUTPUT/"maintenance-v4.source.zip")
    p.add_argument("--release",type=Path,default=workspace.DEFAULT_OUTPUT)
    p.add_argument("--report",type=Path,default=workspace.DEFAULT_OUTPUT/"validation-report.json")
    a=p.parse_args()
    print(json.dumps(verify(a.archive,a.release,a.report),ensure_ascii=False,indent=2))
