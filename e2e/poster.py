"""A tiny stand-in app for the emulator end to end runs: it posts real notifications with the structure Gnomon ranks on.

The platform's own `cmd notification post` cannot set a category, a channel or a conversation shortcut, so every notification
it posts looks like an unknown plain one. This helper is an ordinary app (its own package, signed with the Android debug
key, never installed anywhere but the emulator) with one broadcast receiver. The run sends it a broadcast; it posts the
notification through the platform's notification service like any other app.

    build(workdir)      compile and sign the helper with the SDK's own tools; returns the path of the APK
    post_command(...)   the device shell command that makes it post one notification

Extras: tag, channel, importance, category, title, text, person (a Person key), conv (publish a conversation shortcut and
use the messaging style, which is what makes the system flag a conversation), reply (add a reply action).
"""
import os
import shlex
import subprocess
import zipfile

SDK = os.environ.get("SDK", os.path.expanduser("~/Android/Sdk"))
BUILD_TOOLS = os.path.join(SDK, "build-tools", "36.0.0")
ANDROID_JAR = os.path.join(SDK, "platforms", "android-36", "android.jar")
DEBUG_KEYSTORE = os.path.expanduser("~/.android/debug.keystore")
PKG = "gnomon.e2e.poster"
RECEIVER = PKG + "/.PostReceiver"
ACTION = "gnomon.e2e.POST"

MANIFEST = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="gnomon.e2e.poster">
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <application android:label="poster" android:allowBackup="false">
        <activity android:name=".Nowhere" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
        <receiver android:name=".PostReceiver" android:exported="true" />
    </application>
</manifest>
"""

JAVA = """package gnomon.e2e.poster;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import java.util.Collections;

public class PostReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent in) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        String channel = in.getStringExtra("channel");
        if (channel == null) channel = "default";
        int importance = in.getIntExtra("importance", 3);
        if (nm.getNotificationChannel(channel) == null) {
            nm.createNotificationChannel(new NotificationChannel(channel, channel, importance));
        }
        String tag = in.getStringExtra("tag");
        String title = in.getStringExtra("title");
        String text = in.getStringExtra("text");
        Notification.Builder b = new Notification.Builder(ctx, channel)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text);
        String category = in.getStringExtra("category");
        if (category != null) b.setCategory(category);
        String person = in.getStringExtra("person");
        if (person != null) {
            Person p = new Person.Builder().setName(person).setKey(person).build();
            Person me = new Person.Builder().setName("me").setKey("me").build();
            if (in.getBooleanExtra("conv", false)) {
                String sid = "conv-" + person;
                ShortcutManager sm = ctx.getSystemService(ShortcutManager.class);
                ShortcutInfo info = new ShortcutInfo.Builder(ctx, sid)
                        .setShortLabel(person)
                        .setLongLived(true)
                        .setPerson(p)
                        .setCategories(Collections.singleton("android.shortcut.conversation"))
                        .setActivity(new ComponentName(ctx, "gnomon.e2e.poster.Nowhere"))
                        .setIntent(new Intent(Intent.ACTION_VIEW).setClassName(ctx, "gnomon.e2e.poster.Nowhere"))
                        .build();
                sm.pushDynamicShortcut(info);
                b.setShortcutId(sid);
            }
            b.setStyle(new Notification.MessagingStyle(me).addMessage(text, System.currentTimeMillis(), p));
            b.addPerson(p);
        }
        if (in.getBooleanExtra("reply", false)) {
            RemoteInput ri = new RemoteInput.Builder("r").setLabel("r").build();
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, new Intent("gnomon.e2e.REPLY").setPackage(ctx.getPackageName()),
                    PendingIntent.FLAG_MUTABLE);
            b.addAction(new Notification.Action.Builder(android.R.drawable.ic_dialog_info, "r", pi).addRemoteInput(ri).build());
        }
        nm.notify(tag, 1, b.build());
    }
}
"""

ACTIVITY_JAVA = """package gnomon.e2e.poster;

import android.app.Activity;

/** The shortcut's target and the app's launcher entry; it never shows anything. */
public class Nowhere extends Activity {
}
"""


def _run(cmd, cwd=None):
    p = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True)
    if p.returncode != 0:
        raise RuntimeError("%s failed: %s" % (os.path.basename(cmd[0]), (p.stdout + p.stderr)[-600:]))


def build(work):
    """Build and sign the helper in the empty directory [work]; return the APK path."""
    os.makedirs(os.path.join(work, "src", "gnomon", "e2e", "poster"), exist_ok=True)
    os.makedirs(os.path.join(work, "classes"), exist_ok=True)
    os.makedirs(os.path.join(work, "dex"), exist_ok=True)
    java = os.path.join(work, "src", "gnomon", "e2e", "poster", "PostReceiver.java")
    manifest = os.path.join(work, "AndroidManifest.xml")
    with open(java, "w", encoding="utf-8") as fh:
        fh.write(JAVA)
    activity = os.path.join(work, "src", "gnomon", "e2e", "poster", "Nowhere.java")
    with open(activity, "w", encoding="utf-8") as fh:
        fh.write(ACTIVITY_JAVA)
    with open(manifest, "w", encoding="utf-8") as fh:
        fh.write(MANIFEST)
    javac = os.path.join(os.environ.get("JAVA_HOME", "/usr/lib/jvm/java-21-openjdk-amd64"), "bin", "javac")
    _run([javac, "--release", "17", "-cp", ANDROID_JAR, "-d", os.path.join(work, "classes"), java, activity])
    classes = [os.path.join(dp, f) for dp, _, fs in os.walk(os.path.join(work, "classes")) for f in fs if f.endswith(".class")]
    _run([os.path.join(BUILD_TOOLS, "d8"), "--lib", ANDROID_JAR, "--min-api", "29", "--output", os.path.join(work, "dex"), *classes])
    base = os.path.join(work, "base.apk")
    _run([os.path.join(BUILD_TOOLS, "aapt2"), "link", "-o", base, "--manifest", manifest, "-I", ANDROID_JAR,
          "--min-sdk-version", "29", "--target-sdk-version", "35"])
    with zipfile.ZipFile(base, "a") as z:
        z.write(os.path.join(work, "dex", "classes.dex"), "classes.dex")
    aligned = os.path.join(work, "aligned.apk")
    _run([os.path.join(BUILD_TOOLS, "zipalign"), "-f", "4", base, aligned])
    final = os.path.join(work, "poster.apk")
    _run([os.path.join(BUILD_TOOLS, "apksigner"), "sign", "--ks", DEBUG_KEYSTORE, "--ks-pass", "pass:android",
          "--out", final, aligned])
    return final


def post_command(tag, channel="default", importance=3, category=None, title="", text="", person=None, conv=False, reply=False):
    """The device shell command line for one notification."""
    parts = ["am", "broadcast", "-n", RECEIVER, "-a", ACTION, "--es", "tag", tag, "--es", "channel", channel,
             "--ei", "importance", str(importance), "--es", "title", title, "--es", "text", text]
    if category:
        parts += ["--es", "category", category]
    if person:
        parts += ["--es", "person", person]
    if conv:
        parts += ["--ez", "conv", "true"]
    if reply:
        parts += ["--ez", "reply", "true"]
    return " ".join(shlex.quote(p) for p in parts)


def install(adb, sh_unused=None):
    """Build the helper, install it on the emulator through [adb] and let it post notifications. Removed by uninstall(adb)."""
    import shutil
    import tempfile
    work = tempfile.mkdtemp(prefix="gnomon-poster.")
    try:
        adb("install", "-r", build(work))
    finally:
        shutil.rmtree(work, ignore_errors=True)
    adb("shell", "pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS")


def uninstall(adb):
    adb("shell", "am", "force-stop", PKG, check=False)
    adb("uninstall", PKG, check=False)


def post_surfacing(sh):
    """What Gnomon puts on the needs-you list cold, by structure alone: a call, an alarm, two reminders and, last, a
    conversation the system itself flags. Five rows, the conversation first (the newest of equals)."""
    import time
    sh(post_command("call", channel="calls", category="call", title="Dialer", text="Missed call"))
    sh(post_command("alarm", channel="alarms", category="alarm", title="Clock", text="Wake up"))
    sh(post_command("rem1", channel="agenda", category="reminder", title="Dentist", text="Tomorrow at three"))
    sh(post_command("rem2", channel="agenda", category="reminder", title="Rent", text="Due on the first"))
    time.sleep(1.5)
    sh(post_command("ada", channel="chat", person="Ada", conv=True, title="Ada", text="Lunch at noon?"))


def stop(adb):
    """Cancel everything the helper has posted (force-stopping an app cancels its notifications)."""
    adb("shell", "am", "force-stop", PKG, check=False)
