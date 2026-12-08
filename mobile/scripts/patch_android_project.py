#!/usr/bin/env python3
"""
Drops Previo's custom native code (the notification listener that auto-logs
Mercado Pago payments, plus the auth-bridge plugin) into the Android project
that `npx cap add android` just generated, and wires it up:

  - copies the Kotlin sources into the app's package folder
  - adds the required manifest entries (POST_NOTIFICATIONS permission, the
    NotificationListenerService declaration, the reply receiver)
  - registers the AuthBridge plugin in MainActivity

Capacitor regenerates the android/ folder from scratch every CI run (this
repo doesn't commit the generated project), so this patch step runs right
after `cap add android` + `cap sync android` on every build. It's written to
be idempotent and to fail loudly (non-zero exit) if something it expects to
find isn't there, rather than silently producing a build that's missing the
feature.
"""
import re
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent  # mobile/
ANDROID_DIR = ROOT / "android"
APP_ID_PATH = "app/previo/financas"
PACKAGE_DIR = ANDROID_DIR / "app/src/main/java" / APP_ID_PATH
MANIFEST_PATH = ANDROID_DIR / "app/src/main/AndroidManifest.xml"
OVERLAY_DIR = ROOT / "native-overlay/java/app/previo/financas"


def fail(msg: str):
    print(f"[patch_android_project] ERRO: {msg}", file=sys.stderr)
    sys.exit(1)


def copy_sources():
    if not OVERLAY_DIR.exists():
        fail(f"pasta de overlay não encontrada: {OVERLAY_DIR}")
    if not PACKAGE_DIR.exists():
        fail(
            f"pasta do pacote Android não encontrada: {PACKAGE_DIR} "
            "(rode `npx cap add android` antes deste script)"
        )
    for src in OVERLAY_DIR.glob("*.kt"):
        # MainActivity is handled separately below (it already exists with
        # content we need to merge into, not just drop in).
        if src.name == "MainActivity.kt":
            continue
        dst = PACKAGE_DIR / src.name
        shutil.copyfile(src, dst)
        print(f"  copiado {src.name}")


def patch_manifest():
    if not MANIFEST_PATH.exists():
        fail(f"AndroidManifest.xml não encontrado em {MANIFEST_PATH}")
    text = MANIFEST_PATH.read_text(encoding="utf-8")

    # 1. POST_NOTIFICATIONS permission (Android 13+), right after the
    #    opening <manifest ...> tag.
    if "android.permission.POST_NOTIFICATIONS" not in text:
        manifest_open_end = text.index(">", text.index("<manifest")) + 1
        insertion = '\n    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />\n'
        text = text[:manifest_open_end] + insertion + text[manifest_open_end:]
        print("  + permissão POST_NOTIFICATIONS")
    else:
        print("  = permissão POST_NOTIFICATIONS já presente")

    # 2. The NotificationListenerService + the reply BroadcastReceiver,
    #    right before </application>.
    if "MpNotificationListenerService" not in text:
        service_block = f"""
        <service
            android:name=".MpNotificationListenerService"
            android:label="Previo"
            android:exported="false"
            android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">
            <intent-filter>
                <action android:name="android.service.notification.NotificationListenerService" />
            </intent-filter>
        </service>
        <receiver
            android:name=".ReplyReceiver"
            android:exported="false" />
"""
        app_close = text.rindex("</application>")
        text = text[:app_close] + service_block + text[app_close:]
        print("  + <service> MpNotificationListenerService + <receiver> ReplyReceiver")
    else:
        print("  = <service> MpNotificationListenerService já presente")

    MANIFEST_PATH.write_text(text, encoding="utf-8")


def _find_class_brace(content: str, class_decl_pattern: str) -> int:
    """Returns the index right after the MainActivity class's opening '{',
    found by scanning forward from the class declaration rather than
    assuming anything about what (if anything) is already inside it —
    Capacitor's generated template already has a non-empty onCreate
    (EdgeToEdge.enable(...)), so a naive "class decl + optional {}" regex
    swallows that real code and corrupts the file."""
    m = re.search(class_decl_pattern, content)
    if not m:
        return -1
    brace_idx = content.index("{", m.end())
    return brace_idx + 1


def patch_main_activity():
    java_path = PACKAGE_DIR / "MainActivity.java"
    kt_path = PACKAGE_DIR / "MainActivity.kt"

    if kt_path.exists():
        content = kt_path.read_text(encoding="utf-8")
        if "AuthBridgePlugin" in content:
            print("  = MainActivity.kt já registra o AuthBridgePlugin")
            return
        if "class MainActivity" not in content:
            fail(f"MainActivity.kt não tem o formato esperado:\n{content}")

        onCreate_re = r"override fun onCreate\(savedInstanceState: Bundle\?\)\s*\{"
        m = re.search(onCreate_re, content)
        if m:
            # An onCreate already exists (e.g. Capacitor's EdgeToEdge setup) —
            # register the plugin as the first statement inside it, leaving
            # the existing body intact.
            insert_at = content.index("{", m.start()) + 1
            content = (
                content[:insert_at]
                + "\n        registerPlugin(AuthBridgePlugin::class.java)"
                + content[insert_at:]
            )
        else:
            brace_idx = _find_class_brace(content, r"class MainActivity\s*:\s*BridgeActivity\(\)")
            if brace_idx == -1:
                fail(f"não encontrei a abertura da classe em MainActivity.kt:\n{content}")
            if "import android.os.Bundle" not in content:
                content = content.replace(
                    "import com.getcapacitor.BridgeActivity",
                    "import android.os.Bundle\nimport com.getcapacitor.BridgeActivity",
                )
                # re-locate brace_idx since the insertion above shifted offsets
                brace_idx = _find_class_brace(content, r"class MainActivity\s*:\s*BridgeActivity\(\)")
            new_method = (
                "\n    override fun onCreate(savedInstanceState: Bundle?) {\n"
                "        registerPlugin(AuthBridgePlugin::class.java)\n"
                "        super.onCreate(savedInstanceState)\n"
                "    }\n"
            )
            content = content[:brace_idx] + new_method + content[brace_idx:]

        kt_path.write_text(content, encoding="utf-8")
        print("  + AuthBridgePlugin registrado em MainActivity.kt")
        return

    if java_path.exists():
        content = java_path.read_text(encoding="utf-8")
        if "AuthBridgePlugin" in content:
            print("  = MainActivity.java já registra o AuthBridgePlugin")
            return
        if "class MainActivity" not in content:
            fail(f"MainActivity.java não tem o formato esperado:\n{content}")

        onCreate_re = r"(?:protected|public)\s+void\s+onCreate\(Bundle\s+\w+\)\s*\{"
        m = re.search(onCreate_re, content)
        if m:
            # An onCreate already exists (e.g. Capacitor's EdgeToEdge setup) —
            # register the plugin as the first statement inside it, leaving
            # the existing body intact.
            insert_at = content.index("{", m.start()) + 1
            content = (
                content[:insert_at]
                + "\n        registerPlugin(AuthBridgePlugin.class);"
                + content[insert_at:]
            )
        else:
            brace_idx = _find_class_brace(content, r"public class MainActivity extends BridgeActivity")
            if brace_idx == -1:
                fail(f"não encontrei a abertura da classe em MainActivity.java:\n{content}")
            if "import android.os.Bundle;" not in content:
                content = content.replace(
                    "import com.getcapacitor.BridgeActivity;",
                    "import android.os.Bundle;\nimport com.getcapacitor.BridgeActivity;",
                )
                brace_idx = _find_class_brace(content, r"public class MainActivity extends BridgeActivity")
            new_method = (
                "\n    @Override\n"
                "    public void onCreate(Bundle savedInstanceState) {\n"
                "        registerPlugin(AuthBridgePlugin.class);\n"
                "        super.onCreate(savedInstanceState);\n"
                "    }\n"
            )
            content = content[:brace_idx] + new_method + content[brace_idx:]

        java_path.write_text(content, encoding="utf-8")
        print("  + AuthBridgePlugin registrado em MainActivity.java")
        return

    fail(f"nem MainActivity.kt nem MainActivity.java encontrados em {PACKAGE_DIR}")


def main():
    print("Copiando código nativo do Previo (notificação automática)...")
    copy_sources()
    print("Ajustando AndroidManifest.xml...")
    patch_manifest()
    print("Registrando plugin em MainActivity...")
    patch_main_activity()
    print("OK.")


if __name__ == "__main__":
    main()
