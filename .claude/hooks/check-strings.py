"""Hook SessionStart de Claude Code: avisa si hay strings sin propagar a los demás idiomas.

Compara `values/strings.xml` (español) con `tools/strings_snapshot.xml` y con cada `values-*/strings.xml`
usando el propio `tools/translate_strings.py --dry-run` (no escribe nada ni llama a la API). Si hay
algo pendiente, se lo dice a Claude (additionalContext) para que use la skill translate-strings
antes de nada, y al usuario (systemMessage). Si no hay nada, no dice nada.
"""
import json
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]  # .claude/hooks/check-strings.py → raíz del proyecto
SCRIPT = ROOT / "tools" / "translate_strings.py"
BASE = ROOT / "app" / "src" / "main" / "res" / "values" / "strings.xml"
SNAPSHOT = ROOT / "tools" / "strings_snapshot.xml"


def changed_keys():
    """Claves del español que no coinciden con la copia (nuevas o cambiadas) y las que se han borrado."""
    def load(path):
        return {e.get("name"): ET.tostring(e, encoding="unicode").strip()
                for e in ET.parse(path).getroot() if e.get("name") and e.get("translatable") != "false"}
    try:
        base, snap = load(BASE), load(SNAPSHOT)
    except (OSError, ET.ParseError):
        return [], []
    changed = sorted(k for k, v in base.items() if snap.get(k) != v)
    removed = sorted(set(snap) - set(base))
    return changed, removed


def main():
    if not SCRIPT.is_file():
        return
    r = subprocess.run([sys.executable, str(SCRIPT), "--dry-run"], cwd=ROOT, capture_output=True,
                       text=True, encoding="utf-8", errors="replace", timeout=60)
    lines = [l for l in (r.stdout + r.stderr).splitlines() if l.strip()]
    if r.returncode == 0 and not lines:
        return  # todo al día

    changed, removed = changed_keys()
    keys = []
    if changed:
        keys.append(f"cambiadas o nuevas: {', '.join(changed)}")
    if removed:
        keys.append(f"borradas: {', '.join(removed)}")
    summary = "; ".join(keys) or "faltan traducciones en algún idioma"
    detail = "\n".join(lines[:40])
    context = (
        "[check-strings] Hay strings del español sin propagar a los demás idiomas "
        f"({summary}). Antes de hacer lo que pida el usuario en este primer mensaje, usa la skill "
        "translate-strings para traducirlos, y dile al final qué claves has traducido. "
        "Si el usuario dice que aún está editando los strings, no traduzcas todavía.\n"
        f"Salida de translate_strings.py --dry-run:\n{detail}"
    )
    print(json.dumps({
        "systemMessage": f"[check-strings] Strings pendientes de traducir ({summary}). Claude los traducirá en su primera respuesta.",
        "hookSpecificOutput": {"hookEventName": "SessionStart", "additionalContext": context},
    }))


if __name__ == "__main__":
    try:
        main()
    except Exception as e:  # un fallo del hook nunca debe impedir abrir la sesión
        print(json.dumps({"systemMessage": f"[check-strings] no se ha podido comprobar: {e}"}))
