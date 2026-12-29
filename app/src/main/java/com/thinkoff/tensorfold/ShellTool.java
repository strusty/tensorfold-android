package com.thinkoff.tensorfold;

import android.content.Context;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * The shell tool's Android part: where a command starts, what it finds in its environment, and the setting. The
 * running, the limits and the text are ShellCore's. Blocks while the command runs: call run off the main thread.
 *
 * A command is this app's own Linux user, not root: toybox, /proc, getprop, pm, am and dumpsys as far as Android lets
 * an app, the network, and the app's own files. ShellCore.TOOL_LINES tells the model the same.
 */
final class ShellTool {
    private ShellTool() {}

    /** off, ask or auto (ShellCore), from the chat preferences; ask until the person chooses. */
    static String mode(Context c) {
        return ShellCore.mode(EngineSetup.prefs(c).getString(ShellCore.PREF, ShellCore.ASK));
    }

    static void setMode(Context c, String mode) {
        EngineSetup.prefs(c).edit().putString(ShellCore.PREF, ShellCore.mode(mode)).apply();
    }

    /** The model's tool list names shell: any mode but off. */
    static boolean offered(Context c) {
        return !ShellCore.OFF.equals(mode(c));
    }

    /** The setting in the words Settings and /shell show. */
    static String label(String mode) {
        return ShellCore.OFF.equals(mode) ? "Off" : ShellCore.AUTO.equals(mode) ? "Runs without asking" : "Asks first";
    }

    /**
     * The folder commands start in: "workspace" beside the models in the app's external files, which a file manager
     * and a USB cable can reach; the app's internal files when that storage is away. Made when first asked for.
     */
    static File workspace(Context c) {
        File base = c.getExternalFilesDir(null);
        File dir = new File(base != null ? base : c.getFilesDir(), "workspace");
        if (!dir.isDirectory() && !dir.mkdirs() && base != null) {
            dir = new File(c.getFilesDir(), "workspace");
            if (!dir.isDirectory() && !dir.mkdirs()) android.util.Log.w("TensorFold", "shell: the workspace folder could not be made");
        }
        return dir;
    }

    /**
     * The shell's home: "home" in the app's internal files. Not the workspace, because shared storage keeps no file
     * permissions and no links: ~/.ssh must be the app's alone (the SSH server refuses keys anyone else could
     * write), and ~/bin holds links.
     */
    static File home(Context c) {
        File dir = new File(c.getFilesDir(), "home");
        if (!dir.isDirectory() && !dir.mkdirs()) android.util.Log.w("TensorFold", "shell: the home folder could not be made");
        return dir;
    }

    /** True when this build carries the SSH programs (SshCore). */
    static boolean hasSsh(Context c) {
        return new File(c.getApplicationInfo().nativeLibraryDir, SshCore.LIBRARY).isFile();
    }

    /**
     * ~/bin with a link per SSH program name to the one library that is all of them. Android runs a program only
     * from the app's native library folder, and that folder moves with every update, so the links are checked each
     * time and made again when they point elsewhere. Returns ~/bin, or null when there is nothing to put on the PATH.
     */
    static File links(Context c) {
        if (!hasSsh(c)) return null;
        File bin = new File(home(c), "bin");
        if (!bin.isDirectory() && !bin.mkdirs()) return null;
        String target = new File(c.getApplicationInfo().nativeLibraryDir, SshCore.LIBRARY).getAbsolutePath();
        for (String name : SshCore.PROGRAMS) {
            File link = new File(bin, name);
            try {
                String now = null;
                try {
                    now = android.system.Os.readlink(link.getAbsolutePath());
                } catch (Exception none) {
                    // no link yet, or a plain file in its place
                }
                if (target.equals(now)) continue;
                link.delete();
                android.system.Os.symlink(target, link.getAbsolutePath());
            } catch (Exception e) {
                android.util.Log.w("TensorFold", "shell: no link for " + name + ": " + e);
            }
        }
        return bin;
    }

    /** {@code maxChars}: how much output the result keeps for the screen (the model's share is cut from it later). */
    static ShellCore.Result run(Context c, String command, int timeoutSeconds, int maxChars, ShellCore.Cancel cancel) {
        ShellCore.Request q = new ShellCore.Request(command);
        File work = workspace(c);
        q.dir = work.isDirectory() ? work : c.getFilesDir();
        File home = home(c);
        // Added to the app's own environment, so ANDROID_ROOT and the rest stay as Android set them.
        Map<String, String> env = new HashMap<>();
        env.put("HOME", home.getAbsolutePath());
        env.put("WORKSPACE", q.dir.getAbsolutePath());
        env.put("PWD", q.dir.getAbsolutePath());
        env.put("TMPDIR", c.getCacheDir().getAbsolutePath());
        File bin = links(c);
        String path = System.getenv("PATH");
        if (bin != null) env.put("PATH", bin.getAbsolutePath() + (path == null || path.isEmpty() ? "" : ":" + path));
        q.env = env;
        q.timeoutSeconds = timeoutSeconds;
        q.maxChars = maxChars;
        q.cancel = cancel;
        // Android has no process handles: what the command started is found in /proc and ended by its id.
        q.killer = android.os.Process::killProcess;
        return ShellCore.run(q);
    }
}
