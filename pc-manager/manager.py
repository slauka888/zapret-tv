import concurrent.futures
import ipaddress
import os
import queue
import re
import socket
import subprocess
import sys
import threading
import time
import zipfile
from pathlib import Path
import tkinter as tk
from tkinter import filedialog, messagebox, ttk

APP_TITLE = "Zapret TV — PC Manager"
PACKAGES = ("com.zapret.tv.debug", "com.zapret.tv")
PORT = 5555
IGNORED_ADAPTER_WORDS = ("loopback", "vethernet", "virtualbox", "vmware", "hyper-v",
                         "wireguard", "tailscale", "zerotier", "tap-windows", "proton",
                         "nordlynx", "mullvad", "wintun", "warp", "openvpn")

def app_dir():
    return Path(sys.executable).resolve().parent if getattr(sys, "frozen", False) else Path(__file__).resolve().parent

def adb_path():
    candidate = app_dir() / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
    if candidate.exists():
        return str(candidate)
    bundled = Path(getattr(sys, "_MEIPASS", app_dir())) / "platform-tools" / "adb.exe"
    return str(bundled) if bundled.exists() else "adb"

ADB_LOCK = threading.RLock()


def run_adb(args, timeout=25):
    # ADB is a shared local server. Serialize commands so discovery, refresh
    # and log download cannot race each other while changing device transports.
    with ADB_LOCK:
        return subprocess.run([adb_path(), *args], capture_output=True, timeout=timeout,
                              creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))


def parse_adb_devices(output):
    devices = {}
    lines = output.decode("utf-8", "replace").splitlines()
    for line in lines[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[0] not in ("List", "*"):
            devices[parts[0]] = parts[1]
    return devices


def read_adb_devices():
    result = run_adb(["devices", "-l"], timeout=12)
    if result.returncode != 0:
        detail = result.stderr.decode("utf-8", "replace").strip()
        raise RuntimeError(detail or "Команда adb devices завершилась с ошибкой.")
    return parse_adb_devices(result.stdout)


def ensure_adb_server():
    result = run_adb(["start-server"], timeout=15)
    if result.returncode != 0:
        detail = result.stderr.decode("utf-8", "replace").strip()
        raise RuntimeError(detail or "Не удалось запустить ADB server.")

def local_networks():
    try:
        import psutil
    except ImportError:
        return []
    result = []
    for name, addresses in psutil.net_if_addrs().items():
        if any(word in name.lower() for word in IGNORED_ADAPTER_WORDS):
            continue
        for addr in addresses:
            if addr.family != socket.AF_INET or not addr.address or not addr.netmask:
                continue
            try:
                iface = ipaddress.ip_interface(f"{addr.address}/{addr.netmask}")
                if iface.ip.is_private and not iface.ip.is_loopback and not iface.ip.is_link_local:
                    net = iface.network
                    if net.prefixlen < 24:
                        net = ipaddress.ip_network(f"{iface.ip}/24", strict=False)
                    if net.prefixlen <= 30 and net not in result:
                        result.append(net)
            except ValueError:
                pass
    return result

def port_open(ip):
    try:
        with socket.create_connection((str(ip), PORT), timeout=0.28):
            return str(ip)
    except OSError:
        return None

class Manager(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title(APP_TITLE)
        self.geometry("760x520")
        self.minsize(660, 440)
        self.devices = {}
        self.selected = tk.StringVar()
        self.status = tk.StringVar(value="Готово. Нажмите «Найти телевизор».")
        self.events = queue.Queue()
        self.build_ui()
        self.after(120, self.process_events)
        self.refresh_adb_devices()

    def build_ui(self):
        root = ttk.Frame(self, padding=18)
        root.pack(fill="both", expand=True)
        ttk.Label(root, text="Zapret TV — PC Manager", font=("Segoe UI", 18, "bold")).pack(anchor="w")
        ttk.Label(root, text="Поиск Android TV и получение диагностических архивов",
                  font=("Segoe UI", 10)).pack(anchor="w", pady=(2, 16))
        row = ttk.Frame(root)
        row.pack(fill="x")
        self.find_btn = ttk.Button(row, text="Найти телевизор", command=self.find_devices)
        self.find_btn.pack(side="left")
        ttk.Button(row, text="Обновить список", command=self.refresh_adb_devices).pack(side="left", padx=8)
        ttk.Label(root, text="Найденные устройства").pack(anchor="w", pady=(18, 5))
        self.device_box = ttk.Combobox(root, textvariable=self.selected, state="readonly")
        self.device_box.pack(fill="x")
        self.device_box.bind("<<ComboboxSelected>>", self.on_select)
        self.device_info = ttk.Label(root, text="Телевизор пока не выбран", foreground="#666")
        self.device_info.pack(anchor="w", pady=(6, 14))
        actions = ttk.Frame(root)
        actions.pack(fill="x")
        self.logs_btn = ttk.Button(actions, text="Забрать диагностический ZIP", command=self.download_logs)
        self.logs_btn.pack(side="left")
        ttk.Button(actions, text="Открыть папку с логами", command=self.open_downloads).pack(side="left", padx=8)
        ttk.Separator(root).pack(fill="x", pady=18)
        ttk.Label(root, text="Состояние").pack(anchor="w")
        ttk.Label(root, textvariable=self.status, wraplength=700).pack(anchor="w", pady=(5, 8))
        help_text = ("Важно: для поиска по Wi‑Fi на телевизоре должна быть включена ADB-отладка по сети "
                     "(обычно порт 5555), а подключение с этого компьютера нужно подтвердить на ТВ. "
                     "Если VPN скрывает локальную сеть, подключитесь к той же Wi‑Fi/проводной сети "
                     "и попробуйте снова. Уже подключённые по USB устройства тоже отображаются.")
        ttk.Label(root, text=help_text, wraplength=710, foreground="#666").pack(anchor="w", side="bottom", pady=(12, 0))
        self.download_dir = Path.home() / "Downloads" / "Zapret-TV-Logs"
        self.download_dir.mkdir(parents=True, exist_ok=True)

    def post(self, text):
        self.events.put(("status", text))

    def process_events(self):
        try:
            while True:
                kind, value = self.events.get_nowait()
                if kind == "status":
                    self.status.set(value)
                elif kind == "devices":
                    previous_serial = self.selected_serial()
                    self.devices = value
                    labels = [f"{label}  [{serial}]" for serial, label in value.items()]
                    self.device_box["values"] = labels
                    if labels:
                        serials = list(value.keys())
                        self.device_box.current(serials.index(previous_serial) if previous_serial in value else 0)
                        self.on_select()
                    else:
                        self.selected.set("")
                        self.device_info.config(text="Устройства не найдены")
                        self.logs_btn.config(state="disabled")
        except queue.Empty:
            pass
        self.after(120, self.process_events)

    def refresh_adb_devices(self):
        def worker():
            try:
                ensure_adb_server()
                states = read_adb_devices()
                found = {
                    serial: (f"Android TV / USB {serial}" if ":" not in serial else f"Android TV по сети {serial}")
                    for serial, state in states.items() if state == "device"
                }
                self.events.put(("devices", found))
                unauthorized = [s for s, state in states.items() if state == "unauthorized"]
                offline = [s for s, state in states.items() if state == "offline"]
                if found:
                    self.post(f"ADB готов. Доступно устройств: {len(found)}.")
                elif unauthorized:
                    self.post("Телевизор найден, но ожидает подтверждения RSA. Разрешите подключение на экране ТВ и нажмите «Обновить список».")
                elif offline:
                    self.post("ADB видит телевизор, но соединение зависло в состоянии offline. Нажмите «Найти телевизор» для переподключения.")
                else:
                    self.post("ADB запущен. Активных устройств пока нет. Нажмите «Найти телевизор».")
            except Exception as exc:
                self.post(f"Не удалось обновить ADB: {exc}. Проверьте комплект platform-tools.")
        threading.Thread(target=worker, daemon=True).start()

    def find_devices(self):
        self.find_btn.config(state="disabled")
        self.post("Сканирую локальные сети и проверяю ADB-порт 5555…")
        threading.Thread(target=self.scan_worker, daemon=True).start()

    def scan_worker(self):
        try:
            nets = local_networks()
            if not nets:
                self.post("Не удалось определить локальную подсеть. Проверьте подключение к Wi‑Fi/Ethernet и VPN.")
                self.after(0, lambda: self.find_btn.config(state="normal"))
                return
            hosts = []
            for net in nets:
                hosts.extend(str(ip) for ip in net.hosts())
            self.post(f"Проверяю {len(hosts)} адресов в локальной сети…")
            with concurrent.futures.ThreadPoolExecutor(max_workers=100) as pool:
                open_ips = [ip for ip in pool.map(port_open, hosts) if ip]
            current = {}
            for ip in open_ips:
                self.post(f"Обнаружен ADB на {ip}, подключаюсь…")
                run_adb(["connect", f"{ip}:{PORT}"], timeout=8)
                time.sleep(0.25)
            result = run_adb(["devices", "-l"], timeout=12)
            for line in result.stdout.decode("utf-8", "replace").splitlines()[1:]:
                parts = line.split()
                if len(parts) >= 2 and parts[1] == "device":
                    serial = parts[0]
                    label = f"Android TV по сети {serial}" if ":" in serial else f"Android TV / USB {serial}"
                    current[serial] = label
            self.events.put(("devices", current))
            if current:
                self.post(f"Готово. Доступно устройств: {len(current)}.")
            elif open_ips:
                self.post("ADB-порт найден, но телевизор не авторизовал компьютер. Подтвердите запрос RSA на экране ТВ и нажмите «Обновить список».")
            else:
                self.post("Телевизор не найден. Проверьте, что ADB по сети включён и компьютер с ТВ в одной локальной сети. VPN может блокировать обнаружение.")
        except Exception as exc:
            self.post(f"Ошибка поиска: {exc}")
        finally:
            self.after(0, lambda: self.find_btn.config(state="normal"))

    def on_select(self, _event=None):
        label = self.selected.get()
        if not label:
            self.logs_btn.config(state="disabled")
            return
        serial = label.rsplit("[", 1)[-1].rstrip("]") if "[" in label else ""
        self.logs_btn.config(state="normal" if serial else "disabled")
        self.device_info.config(text=f"Выбрано устройство: {serial}")

    def selected_serial(self):
        label = self.selected.get()
        return label.rsplit("[", 1)[-1].rstrip("]") if "[" in label else None

    def download_logs(self):
        serial = self.selected_serial()
        if not serial:
            messagebox.showwarning(APP_TITLE, "Сначала выберите телевизор.")
            return
        self.logs_btn.config(state="disabled")
        threading.Thread(target=self.download_worker, args=(serial,), daemon=True).start()

    def download_worker(self, serial):
        try:
            pkg = None
            for candidate in PACKAGES:
                check = run_adb(["-s", serial, "shell", "run-as", candidate, "ls", "cache/diagnostic-share"], timeout=15)
                if check.returncode == 0:
                    pkg = candidate
                    names = check.stdout.decode("utf-8", "replace").split()
                    zips = [n for n in names if n.lower().endswith(".zip")]
                    if zips:
                        name = "zapret-diagnostics.zip" if "zapret-diagnostics.zip" in zips else zips[-1]
                        break
            if not pkg:
                raise RuntimeError("Не удалось открыть данные Zapret TV. Убедитесь, что установлена Developer-версия или разрешён run-as.")
            if not zips:
                raise RuntimeError("В приложении пока нет ZIP-архива. Сначала создайте диагностический архив на телевизоре.")
            remote = f"cache/diagnostic-share/{name}"
            self.post(f"Получаю {name} с телевизора…")
            result = run_adb(["-s", serial, "exec-out", "run-as", pkg, "cat", remote], timeout=90)
            if result.returncode != 0 or not result.stdout:
                raise RuntimeError(result.stderr.decode("utf-8", "replace") or "ADB не смог прочитать архив.")
            stamp = time.strftime("%Y%m%d-%H%M%S")
            output = self.download_dir / f"zapret-diagnostics-{stamp}.zip"
            output.write_bytes(result.stdout)
            if not zipfile.is_zipfile(output):
                output.unlink(missing_ok=True)
                raise RuntimeError("Полученный файл не является ZIP-архивом. Повторите экспорт на телевизоре.")
            self.post(f"Готово! Архив сохранён: {output}")
            self.after(0, lambda: messagebox.showinfo(APP_TITLE, f"Диагностика сохранена:\n{output}"))
        except Exception as exc:
            self.post(f"Не удалось получить логи: {exc}")
            self.after(0, lambda err=str(exc): messagebox.showerror(APP_TITLE, err))
        finally:
            self.after(0, lambda: self.logs_btn.config(state="normal" if self.selected_serial() else "disabled"))

    def open_downloads(self):
        self.download_dir.mkdir(parents=True, exist_ok=True)
        if os.name == "nt":
            os.startfile(self.download_dir)
        else:
            messagebox.showinfo(APP_TITLE, str(self.download_dir))

if __name__ == "__main__":
    Manager().mainloop()
