import json
import urllib.error
import urllib.request
from typing import Optional


class ApiError(Exception):
    pass


class ApiClient:
    def __init__(self, host: str, port: int, token: str):
        self.host = host
        self.port = port
        self.token = token

    def request(self, method: str, path: str, timeout: int = 15) -> tuple[int, bytes]:
        url = f"http://{self.host}:{self.port}{path}"
        req = urllib.request.Request(
            url,
            method=method,
            headers={
                "Authorization": f"Bearer {self.token}",
                "Connection": "close",
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=timeout) as response:
                return response.status, response.read()
        except urllib.error.HTTPError as error:
            body = error.read()
            return error.code, body
        except urllib.error.URLError as error:
            raise ApiError(self._url_error_message(error)) from error

    def get_json(self, path: str, timeout: int = 15) -> tuple[int, dict]:
        code, body = self.request("GET", path, timeout)
        if code != 200:
            return code, {}
        try:
            return code, json.loads(body.decode("utf-8"))
        except (json.JSONDecodeError, UnicodeDecodeError) as error:
            raise ApiError(f"Некорректный ответ сервера: {error}") from error

    def post_settings(self, interval: int, limit_mb: int, quality: int) -> tuple[int, dict]:
        path = f"/settings?interval={interval}&limitMb={limit_mb}&quality={quality}"
        return self.get_json(path)

    @staticmethod
    def _url_error_message(error: urllib.error.URLError) -> str:
        reason = error.reason
        message = str(reason) if reason is not None else str(error)
        lowered = message.lower()
        if "refused" in lowered or "no route" in lowered:
            return f"Не удалось подключиться к камере: {message}"
        if "timeout" in lowered:
            return f"Таймаут соединения: {message}"
        return f"Ошибка сети: {message}"


def normalize_host(value: str) -> str:
    host = value.strip()
    if host.startswith("http://"):
        host = host[7:]
    elif host.startswith("https://"):
        host = host[8:]
    while host.endswith("/"):
        host = host[:-1]
    return host


def parse_port(value: str) -> int:
    try:
        port = int(value.strip())
        if not 1 <= port <= 65535:
            raise ValueError()
        return port
    except ValueError as error:
        raise ApiError("Порт должен быть числом от 1 до 65535") from error


def safe_filename(prefix: str) -> str:
    return "".join(char if char.isalnum() or char in "-_" else "_" for char in prefix)
