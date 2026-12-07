import socket
import threading
from io import BytesIO
from typing import Callable, Optional

from PIL import Image


class MjpegReader:
    def __init__(
        self,
        host: str,
        port: int,
        token: str,
        on_frame: Callable[[Image.Image], None],
        on_error: Callable[[str], None],
    ):
        self.host = host
        self.port = port
        self.token = token
        self.on_frame = on_frame
        self.on_error = on_error
        self._stop = threading.Event()
        self._thread: Optional[threading.Thread] = None
        self._socket: Optional[socket.socket] = None

    def start(self) -> None:
        if self._thread is not None and self._thread.is_alive():
            return
        self._stop.clear()
        self._thread = threading.Thread(target=self._run, name="MjpegReader", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        sock = self._socket
        if sock is not None:
            try:
                sock.close()
            except OSError:
                pass
        thread = self._thread
        if thread is not None:
            thread.join(timeout=2)
        self._socket = None
        self._thread = None

    def is_running(self) -> bool:
        return self._thread is not None and self._thread.is_alive()

    def _run(self) -> None:
        try:
            self._read_stream()
        except Exception as error:
            if not self._stop.is_set():
                self.on_error(str(error) or "Ошибка видеопотока")

    def _read_stream(self) -> None:
        sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        sock.settimeout(6)
        sock.connect((self.host, self.port))
        sock.settimeout(20)
        self._socket = sock

        request = (
            f"GET /video.mjpeg HTTP/1.1\r\n"
            f"Host: {self.host}:{self.port}\r\n"
            f"Authorization: Bearer {self.token}\r\n"
            f"Connection: close\r\n\r\n"
        )
        sock.sendall(request.encode("utf-8"))

        file = sock.makefile("rb")
        status = self._read_line(file)
        if status is None or " 200 " not in status:
            raise RuntimeError(f"Видео недоступно: {status}")

        boundary: Optional[str] = None
        while True:
            line = self._read_line(file)
            if line is None:
                raise RuntimeError("Поток прервался до тела ответа")
            if line == "":
                break
            lowered = line.lower()
            if lowered.startswith("content-type:"):
                marker = "boundary="
                idx = line.find(marker)
                if idx >= 0:
                    boundary = line[idx + len(marker) :].strip()

        if not boundary:
            raise RuntimeError("Не найдена граница MJPEG")

        while not self._stop.is_set():
            line = self._read_line(file)
            if line is None:
                break
            if not line.startswith("--") or boundary not in line:
                continue

            length = 0
            while True:
                line = self._read_line(file)
                if line is None:
                    raise RuntimeError("Поток прервался в заголовках кадра")
                if line == "":
                    break
                lowered = line.lower()
                if lowered.startswith("content-length:"):
                    try:
                        length = int(line.split(":", 1)[1].strip())
                    except ValueError:
                        raise RuntimeError("Некорректный Content-Length")

            if length <= 0 or length > 4 * 1024 * 1024:
                raise RuntimeError("Слишком большой или пустой кадр")

            jpeg = file.read(length)
            if len(jpeg) != length:
                raise RuntimeError("Поток оборвался при чтении кадра")

            # CRLF after frame body
            file.read(2)

            image = Image.open(BytesIO(jpeg))
            if not self._stop.is_set():
                self.on_frame(image)

    @staticmethod
    def _read_line(file) -> Optional[str]:
        data = bytearray()
        while True:
            byte = file.read(1)
            if not byte:
                if not data:
                    return None
                break
            if byte == b"\n":
                break
            if byte != b"\r":
                data.extend(byte)
            if len(data) > 8192:
                raise RuntimeError("Слишком длинная строка заголовка")
        return data.decode("utf-8")
