"""Instala el APK de debug de UltiMusic en el dispositivo conectado (el móvil antes que el emulador).

Dos formas de usarlo:
- Como hook PostToolUse de Claude Code (.claude/settings.local.json): recibe por stdin el JSON del
  comando Bash/PowerShell que se acaba de ejecutar. Solo actúa si el comando contenía `assembleDebug`
  y el APK es más nuevo que la última instalación en ese dispositivo; si la compilación falló o no
  cambió nada, no hace nada.
- A mano, para cuando compilas tú sin Claude: `python .claude/hooks/install.py` compila e instala.

Nunca desinstala: si la firma no coincide (p. ej. está instalada la versión de Play), avisa y para,
porque desinstalar borra la base de datos del usuario.
"""
import json
import os
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]  # .claude/hooks/install.py → raíz del proyecto
APK = ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
STAMP = ROOT / "app" / "build" / "last_install.json"  # {serial: mtime del APK instalado}
PACKAGE = "com.untar.ultimusic"
ADB = Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk" / "platform-tools" / "adb.exe"
JAVA_HOME = r"C:\Program Files\Android\Android Studio\jbr"


def adb(*args, timeout=120):
    r = subprocess.run([str(ADB), *args], capture_output=True, text=True, encoding="utf-8",
                       errors="replace", timeout=timeout)
    return r.returncode, (r.stdout + r.stderr).strip()


def pick_device(prefer=None):
    """Devuelve (serial, descripción) o (None, motivo).

    prefer=None: el móvil si está, si no el emulador. "phone"/"emu": solo ese tipo. Otro valor: ese serial.
    También lo usa la skill device (.claude/skills/device/device.py), para que ambos elijan igual.
    """
    _, out = adb("devices", timeout=20)
    ready, unauthorized = [], []
    for line in out.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2:
            (ready if parts[1] == "device" else unauthorized).append(parts[0])
    phones = [s for s in ready if not s.startswith("emulator-")]
    emulators = [s for s in ready if s.startswith("emulator-")]
    if prefer == "phone":
        candidates, missing = phones, "el móvil no está conectado"
    elif prefer == "emu":
        candidates, missing = emulators, "el emulador no está arrancado"
    elif prefer:
        candidates, missing = [s for s in ready if s == prefer], f"{prefer} no está conectado"
    else:
        candidates, missing = phones or emulators, "no hay ningún dispositivo conectado"
    serial = (candidates or [None])[0]
    if serial is None:
        if unauthorized:
            return None, f"hay un dispositivo sin autorizar ({', '.join(unauthorized)}): acepta la depuración USB en el móvil"
        return None, missing
    _, model = adb("-s", serial, "shell", "getprop", "ro.product.model", timeout=20)
    kind = "móvil" if serial in phones else "emulador"
    return serial, f"{kind} {model or serial}"


def load_stamps():
    try:
        return json.loads(STAMP.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}


MANUAL = False


def report(msg, ok=True):
    """Como hook, lo ven el usuario (systemMessage) y Claude (additionalContext); a mano, texto normal."""
    text = f"[install] {msg}"
    if MANUAL:
        print(text)
        sys.exit(0 if ok else 1)
    print(json.dumps({
        "systemMessage": text,
        "hookSpecificOutput": {"hookEventName": "PostToolUse", "additionalContext": text},
    }))
    sys.exit(0)


def install(manual):
    if not ADB.is_file():
        report(f"no encuentro adb en {ADB}", ok=False)
    if not APK.is_file():
        report("no hay APK de debug (¿falló la compilación?)", ok=False)
    serial, desc = pick_device()
    if serial is None:
        if manual:
            report(f"compilado, sin instalar: {desc}")
        sys.exit(0)  # como hook: sin dispositivo, en silencio

    mtime = APK.stat().st_mtime
    stamps = load_stamps()
    if not manual and stamps.get(serial) == mtime:
        sys.exit(0)  # este APK ya está instalado ahí (o la compilación falló y no lo cambió)

    code, out = adb("-s", serial, "install", "-r", "--user", "0", str(APK), timeout=300)
    if code != 0 or "Success" not in out:
        last = out.splitlines()[-1] if out else "sin salida"
        if "UPDATE_INCOMPATIBLE" in out or "SIGNATURES" in out:
            report(f"NO instalado en {desc}: la firma no coincide (seguramente tienes la versión de Play). "
                   "No desinstalo porque se borraría la base de datos; exporta la copia de seguridad y desinstala tú si quieres.",
                   ok=False)
        report(f"NO instalado en {desc}: {last}", ok=False)

    stamps[serial] = mtime
    STAMP.write_text(json.dumps(stamps), encoding="utf-8")
    adb("-s", serial, "shell", "monkey", "-p", PACKAGE, "-c", "android.intent.category.LAUNCHER", "1", timeout=30)
    report(f"instalado y abierto en {desc}")


def main():
    global MANUAL
    manual = MANUAL = sys.stdin is None or sys.stdin.isatty()
    if manual:
        env = dict(os.environ, JAVA_HOME=JAVA_HOME)
        r = subprocess.run([str(ROOT / "gradlew.bat"), "assembleDebug"], cwd=ROOT, env=env)
        if r.returncode != 0:
            print("[install] la compilación ha fallado; no instalo")
            sys.exit(1)
    else:
        try:
            payload = json.load(sys.stdin)
        except ValueError:
            sys.exit(0)
        command = (payload.get("tool_input") or {}).get("command", "")
        if "assembleDebug" not in command:
            sys.exit(0)
    try:
        install(manual)
    except subprocess.TimeoutExpired:
        report("adb no ha respondido a tiempo; no se ha instalado", ok=False)


if __name__ == "__main__":
    main()
