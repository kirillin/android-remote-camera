import queue
import threading
import tkinter as tk
from datetime import datetime
from io import BytesIO
from pathlib import Path
from tkinter import ttk

from PIL import Image, ImageTk

from .api import ApiClient, ApiError, normalize_host, parse_port, safe_filename
from .config import Config, download_dir
from .mjpeg import MjpegReader


class NexusViewerApp:
    def __init__(self, root: tk.Tk):
        self.root = root
        self.root.title("Nexus Viewer")
        self.root.minsize(640, 480)
        self.config = Config()
        self.api: ApiClient | None = None
        self.mjpeg: MjpegReader | None = None
        self.queue: queue.Queue[dict] = queue.Queue()
        self.photo_image: ImageTk.PhotoImage | None = None
        self.photos: list[dict] = []

        self._build_ui()
        self._restore_fields()
        self._poll_queue()
        self.root.protocol("WM_DELETE_WINDOW", self._on_close)

    def _build_ui(self) -> None:
        padding = {"padx": 8, "pady": 4}

        # Connection
        conn = ttk.LabelFrame(self.root, text="Подключение")
        conn.pack(fill=tk.X, **padding)

        ttk.Label(conn, text="Адрес:").grid(row=0, column=0, sticky=tk.W)
        self.host_entry = ttk.Entry(conn, width=24)
        self.host_entry.grid(row=0, column=1, sticky=tk.EW, **padding)

        ttk.Label(conn, text="Порт:").grid(row=0, column=2, sticky=tk.W)
        self.port_entry = ttk.Entry(conn, width=8)
        self.port_entry.grid(row=0, column=3, sticky=tk.W, **padding)

        ttk.Label(conn, text="Токен:").grid(row=1, column=0, sticky=tk.W)
        self.token_entry = ttk.Entry(conn, width=40, show="*")
        self.token_entry.grid(row=1, column=1, columnspan=3, sticky=tk.EW, **padding)

        self.connect_btn = ttk.Button(conn, text="Подключить", command=self._connect)
        self.connect_btn.grid(row=0, column=4, rowspan=2, sticky=tk.NSEW, **padding)

        conn.columnconfigure(1, weight=1)

        # Status
        self.status_var = tk.StringVar(value="Не подключено")
        status = ttk.Label(self.root, textvariable=self.status_var, anchor=tk.W)
        status.pack(fill=tk.X, **padding)

        # Video
        video_frame = ttk.LabelFrame(self.root, text="Видео")
        video_frame.pack(fill=tk.BOTH, expand=True, **padding)

        self.video_label = ttk.Label(video_frame, relief=tk.SUNKEN, anchor=tk.CENTER)
        self.video_label.pack(fill=tk.BOTH, expand=True)

        video_controls = ttk.Frame(video_frame)
        video_controls.pack(fill=tk.X, **padding)

        self.start_video_btn = ttk.Button(video_controls, text="Смотреть видео", command=self._start_video)
        self.start_video_btn.pack(side=tk.LEFT, **padding)
        self.stop_video_btn = ttk.Button(video_controls, text="Остановить видео", command=self._stop_video)
        self.stop_video_btn.pack(side=tk.LEFT, **padding)
        self.snapshot_btn = ttk.Button(video_controls, text="Сделать фото", command=self._take_snapshot)
        self.snapshot_btn.pack(side=tk.LEFT, **padding)

        # Settings
        settings_frame = ttk.LabelFrame(self.root, text="Настройки камеры")
        settings_frame.pack(fill=tk.X, **padding)

        ttk.Label(settings_frame, text="Интервал, мин:").grid(row=0, column=0, sticky=tk.W)
        self.interval_entry = ttk.Entry(settings_frame, width=8)
        self.interval_entry.grid(row=0, column=1, sticky=tk.W, **padding)

        ttk.Label(settings_frame, text="Лимит, МБ:").grid(row=0, column=2, sticky=tk.W)
        self.limit_entry = ttk.Entry(settings_frame, width=8)
        self.limit_entry.grid(row=0, column=3, sticky=tk.W, **padding)

        ttk.Label(settings_frame, text="Качество JPEG:").grid(row=0, column=4, sticky=tk.W)
        self.quality_entry = ttk.Entry(settings_frame, width=8)
        self.quality_entry.grid(row=0, column=5, sticky=tk.W, **padding)

        self.apply_btn = ttk.Button(settings_frame, text="Применить", command=self._apply_settings)
        self.apply_btn.grid(row=0, column=6, sticky=tk.W, **padding)

        # Photos
        photos_frame = ttk.LabelFrame(self.root, text="Сохранённые фото")
        photos_frame.pack(fill=tk.BOTH, expand=True, **padding)

        list_controls = ttk.Frame(photos_frame)
        list_controls.pack(fill=tk.X, **padding)
        self.refresh_photos_btn = ttk.Button(list_controls, text="Обновить список", command=self._refresh_photos)
        self.refresh_photos_btn.pack(side=tk.LEFT, **padding)
        self.download_btn = ttk.Button(list_controls, text="Скачать выбранное", command=self._download_selected)
        self.download_btn.pack(side=tk.LEFT, **padding)

        self.photo_list = tk.Listbox(photos_frame)
        self.photo_list.pack(fill=tk.BOTH, expand=True, **padding)
        self.photo_list.bind("<Double-Button-1>", lambda event: self._download_selected())

    def _restore_fields(self) -> None:
        self.host_entry.insert(0, self.config.get("host", "192.168.88.30"))
        self.port_entry.insert(0, str(self.config.get("port", 8080)))
        self.token_entry.insert(0, self.config.get("token", ""))
        self.interval_entry.insert(0, str(self.config.get("interval", 0)))
        self.limit_entry.insert(0, str(self.config.get("limitMb", 1024)))
        self.quality_entry.insert(0, str(self.config.get("quality", 70)))

    def _make_api(self) -> ApiClient:
        host = normalize_host(self.host_entry.get())
        port = parse_port(self.port_entry.get())
        token = self.token_entry.get().strip()
        if not host:
            raise ApiError("Введите адрес камеры")
        if not token:
            raise ApiError("Введите токен")
        self.config.set_many({"host": host, "port": port, "token": token})
        return ApiClient(host, port, token)

    def _connect(self) -> None:
        self._stop_video()
        try:
            self.api = self._make_api()
        except ApiError as error:
            self.status_var.set(str(error))
            return
        self.status_var.set("Подключение...")
        self._run_in_thread(self._fetch_status)

    def _fetch_status(self) -> None:
        if self.api is None:
            return
        try:
            code, body = self.api.get_json("/status")
            if code != 200:
                self.queue.put({"type": "error", "message": f"HTTP {code}"})
                return
            self.queue.put({"type": "status", "body": body})
            self._refresh_photos()
        except ApiError as error:
            self.queue.put({"type": "error", "message": str(error)})

    def _start_video(self) -> None:
        if self.mjpeg is not None and self.mjpeg.is_running():
            return
        try:
            self.api = self._make_api()
        except ApiError as error:
            self.status_var.set(str(error))
            return
        self.status_var.set("Запуск видео...")
        self.mjpeg = MjpegReader(
            self.api.host,
            self.api.port,
            self.api.token,
            on_frame=self._on_frame,
            on_error=self._on_video_error,
        )
        self.mjpeg.start()

    def _stop_video(self) -> None:
        if self.mjpeg is not None:
            self.mjpeg.stop()
            self.mjpeg = None
        self.status_var.set("Видео остановлено")

    def _take_snapshot(self) -> None:
        if self.api is None:
            self.status_var.set("Сначала подключитесь")
            return
        self.status_var.set("Создаю фото...")
        self._run_in_thread(self._download_snapshot, self.api)

    def _download_snapshot(self, api: ApiClient) -> None:
        try:
            code, body = api.request("GET", "/snapshot.jpg")
            if code != 200:
                self.queue.put({"type": "error", "message": f"HTTP {code}"})
                return
            path = self._save_jpeg(body, "snapshot")
            image = Image.open(BytesIO(body))
            self.queue.put({"type": "snapshot", "image": image, "path": str(path)})
            self._refresh_photos()
        except Exception as error:
            self.queue.put({"type": "error", "message": str(error)})

    def _apply_settings(self) -> None:
        if self.api is None:
            self.status_var.set("Сначала подключитесь")
            return
        try:
            interval = int(self.interval_entry.get())
            limit_mb = int(self.limit_entry.get())
            quality = int(self.quality_entry.get())
        except ValueError:
            self.status_var.set("Настройки должны быть целыми числами")
            return
        self.config.set_many({"interval": interval, "limitMb": limit_mb, "quality": quality})
        self.status_var.set("Применение настроек...")
        self._run_in_thread(self._send_settings, self.api, interval, limit_mb, quality)

    def _send_settings(self, api: ApiClient, interval: int, limit_mb: int, quality: int) -> None:
        try:
            code, body = api.post_settings(interval, limit_mb, quality)
            if code != 200:
                self.queue.put({"type": "error", "message": f"HTTP {code}"})
                return
            self.queue.put({"type": "status", "body": body})
        except ApiError as error:
            self.queue.put({"type": "error", "message": str(error)})

    def _refresh_photos(self) -> None:
        if self.api is None:
            return
        self._run_in_thread(self._load_photos, self.api)

    def _load_photos(self, api: ApiClient) -> None:
        try:
            code, body = api.get_json("/photos")
            if code != 200:
                self.queue.put({"type": "error", "message": f"HTTP {code}"})
                return
            photos = body.get("photos", [])
            self.queue.put({"type": "photos", "photos": photos})
        except ApiError as error:
            self.queue.put({"type": "error", "message": str(error)})

    def _download_selected(self) -> None:
        selection = self.photo_list.curselection()
        if not selection or not self.photos:
            return
        photo = self.photos[selection[0]]
        if self.api is None:
            return
        self._run_in_thread(self._download_photo, self.api, photo["name"])

    def _download_photo(self, api: ApiClient, name: str) -> None:
        try:
            import urllib.parse

            path = f"/photo?name={urllib.parse.quote(name, safe='')}".replace("%20", "+")
            code, body = api.request("GET", path)
            if code != 200:
                self.queue.put({"type": "error", "message": f"HTTP {code}"})
                return
            base = name
            if base.lower().endswith(".jpg"):
                base = base[:-4]
            save_path = self._save_jpeg(body, base)
            self.queue.put({"type": "saved", "path": str(save_path)})
        except Exception as error:
            self.queue.put({"type": "error", "message": str(error)})

    def _save_jpeg(self, data: bytes, prefix: str) -> Path:
        directory = download_dir()
        stamp = datetime.now().strftime("%Y%m%d_%H%M%S")
        name = f"{safe_filename(prefix)}_{stamp}.jpg"
        path = directory / name
        path.write_bytes(data)
        return path

    def _on_frame(self, image: Image.Image) -> None:
        self.queue.put({"type": "frame", "image": image})

    def _on_video_error(self, message: str) -> None:
        self.queue.put({"type": "error", "message": message})

    def _run_in_thread(self, target, *args) -> None:
        threading.Thread(target=target, args=args, daemon=True).start()

    def _poll_queue(self) -> None:
        try:
            while True:
                message = self.queue.get_nowait()
                self._handle_message(message)
        except queue.Empty:
            pass
        self.root.after(50, self._poll_queue)

    def _handle_message(self, message: dict) -> None:
        msg_type = message.get("type")

        if msg_type == "status":
            body = message["body"]
            self.interval_entry.delete(0, tk.END)
            self.interval_entry.insert(0, str(body.get("intervalMinutes", 0)))
            self.limit_entry.delete(0, tk.END)
            self.limit_entry.insert(0, str(body.get("limitMb", 1024)))
            self.quality_entry.delete(0, tk.END)
            self.quality_entry.insert(0, str(body.get("quality", 70)))
            error = body.get("lastError")
            text = (
                f"Подключено. Фото: {body.get('photoCount', 0)}, "
                f"{body.get('storageBytes', 0) // 1024 // 1024} МБ"
            )
            if body.get("streaming"):
                text += ". Видео активно."
            if error:
                text += f" | Ошибка камеры: {error}"
            self.status_var.set(text)

        elif msg_type == "frame":
            self._show_image(message["image"])
            self.status_var.set("Видео активно")

        elif msg_type == "snapshot":
            self._show_image(message["image"])
            self.status_var.set(f"Фото сохранено: {message['path']}")

        elif msg_type == "photos":
            self.photos = message["photos"]
            self.photo_list.delete(0, tk.END)
            for photo in self.photos:
                size_kb = photo.get("size", 0) // 1024
                self.photo_list.insert(tk.END, f"{photo['name']} ({size_kb} KB)")

        elif msg_type == "saved":
            self.status_var.set(f"Фото сохранено: {message['path']}")

        elif msg_type == "error":
            self.status_var.set(message["message"])

    def _show_image(self, image: Image.Image) -> None:
        width = max(self.video_label.winfo_width(), 320)
        height = max(self.video_label.winfo_height(), 240)
        resized = self._fit_image(image, width, height)
        self.photo_image = ImageTk.PhotoImage(resized)
        self.video_label.configure(image=self.photo_image)

    @staticmethod
    def _fit_image(image: Image.Image, width: int, height: int) -> Image.Image:
        ratio = min(width / image.width, height / image.height)
        new_width = max(1, int(image.width * ratio))
        new_height = max(1, int(image.height * ratio))
        return image.resize((new_width, new_height), Image.Resampling.LANCZOS)

    def _on_close(self) -> None:
        self._stop_video()
        self.root.destroy()


def main() -> None:
    root = tk.Tk()
    NexusViewerApp(root)
    root.mainloop()
