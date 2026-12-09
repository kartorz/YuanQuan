"""Photo storage and persistent splits, also usable without TensorFlow."""
import hashlib
import io
import random
import sqlite3
import uuid
from contextlib import contextmanager
from datetime import datetime, timezone
from pathlib import Path

from PIL import Image, ImageOps

Image.MAX_IMAGE_PIXELS = 25_000_000
MAX_UPLOAD = 15 * 1024 * 1024


def now():
    return datetime.now(timezone.utc).isoformat()


class Dataset:
    def __init__(self, root):
        self.root = Path(root).resolve()
        (self.root / "photos").mkdir(parents=True, exist_ok=True)
        with self.connect() as db:
            db.executescript("""
                PRAGMA journal_mode=WAL;
                CREATE TABLE IF NOT EXISTS labels(name TEXT PRIMARY KEY);
                CREATE TABLE IF NOT EXISTS photos(
                    id TEXT PRIMARY KEY, sha256 TEXT UNIQUE NOT NULL,
                    path TEXT NOT NULL, label TEXT NOT NULL REFERENCES labels(name),
                    captured_at TEXT NOT NULL, uploaded_at TEXT NOT NULL,
                    source TEXT NOT NULL, split TEXT
                        CHECK(split IN ('train','val','test')));
            """)

    @contextmanager
    def connect(self):
        db = sqlite3.connect(self.root / "dataset.sqlite3", timeout=30)
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA foreign_keys=ON")
        try:
            with db:
                yield db
        finally:
            db.close()

    def add_labels(self, labels):
        labels = [s.strip() for s in labels]
        if any(not s or len(s) > 80 or any(ord(c) < 32 for c in s) for s in labels):
            raise ValueError("标签不能为空、包含控制字符或超过 80 个字符")
        with self.connect() as db:
            db.executemany("INSERT OR IGNORE INTO labels VALUES (?)", [(s,) for s in labels])

    def labels(self):
        with self.connect() as db:
            return [r[0] for r in db.execute("SELECT name FROM labels ORDER BY name")]

    def add_photo(self, content, label, captured_at=None, source="phone"):
        if len(content) > MAX_UPLOAD:
            raise ValueError("照片超过 15 MB")
        if label not in self.labels():
            raise ValueError("未知标签，请先在电脑端添加标签")
        with Image.open(io.BytesIO(content)) as original:
            if original.width * original.height > 25_000_000:
                raise ValueError("图片超过 2500 万像素，请先缩小")
            photo = ImageOps.exif_transpose(original).convert("RGB")
            digest = hashlib.sha256(
                f"{photo.width}x{photo.height}:".encode() + photo.tobytes()
            ).hexdigest()
        # Serialize duplicate detection and insertion across concurrent uploads.
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            existing = db.execute("SELECT * FROM photos WHERE sha256=?", (digest,)).fetchone()
            if existing:
                if existing["label"] != label:
                    raise ValueError(f"同一照片已标注为 {existing['label']}，请在电脑端纠正")
                return dict(existing), False
            photo_id = uuid.uuid4().hex
            path = f"photos/{photo_id}.jpg"
            photo.save(self.root / path, "JPEG", quality=95)
            try:
                db.execute("INSERT INTO photos VALUES (?,?,?,?,?,?,?,NULL)",
                           (photo_id, digest, path, label, captured_at or now(), now(), source))
                db.commit()
            except Exception:
                (self.root / path).unlink(missing_ok=True)
                raise
            return dict(db.execute("SELECT * FROM photos WHERE id=?", (photo_id,)).fetchone()), True

    def rows(self):
        with self.connect() as db:
            return [dict(r) for r in db.execute("SELECT * FROM photos ORDER BY id")]

    def assign_splits(self):
        """Initial stratified 60/20/20 split; existing assignments never move."""
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            for label in self.labels():
                rows = db.execute("SELECT * FROM photos WHERE label=? ORDER BY sha256", (label,)).fetchall()
                if not rows:
                    # Labels can be reserved before any photo is taken; they stay out of training.
                    continue
                if len(rows) < 5:
                    raise ValueError(f"类别 {label} 只有 {len(rows)} 张；每类至少 5 张，建议 30 张以上")
                fresh = [r for r in rows if r["split"] is None]
                if len(fresh) == len(rows):
                    random.Random(42).shuffle(fresh)
                    n = max(1, round(len(fresh) * .2))
                    assignments = ["test"] * n + ["val"] * n + ["train"] * (len(fresh) - 2 * n)
                else:
                    assignments = []
                    for r in fresh:
                        bucket = int(r["sha256"][:8], 16) % 10
                        assignments.append("train" if bucket < 6 else "val" if bucket < 8 else "test")
                db.executemany("UPDATE photos SET split=? WHERE id=?",
                               [(s, r["id"]) for r, s in zip(fresh, assignments)])

    def relabel(self, photo_id, label):
        if label not in self.labels():
            raise ValueError("未知标签")
        with self.connect() as db:
            cursor = db.execute("UPDATE photos SET label=? WHERE id=?", (label, photo_id))
            if not cursor.rowcount:
                raise ValueError("照片 ID 不存在")

    def remove_labels(self, labels):
        """Delete labels only when no photo uses them; all-or-nothing."""
        labels = [s.strip() for s in labels]
        if not labels:
            return
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            for label in labels:
                used = db.execute("SELECT COUNT(*) FROM photos WHERE label=?", (label,)).fetchone()[0]
                if used:
                    raise ValueError(f"类别 {label} 还有 {used} 张照片，请先删除这些照片")
                if not db.execute("DELETE FROM labels WHERE name=?", (label,)).rowcount:
                    raise ValueError(f"标签 {label} 不存在")

    def remove_photos(self, photo_ids):
        """Delete photo rows, then their files. Returns (removed, missing, failed)."""
        removed, missing = [], []
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            for photo_id in photo_ids:
                row = db.execute("SELECT path FROM photos WHERE id=?", (photo_id,)).fetchone()
                if not row:
                    missing.append(photo_id)
                    continue
                db.execute("DELETE FROM photos WHERE id=?", (photo_id,))
                removed.append(row["path"])
        failed = []
        for path in removed:
            file = (self.root / path).resolve()
            if not file.is_relative_to(self.root):
                failed.append((path, "路径不在数据目录内"))
                continue
            try:
                file.unlink(missing_ok=True)
            except OSError as exc:
                failed.append((path, str(exc)))
        return removed, missing, failed

    def stats(self):
        with self.connect() as db:
            return [dict(r) for r in db.execute("""
                SELECT label, COALESCE(split,'unassigned') AS split, COUNT(*) AS count
                FROM photos GROUP BY label,split ORDER BY label,split
            """)]
