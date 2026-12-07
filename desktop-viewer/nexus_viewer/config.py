import json
import os
from pathlib import Path


class Config:
    APP_NAME = "nexus-viewer"

    def __init__(self):
        config_root = Path(os.environ.get("XDG_CONFIG_HOME", Path.home() / ".config"))
        self.config_dir = config_root / self.APP_NAME
        self.config_file = self.config_dir / "settings.json"
        self._data = self._load()

    def _load(self) -> dict:
        if self.config_file.exists():
            try:
                with self.config_file.open("r", encoding="utf-8") as file:
                    return json.load(file)
            except (json.JSONDecodeError, OSError):
                return {}
        return {}

    def _save(self) -> None:
        self.config_dir.mkdir(parents=True, exist_ok=True)
        temp_file = self.config_file.with_suffix(".tmp")
        with temp_file.open("w", encoding="utf-8") as file:
            json.dump(self._data, file, ensure_ascii=False, indent=2)
        temp_file.replace(self.config_file)
        try:
            os.chmod(self.config_file, 0o600)
        except OSError:
            pass

    def get(self, key: str, default=None):
        return self._data.get(key, default)

    def set(self, key: str, value) -> None:
        self._data[key] = value
        self._save()

    def set_many(self, values: dict) -> None:
        self._data.update(values)
        self._save()


def download_dir() -> Path:
    path = os.environ.get("NEXUS_VIEWER_DOWNLOAD_DIR")
    if path:
        directory = Path(path)
    else:
        directory = Path.home() / "Pictures" / "NexusViewer"
    directory.mkdir(parents=True, exist_ok=True)
    return directory
