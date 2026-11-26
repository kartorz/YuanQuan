"""Dataset administration: run python desktop/dataset.py --help."""
import argparse
import json
from pathlib import Path
from data import Dataset


def main():
    parser = argparse.ArgumentParser(description="家庭图片数据集管理")
    parser.add_argument("--data", default="data")
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("labels").add_argument("names", nargs="+")
    sub.add_parser("import").add_argument("folder", type=Path)
    sub.add_parser("stats")
    sub.add_parser("manifest")
    edit = sub.add_parser("relabel")
    edit.add_argument("id")
    edit.add_argument("label")
    args = parser.parse_args()
    ds = Dataset(args.data)
    if args.command == "labels":
        ds.add_labels(args.names)
        print(json.dumps(ds.labels(), ensure_ascii=False))
    elif args.command == "import":
        if not args.folder.is_dir():
            parser.error("导入文件夹不存在")
        count = 0
        for folder in sorted(args.folder.iterdir()):
            if not folder.is_dir():
                continue
            ds.add_labels([folder.name])
            for path in sorted(folder.iterdir()):
                if path.suffix.lower() in {".jpg", ".jpeg", ".png", ".webp"}:
                    _, created = ds.add_photo(path.read_bytes(), folder.name, source=str(path))
                    count += created
        print(f"新增 {count} 张照片")
    elif args.command == "relabel":
        ds.relabel(args.id, args.label)
        print("标签已修改；数据集划分保持不变")
    else:
        print(json.dumps(ds.rows() if args.command == "manifest" else ds.stats(),
                         ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
