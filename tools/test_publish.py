import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import publish


class PublisherTest(unittest.TestCase):
    def test_old_deployment_cannot_trigger_upload(self):
        db = "https://test-db.invalid"
        endpoint = "https://script.google.com/macros/s/test/exec"
        with patch.dict(os.environ, {"BATAREI_UPLOADER_URL": endpoint, "BATAREI_UPLOADER_TOKEN": "test-token"}), \
                patch.object(publish, "get_properties", return_value={"dbUrl": db}), \
                patch.object(publish, "check_release_config"), \
                patch.object(publish, "object_response", return_value={"error": "auth"}) as call:
            with self.assertRaisesRegex(ValueError, "развёртывание"):
                publish.publish(Path("unused.apk"), ("com.example.gauges", 44, "0.44"), "")
            call.assert_called_once_with(endpoint, {"token": "test-token", "action": "status", "db": db})

    def test_changed_download_leaves_firebase_announcement_untouched(self):
        db = "https://test-db.invalid"
        with tempfile.TemporaryDirectory() as work:
            apk = Path(work) / "app.apk"
            apk.write_bytes(b"expected")
            with patch.dict(os.environ, {
                "BATAREI_UPLOADER_URL": "https://script.google.com/macros/s/test/exec",
                "BATAREI_UPLOADER_TOKEN": "test-token",
            }), patch.object(publish, "get_properties", return_value={"dbUrl": db}), \
                    patch.object(publish, "check_release_config"), \
                    patch.object(publish, "object_response", side_effect=[
                        {"protocol": 2}, {"code": 42}, {"id": "test-file"},
                    ]) as call, patch.object(publish, "request", return_value=b"different"):
                with self.assertRaisesRegex(ValueError, "Объявление не обновлено"):
                    publish.publish(apk, ("com.example.gauges", 44, "0.44"), "")
                self.assertEqual(call.call_count, 3)
                self.assertNotIn("action", call.call_args.args[1])


if __name__ == "__main__":
    unittest.main()
