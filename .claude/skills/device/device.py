"""Recetas de adb para UltiMusic (skill device). Uso: python .claude/skills/device/device.py [--phone|--emu|-s SERIAL] <orden> ...

Elige el dispositivo con la misma regla que el hook de instalación (.claude/hooks/install.py): el móvil
antes que el emulador. Todo va por subprocess con argumentos de Python, así que no hay problemas de
MSYS_NO_PATHCONV ni de rutas de Git Bash. Nunca desinstala, ni borra datos, ni escribe en la BD del dispositivo.

Órdenes:
  serial                     qué dispositivo se usaría
  version                    versión instalada y si es el último APK compilado
  log [-n N] [-g REGEX] [--all]   crashes + logcat de la app (por uid: incluye procesos ya muertos)
  crashfiles [-n N]          los últimos archivos de files/crash-logs (CrashLogger)
  db [--stop] [SQL ...]      copia ultimusic.db (+wal/shm) a app/build/device/ y ejecuta las consultas
  shot [--ui]                captura a app/build/device/screen.png; --ui además resume el árbol de vistas
  push ARCHIVO... [--to DIR] sube archivos (por defecto a /sdcard/Music/UltiMusicTest)
"""
import argparse
import re
import sqlite3
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]  # .claude/skills/device/device.py → raíz del proyecto
sys.path.insert(0, str(ROOT / ".claude" / "hooks"))
import install  # noqa: E402  (pick_device, adb, ADB, APK, STAMP, PACKAGE)

OUT = ROOT / "app" / "build" / "device"
PKG = install.PACKAGE
DB_NAME = "ultimusic.db"
# Avisos del sistema que salen con el uid de la app pero no dicen nada de ella (con -g no se quitan).
NOISE = re.compile(r"avc: +denied|Access denied finding property|audio-debug|mi_exception_log")

sys.stdout.reconfigure(encoding="utf-8", errors="replace")


def die(msg):
    print(f"[device] {msg}")
    sys.exit(1)


class Device:
    def __init__(self, serial, desc):
        self.serial, self.desc = serial, desc

    def run(self, *args, timeout=120):
        return install.adb("-s", self.serial, *args, timeout=timeout)

    def raw(self, *args, timeout=120):
        """exec-out sin decodificar (binarios: BD, PNG)."""
        r = subprocess.run([str(install.ADB), "-s", self.serial, "exec-out", *args],
                           capture_output=True, timeout=timeout)
        return r.returncode, r.stdout, r.stderr.decode("utf-8", "replace").strip()

    def shell(self, *args, timeout=120):
        return self.run("shell", *args, timeout=timeout)


def get_device(args):
    if not install.ADB.is_file():
        die(f"no encuentro adb en {install.ADB}")
    prefer = args.serial or ("phone" if args.phone else "emu" if args.emu else None)
    serial, desc = install.pick_device(prefer)
    if serial is None:
        die(desc)
    return Device(serial, desc)


def runas_cat(dev, path):
    code, data, err = dev.raw("run-as", PKG, "cat", path)
    if code != 0 or data.startswith(b"run-as:") or b"No such file" in data[:200]:
        return None, (err or data[:200].decode("utf-8", "replace")).strip()
    return data, ""


# ---------------------------------------------------------------- órdenes

def cmd_serial(dev, args):
    print(f"{dev.serial}  ({dev.desc})")


def cmd_version(dev, args):
    _, out = dev.shell("dumpsys", "package", PKG)
    if "versionName" not in out:
        die(f"UltiMusic no está instalada en {dev.desc}")
    fields = {}
    for key in ("versionName", "versionCode", "lastUpdateTime", "firstInstallTime"):
        m = re.search(rf"{key}=(\S+(?: \S+)?)", out)
        if m:
            fields[key] = m.group(1).split(" minSdk")[0]
    debuggable = "DEBUGGABLE" in out
    print(f"{dev.desc}: {fields.get('versionName')} (code {fields.get('versionCode')}), "
          f"{'debug' if debuggable else 'release/Play'}")
    print(f"  instalada/actualizada: {fields.get('lastUpdateTime')}  (primera instalación: {fields.get('firstInstallTime')})")
    if install.APK.is_file():
        mtime = install.APK.stat().st_mtime
        print(f"  último APK compilado:  {datetime.fromtimestamp(mtime):%Y-%m-%d %H:%M:%S}")
        stamp = install.load_stamps().get(dev.serial)
        if not debuggable:
            print("  => lo instalado NO es el debug (seguramente la versión de Play)")
        elif stamp == mtime:
            print("  => tiene el último APK compilado (lo instaló el hook)")
        else:
            try:
                updated = datetime.strptime(fields.get("lastUpdateTime", ""), "%Y-%m-%d %H:%M:%S").timestamp()
            except ValueError:
                updated = None
            if updated is None:
                print("  => no sé leer la fecha de instalación: compara las fechas de arriba")
            elif updated >= mtime:
                print("  => instalada después de compilar el último APK: tiene ese código o uno más nuevo "
                      "(p. ej. instalado desde Android Studio)")
            else:
                print("  => NO tiene el último APK compilado: es de antes de esa compilación")


def cmd_log(dev, args):
    _, crash = dev.run("logcat", "-d", "-b", "crash", timeout=60)
    crash_lines = crash.splitlines()
    # Crashes de UltiMusic: las líneas "Process: com.untar.ultimusic, PID: N" dan el pid de cada uno;
    # del último se muestran solo las líneas de ese pid (el buffer mezcla crashes de otros procesos).
    pids = re.findall(rf"Process: {re.escape(PKG)}, PID: (\d+)", crash)
    if pids:
        last = [l for l in crash_lines if re.match(rf"^\S+ \S+\s+{pids[-1]}\s", l)]
        print(f"== Crashes de UltiMusic en el buffer crash: {len(pids)}; el último ({last[0][:18] if last else '?'}) ==")
        print("\n".join(last[:80]))
    else:
        print("== Sin crashes de UltiMusic en el buffer crash ==")

    if args.all:
        code, out = dev.run("logcat", "-d", "-t", str(max(args.n * 10, 2000)), timeout=60)
    else:
        _, uid_out = dev.shell("pm", "list", "packages", "-U", "--user", "0", PKG)
        m = re.search(r"uid:(\d+)", uid_out)
        code, out = (1, "")
        if m:
            code, out = dev.run("logcat", "-d", f"--uid={m.group(1)}", timeout=60)
        if code != 0 or not out.strip():  # logcat antiguo sin --uid: por pid (solo si sigue vivo)
            _, pid = dev.shell("pidof", PKG)
            if pid.strip():
                code, out = dev.run("logcat", "-d", f"--pid={pid.split()[0]}", timeout=60)
    lines = out.splitlines()
    if args.grep:
        rx = re.compile(args.grep, re.I)
        lines = [l for l in lines if rx.search(l)]
    else:  # sin filtro, fuera el ruido de nivel V/D y el spam del sistema (HyperOS) que no es de la app
        lines = [l for l in lines if not re.match(r"^\S+ \S+\s+\d+\s+\d+ [VD] ", l) and not NOISE.search(l)]
    print(f"\n== logcat de {'todo el sistema' if args.all else 'UltiMusic'}"
          f"{f' filtrado por /{args.grep}/' if args.grep else ' (sin V/D)'}: últimas {min(args.n, len(lines))} de {len(lines)} ==")
    print("\n".join(l[:400] for l in (lines[-args.n:] if args.n > 0 else [])))
    if not lines and not args.all:
        _, pid = dev.shell("pidof", PKG)
        print("(UltiMusic no tiene nada en el logcat" +
              (": no está abierta y el buffer ya no guarda nada suyo; ábrela y reproduce el problema)"
               if not pid.strip() else " con ese filtro)"))


def cmd_crashfiles(dev, args):
    code, out = dev.shell("run-as", PKG, "ls", "-t", "files/crash-logs")
    if code != 0 or "No such file" in out or "run-as:" in out:
        die(f"no hay crash-logs o no se pueden leer ({out.strip()[:200]}). run-as solo funciona con el build debug.")
    names = [n for n in out.split() if n]
    if not names:
        print("files/crash-logs está vacío")
        return
    print(f"{len(names)} archivo(s); los {min(args.n, len(names))} más recientes:")
    for name in names[:args.n]:
        data, err = runas_cat(dev, f"files/crash-logs/{name}")
        print(f"\n===== {name} =====")
        print(data.decode("utf-8", "replace") if data is not None else f"(no se pudo leer: {err})")


def cmd_db(dev, args):
    OUT.mkdir(parents=True, exist_ok=True)
    if args.stop:
        dev.shell("am", "force-stop", PKG)  # vuelca el WAL; corta la música
        time.sleep(1)
    local = OUT / DB_NAME
    for suffix in ("", "-wal", "-shm"):
        target = OUT / (DB_NAME + suffix)
        target.unlink(missing_ok=True)
        data, err = runas_cat(dev, f"databases/{DB_NAME}{suffix}")
        if data is None:
            if suffix == "":
                die(f"no se pudo copiar la BD: {err}. run-as solo funciona con el build debug.")
            continue  # sin -wal/-shm: la BD ya estaba volcada
        target.write_bytes(data)
    print(f"[device] BD de {dev.desc} copiada en {local}"
          f"{'' if args.stop else ' (con la app viva; si algo falta, repite con --stop)'}")
    con = sqlite3.connect(local)
    try:
        queries = args.sql or [
            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' "
            "AND name NOT IN ('android_metadata','room_master_table') ORDER BY name"]
        if not args.sql:
            (ver,), = con.execute("PRAGMA user_version")
            print(f"versión del esquema: {ver}")
            for (t,) in con.execute(queries[0]).fetchall():
                (n,), = con.execute(f'SELECT COUNT(*) FROM "{t}"')
                print(f"  {t}: {n}")
            return
        for q in queries:
            cur = con.execute(q)
            rows = cur.fetchmany(args.limit + 1)
            cols = [d[0] for d in cur.description] if cur.description else []
            print(f"\n> {q}")
            if cols:
                print(" | ".join(cols))
            for r in rows[:args.limit]:
                print(" | ".join("NULL" if v is None else str(v)[:200] for v in r))
            if len(rows) > args.limit:
                print(f"... (más de {args.limit} filas; usa --limit o afina la consulta)")
    finally:
        con.close()


def cmd_shot(dev, args):
    OUT.mkdir(parents=True, exist_ok=True)
    png = OUT / "screen.png"
    code, data, err = dev.raw("screencap", "-p")
    if code != 0 or not data.startswith(b"\x89PNG"):
        die(f"no se pudo capturar: {err or data[:200]!r}")
    png.write_bytes(data)
    print(f"[device] captura de {dev.desc} en {png}")
    if args.ui:
        dev.shell("uiautomator", "dump", "/sdcard/window_dump.xml", timeout=60)
        code, xml, err = dev.raw("cat", "/sdcard/window_dump.xml")
        dev.shell("rm", "/sdcard/window_dump.xml")
        if not xml.strip():
            die(f"uiautomator no devolvió nada: {err}")
        import xml.etree.ElementTree as ET
        root = ET.fromstring(xml)
        print("== vistas con texto, descripción o id (pantalla actual) ==")
        for n in root.iter("node"):
            text, desc, rid = n.get("text"), n.get("content-desc"), n.get("resource-id", "")
            if not (text or desc or rid.startswith(PKG)):
                continue
            rid = rid.replace(f"{PKG}:id/", "#")
            flags = "".join(f for f, k in (("C", "clickable"), ("S", "selected"), ("K", "checked")) if n.get(k) == "true")
            parts = [p for p in (rid, f'"{text}"' if text else "", f"desc={desc!r}" if desc else "", flags) if p]
            print(f"  {n.get('bounds')} {' '.join(parts)}")


def cmd_push(dev, args):
    for f in args.files:
        if not Path(f).is_file():
            die(f"no existe {f}")
    dev.shell("mkdir", "-p", args.to)
    for f in args.files:
        code, out = dev.run("push", f, f"{args.to}/", timeout=300)
        print(f"{Path(f).name}: {'ok' if code == 0 else out.splitlines()[-1] if out else 'error'}")
    print(f"[device] subidos a {args.to} en {dev.desc}. UltiMusic los verá al reescanear (si la carpeta está entre las que usa).")


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    g = p.add_mutually_exclusive_group()
    g.add_argument("--phone", action="store_true", help="solo el móvil")
    g.add_argument("--emu", action="store_true", help="solo el emulador")
    g.add_argument("-s", dest="serial", help="un serial concreto")
    sub = p.add_subparsers(dest="cmd", required=True)
    sub.add_parser("serial")
    sub.add_parser("version")
    s = sub.add_parser("log")
    s.add_argument("-n", type=int, default=150, help="líneas de logcat (150)")
    s.add_argument("-g", "--grep", help="filtro (regex, sin mayúsculas)")
    s.add_argument("--all", action="store_true", help="todo el logcat, no solo UltiMusic")
    s = sub.add_parser("crashfiles")
    s.add_argument("-n", type=int, default=1)
    s = sub.add_parser("db")
    s.add_argument("--stop", action="store_true", help="parar la app antes (vuelca el WAL; corta la música)")
    s.add_argument("--limit", type=int, default=50)
    s.add_argument("sql", nargs="*")
    s = sub.add_parser("shot")
    s.add_argument("--ui", action="store_true")
    s = sub.add_parser("push")
    s.add_argument("files", nargs="+")
    s.add_argument("--to", default="/sdcard/Music/UltiMusicTest")
    args = p.parse_args()

    dev = get_device(args)
    try:
        globals()[f"cmd_{args.cmd}"](dev, args)
    except subprocess.TimeoutExpired:
        die("adb no ha respondido a tiempo")


if __name__ == "__main__":
    main()
