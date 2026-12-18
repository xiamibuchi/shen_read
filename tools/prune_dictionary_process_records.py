"""Remove research/process records while preserving every lexical and review record."""
import argparse
import hashlib
import json
import shutil
import tempfile
from pathlib import Path

import dictionary_pack as pack
import dictionary_sources as sources
import dictionary_workspace as workspace
import verify_dictionary_release as release_check

ROOT=Path(__file__).resolve().parents[1]
PROCESS_PATHS=(
    "provenance/reports",
    "provenance/english-inflections/build-report.json",
    "provenance/zhwiktionary/supplement.jsonl.gz",
    "provenance/zhwiktionary/common",
    "reviews/zdic-review.jsonl.gz",
    "reviews/zdic-uncertain.jsonl.gz",
    "reviews/zdic-manual-marks.jsonl.gz",
)
RELEASE_LOGS=("cleanup-plan.json","cleanup-receipt.json","maintenance-storage-report.json","validation-report.json")
RECORD_PROCESS_FIELDS={"line","readingIds","senseIds","recordSha256","omittedSenses"}


def trim_source_record(row):
    return {k:v for k,v in row.items() if k not in RECORD_PROCESS_FIELDS}


def directory_bytes(path):
    return sum(p.stat().st_size for p in path.rglob("*") if p.is_file())


def safe_target(base,relative):
    target=(base/relative).resolve()
    pack.require(target.is_relative_to(base.resolve()) and target!=base.resolve(),"清理路径越界")
    if target.exists():
        paths=[target,*target.rglob("*")] if target.is_dir() else [target]
        pack.require(not any(p.is_symlink() or (hasattr(p,"is_junction") and p.is_junction()) for p in paths),"目标包含连接点")
    return target


def prune(data,release,archive):
    data,release,archive=data.resolve(),release.resolve(),archive.resolve()
    pack.require(data.is_relative_to(ROOT) and release.is_relative_to(ROOT) and archive.is_relative_to(release),"只能整理当前工作区的词典数据和备份")
    workspace.verify(data)
    index=pack.load_json((release/"index.json").read_text(encoding="utf8"))
    before=directory_bytes(data)
    protected={p.relative_to(data).as_posix():sources.sha256_file(p)
        for parent in ("sources","dictionaries","references")
        for p in (data/parent).rglob("*") if p.is_file()}
    for name in ("reviews/en-targets.jsonl.gz","reviews/zh-targets.jsonl.gz","provenance/zh-zh-fields.jsonl.gz",
                 "provenance/english-inflections/merge-map.jsonl.gz","provenance/cc-cedict/entry-merges.jsonl.gz",
                 "provenance/cc-cedict/references.jsonl.gz","provenance/zhwiktionary/reading-supplements.jsonl.gz",
                 "provenance/zhwiktionary/redirects.jsonl.gz","editorial-decisions.json"):
        path=data/name
        if path.exists():protected[name]=sources.sha256_file(path)
    with tempfile.TemporaryDirectory(prefix="dictionary-process-prune-",dir=ROOT/"build") as tmp:
        root=Path(tmp).resolve();staged=root/"data"
        print("复制并整理维护数据……",flush=True)
        shutil.copytree(data,staged)
        removed=[]
        for name in PROCESS_PATHS:
            target=safe_target(staged,name)
            if not target.exists():continue
            size=directory_bytes(target) if target.is_dir() else target.stat().st_size
            removed.append({"path":name,"bytes":size})
            if target.is_dir():shutil.rmtree(target)
            else:target.unlink()
        attribution=staged/"provenance/zhwiktionary/records.jsonl.gz"
        original_attribution_bytes=attribution.stat().st_size
        count={"before":0,"after":0}
        def minimized():
            seen=set()
            for row in workspace.records(attribution):
                count["before"]+=1
                row=trim_source_record(row)
                signature=hashlib.sha256(pack.json_bytes(row)).digest()
                if signature in seen:continue
                seen.add(signature);count["after"]+=1
                yield row
        replacement=root/"source-attribution.jsonl.gz"
        workspace.write_records(replacement,minimized())
        replacement.replace(attribution)
        manifest=pack.load_json((staged/"manifest.json").read_text(encoding="utf8"))
        manifest["processRecords"]="转换、抓取、比较和核查过程记录已清理；仅保留词条、字段来源、来源页面、词形关系及当前审核标记。"
        sources.write_json(staged/"manifest.json",manifest)
        workspace.refresh(staged)
        for name,digest in protected.items():
            pack.require(sources.sha256_file(staged/name)==digest,"需要保留的数据发生变化："+name)
        workspace.verify(staged)
        print("验证三本词典重新生成后保持一致……",flush=True)
        rebuilt=workspace.build(staged,root/"release-check",index["dataVersion"])
        release_check.verify(staged,root/"release-check")
        for key,info in index["dictionaries"].items():
            pack.require(rebuilt["dictionaries"][key]["sha256"]==info["sha256"],"词典内容或索引发生变化："+key)
        newarchive=root/"maintenance.source.zip"
        workspace.archive(staged,newarchive)
        release_check.verify(staged,root/"release-check",newarchive)
        after=directory_bytes(staged)
        # Swaps stay on the same filesystem. Validate every recursive move target
        # before moving, and keep originals until source, release and backup agree.
        olddata=root/"old-data";oldarchive=root/"old-source.zip"
        pack.require(olddata.resolve().is_relative_to(root) and oldarchive.resolve().is_relative_to(root),"交换路径越界")
        original_index=(release/"index.json").read_bytes()
        try:
            data.replace(olddata)
            staged.replace(data)
            archive.replace(oldarchive)
            newarchive.replace(archive)
            index["maintenanceManifestSha256"]=sources.sha256_file(data/"manifest.json")
            sources.write_json(release/"index.json",index)
            release_check.verify(data,release,archive)
        except BaseException:
            if olddata.exists():
                if data.exists():shutil.rmtree(safe_target(ROOT,data.relative_to(ROOT)))
                olddata.replace(data)
            if oldarchive.exists():
                if archive.exists():archive.unlink()
                oldarchive.replace(archive)
            (release/"index.json").write_bytes(original_index)
            raise
        deleted_release_logs=[]
        for name in RELEASE_LOGS:
            target=safe_target(release,name)
            if target.exists():target.unlink();deleted_release_logs.append(name)
        result={"removedProcessPaths":removed,"sourceAttribution":{"recordsBefore":count["before"],"recordsAfter":count["after"],
                    "bytesBefore":original_attribution_bytes,"bytesAfter":attribution.stat().st_size if attribution.exists() else (data/"provenance/zhwiktionary/records.jsonl.gz").stat().st_size},
                "sourceBytesBefore":before,"sourceBytesAfter":after,"sourceBytesSaved":before-after,
                "backupBytes":archive.stat().st_size,"protectedFilesUnchanged":len(protected),"allPackagesByteIdentical":True,
                "releaseProcessLogsRemoved":deleted_release_logs}
        # No process report is written back into the cleaned workspace.
    return result


if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--data",type=Path,default=workspace.DEFAULT_DATA)
    p.add_argument("--release",type=Path,default=workspace.DEFAULT_OUTPUT)
    p.add_argument("--archive",type=Path,default=workspace.DEFAULT_OUTPUT/"maintenance-v4.source.zip")
    a=p.parse_args()
    print(json.dumps(prune(a.data,a.release,a.archive),ensure_ascii=False,indent=2))
