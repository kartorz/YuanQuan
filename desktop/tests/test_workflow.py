import hashlib
import io
import json
import sys
import tempfile
import unittest
import urllib.parse
import zipfile
from pathlib import Path

from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from data import Dataset
from server import Handler


def picture(color):
    output = io.BytesIO()
    Image.new("RGB", (32, 24), color).save(output, "PNG")
    return output.getvalue()


class DatasetTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.ds = Dataset(self.temp.name)
        self.ds.add_labels(["猫", "dog"])

    def populate(self):
        for i in range(10):
            self.ds.add_photo(picture((i, 0, 0)), "猫")
            self.ds.add_photo(picture((i, 1, 0)), "dog")

    def test_duplicates_and_conflicting_labels(self):
        first, created = self.ds.add_photo(picture("red"), "猫")
        second, created_again = self.ds.add_photo(picture("red"), "猫")
        self.assertTrue(created)
        self.assertFalse(created_again)
        self.assertEqual(first["id"], second["id"])
        with self.assertRaisesRegex(ValueError, "已标注"):
            self.ds.add_photo(picture("red"), "dog")
        self.assertEqual(len(self.ds.rows()), 1)

    def test_persistent_splits_new_data_and_relabel(self):
        self.populate()
        self.ds.assign_splits()
        initial = {r["id"]: r["split"] for r in self.ds.rows()}
        for label in self.ds.labels():
            self.assertEqual({r["split"] for r in self.ds.rows() if r["label"] == label},
                             {"train", "val", "test"})
        self.ds.add_photo(picture("blue"), "猫")
        self.ds.assign_splits()
        reopened = Dataset(self.temp.name)
        current = {r["id"]: r["split"] for r in reopened.rows()}
        self.assertTrue(all(current[k] == value for k, value in initial.items()))
        photo_id = next(iter(initial))
        reopened.relabel(photo_id, "dog")
        self.assertEqual(next(r for r in reopened.rows() if r["id"] == photo_id)["split"], initial[photo_id])

    def test_split_failure_rolls_back_all_labels(self):
        for i in range(8):
            self.ds.add_photo(picture((i, 0, 0)), "dog")
        for i in range(3):
            self.ds.add_photo(picture((i, 2, 0)), "猫")
        with self.assertRaises(ValueError):
            self.ds.assign_splits()
        self.assertTrue(all(r["split"] is None for r in self.ds.rows()))

    def test_reserved_label_without_photos_is_skipped(self):
        self.populate()
        self.ds.add_labels(["bird"])
        self.ds.assign_splits()
        self.assertEqual({r["split"] for r in self.ds.rows() if r["label"] == "bird"}, set())
        for label in ("猫", "dog"):
            self.assertEqual({r["split"] for r in self.ds.rows() if r["label"] == label},
                             {"train", "val", "test"})

    def test_labels_added_elsewhere_are_visible_and_idempotent(self):
        other = Dataset(self.temp.name)
        other.add_labels(["bird", "bird"])
        self.assertIn("bird", self.ds.labels())

    def test_remove_labels_only_when_empty(self):
        self.ds.add_labels(["bird"])
        self.ds.remove_labels(["bird"])
        self.assertNotIn("bird", self.ds.labels())
        self.ds.add_photo(picture("red"), "猫")
        with self.assertRaisesRegex(ValueError, "还有 1 张"):
            self.ds.remove_labels(["dog", "猫"])
        self.assertIn("dog", self.ds.labels())  # batch rolled back

    def test_remove_photos_deletes_rows_and_files(self):
        row, _ = self.ds.add_photo(picture("red"), "猫")
        path = self.ds.root / row["path"]
        self.assertTrue(path.exists())
        removed, missing, failed = self.ds.remove_photos([row["id"], "nope"])
        self.assertEqual(removed, [row["path"]])
        self.assertEqual(missing, ["nope"])
        self.assertEqual(failed, [])
        self.assertFalse(path.exists())
        self.assertEqual(self.ds.rows(), [])
        self.ds.remove_labels(["猫"])
        self.assertNotIn("猫", self.ds.labels())

    def test_orientation_is_normalized(self):
        output = io.BytesIO()
        photo = Image.new("RGB", (40, 20), "red")
        exif = Image.Exif()
        exif[274] = 6
        photo.save(output, "JPEG", exif=exif)
        row, _ = self.ds.add_photo(output.getvalue(), "猫")
        with Image.open(self.ds.root / row["path"]) as saved:
            self.assertEqual(saved.size, (20, 40))
            self.assertNotIn(274, saved.getexif())


class MemoryConnection:
    """Feed real HTTP bytes into the handler without requiring socket permissions."""
    def __init__(self, request):
        self.request = request
        self.response = bytearray()

    def makefile(self, mode, *args):
        return io.BytesIO(self.request)

    def sendall(self, data):
        self.response.extend(data)

    def settimeout(self, timeout):
        pass


class ServerTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.ds = Dataset(Path(self.temp.name) / "data")
        self.ds.add_labels(["猫", "dog"])
        self.runs = Path(self.temp.name) / "runs"

    def request(self, path, data=None, auth=True):
        method = "POST" if data is not None else "GET"
        headers = f"{method} {path} HTTP/1.0\r\nHost: localhost\r\n"
        if auth:
            headers += "Authorization: Bearer test-token\r\n"
        if data is not None:
            headers += f"Content-Length: {len(data)}\r\nContent-Type: image/jpeg\r\n"
        connection = MemoryConnection((headers + "\r\n").encode() + (data or b""))
        Handler(connection, ("127.0.0.1", 12345), object(), dataset=self.ds,
                runs=self.runs, token="test-token")
        header, body = bytes(connection.response).split(b"\r\n\r\n", 1)
        length = next(line for line in header.split(b"\r\n") if line.startswith(b"Content-Length:"))
        self.assertEqual(int(length.split(b":")[1]), len(body))
        return int(header.split(b" ")[1]), body

    def test_auth_and_unicode_labels(self):
        self.assertEqual(self.request("/health", auth=False)[0], 200)
        self.assertEqual(self.request("/labels", auth=False)[0], 401)
        status, body = self.request("/labels")
        self.assertEqual(status, 200)
        self.assertIn("猫", json.loads(body)["labels"])

    def test_upload_retry_conflict_and_invalid_photo(self):
        path = "/photos?" + urllib.parse.urlencode({"label": "猫"})
        status, first = self.request(path, picture("red"))
        self.assertEqual(status, 201)
        status, second = self.request(path, picture("red"))
        self.assertEqual(status, 200)
        self.assertEqual(json.loads(first)["id"], json.loads(second)["id"])
        self.assertEqual(self.request("/photos?label=dog", picture("red"))[0], 400)
        self.assertEqual(self.request(path, b"not an image")[0], 400)
        self.assertEqual(self.request("/photos?label=unknown", picture("green"))[0], 400)
        self.assertEqual(len(self.ds.rows()), 1)

    def test_download_returns_one_complete_published_bundle(self):
        self.assertEqual(self.request("/model")[0], 404)
        run = self.runs / "example"
        run.mkdir(parents=True)
        model = b"fake model used only to test HTTP transport"
        metadata = {"sha256": hashlib.sha256(model).hexdigest(), "labels": ["dog", "猫"]}
        with zipfile.ZipFile(run / "bundle.zip", "w") as archive:
            archive.writestr("model.tflite", model)
            archive.writestr("metadata.json", json.dumps(metadata))
        (self.runs / "current.json").write_text(json.dumps({"run_id": "example"}))
        status, body = self.request("/model")
        self.assertEqual(status, 200)
        with zipfile.ZipFile(io.BytesIO(body)) as archive:
            downloaded = archive.read("model.tflite")
            info = json.loads(archive.read("metadata.json"))
            self.assertEqual(hashlib.sha256(downloaded).hexdigest(), info["sha256"])


if __name__ == "__main__":
    unittest.main()
