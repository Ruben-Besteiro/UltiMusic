---
name: device
description: Recetas para el móvil o el emulador conectados por adb en UltiMusic: ver logs o crashes, consultar la base de datos del dispositivo, hacer capturas o ver qué hay en pantalla, comprobar qué versión está instalada y subir archivos de prueba. Úsala SIEMPRE que haya que ejecutar adb, p. ej. cuando el usuario diga "mira el log", "ha crasheado", "mira mi base de datos", "¿la versión del móvil tiene el arreglo?", "haz una captura" o "mete canciones de prueba en el emulador". Instalar NO es de esta skill: lo hace solo el hook install tras assembleDebug.
---

# Dispositivo (adb)

Usa siempre el script, no adb a mano:
```
python .claude/skills/device/device.py [--phone|--emu|-s SERIAL] <orden> ...
```
- Ya resuelve la ruta de `adb.exe` (no está en el PATH), el `-s` cuando están el móvil y el emulador a la vez, `--user 0` (el móvil tiene perfil de trabajo) y `run-as` con `exec-out` (el móvil no tiene `sqlite3` ni deja copiar a `/data/local/tmp`).
- Va por subprocess de Python, así que **no hace falta `MSYS_NO_PATHCONV`**.
- Elige el dispositivo igual que el hook install (`pick_device` de `.claude/hooks/install.py`): el móvil si está, si no el emulador. Si el usuario dice "en el emulador" o "en mi móvil", pasa `--emu` o `--phone`.
- Lo que genera va a `app/build/device/`: léelo de ahí con Read.

## Órdenes

| Pide el usuario | Orden |
|---|---|
| "mira el log", "ha crasheado" | `log` → último crash de UltiMusic del buffer crash + logcat de la app sin V/D. Afina con `-g REGEX` y `-n N`; `--all` para todo el sistema (p. ej. MediaSession, SAF). |
| crash que ya no está en logcat | `crashfiles [-n N]` → archivos de `files/crash-logs` que escribe CrashLogger. |
| "mira mi base de datos" | `db` → versión del esquema y filas por tabla. `db "SELECT ..." "SELECT ..."` para consultas. `--stop` para la app antes de copiar (vuelca el WAL, pero **corta la música**: úsalo solo si falta algo reciente). |
| "haz una captura", "¿qué sale en pantalla?" | `shot` → `app/build/device/screen.png`. Con `--ui`, además lista las vistas con texto/id/bounds: a menudo basta con eso y no hace falta leer la imagen (ahorra tokens). |
| "¿tiene el arreglo?" | `version` → versión instalada, debug o Play, y si coincide con el último APK compilado. |
| archivos de prueba | genéralos en el scratchpad (p. ej. WAV con el módulo `wave` de Python, o copias de archivos del usuario) y `push ARCHIVOS --to /sdcard/Music/...`. Por defecto van a `/sdcard/Music/UltiMusicTest`. |
| tocar la pantalla | `adb shell input tap X Y` a mano con el serial de `serial`, sacando las coordenadas de `shot --ui`. |

Para algo que el script no cubra, `serial` da el serial y adb está en `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`. Si es algo que se repetirá, añádelo como orden al script en vez de dejarlo como comando suelto.

## Reglas
- **Nunca desinstales** ni pases de la versión de Play a la debug sin que el usuario lo pida: comparten `applicationId` pero no la firma, y desinstalar borra su BD. Antes, que exporte el .zip de copia de seguridad.
- **No borres datos** (`pm clear`, borrar archivos de la app) ni **escribas en la BD del dispositivo** sin confirmación explícita, y en ese caso guarda antes una copia con `db`. El script solo lee. En el emulador hay más margen, pero pregunta igualmente si hay datos que el usuario haya preparado.
- `log`, `crashfiles` y `db` usan `run-as`/logcat de la app: con la versión de Play instalada (no depurable) `run-as` no funciona. `version` dice cuál hay.
- No instales desde aquí: compila con `assembleDebug` y el hook install lo instala y abre la app.
- Hacer `force-stop`, `--stop` o lanzar actividades corta lo que el usuario esté escuchando: avisa antes si está usando el móvil.
