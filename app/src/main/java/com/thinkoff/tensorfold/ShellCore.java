package com.thinkoff.tensorfold;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The shell tool's own logic, in plain Java so the host tests run it: one command line through {@code sh -c}, its
 * output read on a thread of its own, a time limit, a Stop hook, and the text the model and the chat get back.
 * ShellTool adds the Android part (the folder, the environment, the setting).
 *
 * The command runs as the app's own Linux user. That is no root, and it is still not harmless: the app's files hold
 * the Google, Slack and Outlook connection tokens, and the model reads text it did not write (web results, mail).
 * So the model's commands are shown to the person first unless they chose otherwise: see the modes below.
 */
final class ShellCore {
    private ShellCore() {}

    /** The tool's name in a call. */
    static final String TOOL = "shell";

    /** The setting's key in the chat preferences, and its three values. */
    static final String PREF = "shell_mode";
    /** OFF: not offered to the model, a call is refused. ASK: each command is shown first. AUTO: runs unasked. */
    static final String OFF = "off", ASK = "ask", AUTO = "auto";

    /** A saved or typed mode; anything else is ASK, the careful one. */
    static String mode(String raw) {
        String m = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return m.equals(OFF) || m.equals(AUTO) ? m : ASK;
    }

    /** True for exactly the three mode words, in any case: what /shell and Settings accept. */
    static boolean isMode(String raw) {
        String m = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return m.equals(OFF) || m.equals(ASK) || m.equals(AUTO);
    }

    static final int DEFAULT_TIMEOUT_S = 20, MAX_TIMEOUT_S = 120;
    /** Bytes of output kept while a command runs: the first half and the last half of this. */
    static final int KEEP_BYTES = 256 * 1024;
    /** Characters of output handed back when the caller names no budget. */
    static final int DEFAULT_CHARS = 6000;
    /**
     * What the chat uses. The app sends a prompt of at most about 1,700 tokens (EngineSetup.promptBudget), counted at
     * three characters a token, so one result of 6,000 characters would be the whole prompt and more. The newest
     * result gets MODEL_CHARS; the ones before it in the same answer are cut to OLDER_CHARS when the next one comes,
     * as phone control keeps only its newest screen. The person sees more of it than the model does.
     */
    static final int MODEL_CHARS = 2400, OLDER_CHARS = 300, SHOWN_CHARS = 4000;
    /** Commands the model may run for one message from the person; then it has to answer. */
    static final int MAX_CALLS = 8;

    /**
     * The line in the model's tool list (AgentTools.systemBlock). It says what the command can reach and that it is
     * not root, so the model does not promise what the phone will refuse. Kept short: every chat with tools sends
     * it, and the phone reads its prompt slowly (see AgentTools). It has not been tried on a model yet.
     */
    static final String TOOL_LINES = "\nshell: command, timeout_seconds (optional, default 20, max 120) (runs an sh command line "
            + "on this phone as this app's own user, never root: toybox tools, /proc, getprop, pm/am/dumpsys as far as an "
            + "app may, the network, this app's own files; ssh and scp are on the PATH with keys in ~/.ssh; starts in a workspace "
            + "folder. Never say you have root)";

    /** "30", "30s", "30.5": seconds between 1 and MAX_TIMEOUT_S; anything unreadable is the default. */
    static int timeoutSeconds(String raw) {
        if (raw == null) return DEFAULT_TIMEOUT_S;
        Matcher m = Pattern.compile("^\\s*(\\d{1,6})(?:[.,]\\d+)?\\s*(?:s|sec|secs|seconds)?\\s*$").matcher(raw);
        if (!m.matches()) return DEFAULT_TIMEOUT_S;
        int s = Integer.parseInt(m.group(1));
        return s < 1 ? DEFAULT_TIMEOUT_S : Math.min(s, MAX_TIMEOUT_S);
    }

    /** Stop for a running command: the chat's Stop button calls cancel(), the run sees it within 50 ms. */
    static final class Cancel {
        private volatile boolean cancelled;

        void cancel() {
            cancelled = true;
        }

        boolean cancelled() {
            return cancelled;
        }
    }

    /** Ends a process by its id. Android has no process handles, so ShellTool passes android.os.Process.killProcess. */
    interface PidKiller {
        void kill(int pid);
    }

    static final class Request {
        final String command;
        /** The folder the command starts in; null is the caller's own. */
        File dir;
        /** Added to the environment the app already has (so PATH stays). */
        Map<String, String> env;
        int timeoutSeconds = DEFAULT_TIMEOUT_S;
        int maxChars = DEFAULT_CHARS;
        Cancel cancel;
        PidKiller killer;

        Request(String command) {
            this.command = command;
        }
    }

    static final class Result {
        /** The command's exit code; -1 when it did not end by itself (timed out, stopped, never started). */
        final int exitCode;
        final boolean timedOut, cancelled;
        /** Some output is not in {@link #output}: over the character budget, or over KEEP_BYTES while it ran. */
        final boolean truncated;
        /** stdout and stderr together as printed, cleaned, within the request's character budget. */
        final String output;
        final long wallMs;
        /** Why the shell could not be started; null when it was. */
        final String error;

        private final String all;
        private final int joinAt;
        private final long droppedBytes;
        private final int timeoutSeconds;

        private Result(int exitCode, boolean timedOut, boolean cancelled, String all, int joinAt, long droppedBytes,
                       long wallMs, String error, int timeoutSeconds, int maxChars) {
            this.exitCode = exitCode;
            this.timedOut = timedOut;
            this.cancelled = cancelled;
            this.all = all;
            this.joinAt = joinAt;
            this.droppedBytes = droppedBytes;
            this.wallMs = wallMs;
            this.error = error;
            this.timeoutSeconds = timeoutSeconds;
            this.output = clip(all, joinAt, droppedBytes, maxChars);
            this.truncated = droppedBytes > 0 || all.length() > Math.max(0, maxChars);
        }

        /** The output again, within another budget (the model gets less than the screen shows). */
        String clipped(int maxChars) {
            return clip(all, joinAt, droppedBytes, maxChars);
        }

        /** "exit 0 (132 ms)", or what ended it instead. */
        String status() {
            if (error != null) return "not run: " + error;
            if (cancelled) return "stopped by the user after " + wallMs + " ms";
            if (timedOut) return "timed out after " + timeoutSeconds + " s and was killed";
            return "exit " + exitCode + " (" + wallMs + " ms)";
        }

        /** The tool message: the status line, then the output. */
        String forModel() {
            return status() + "\n" + (output.isEmpty() ? "(no output)" : output);
        }

        String forModel(int maxChars) {
            String out = clipped(maxChars);
            return status() + "\n" + (out.isEmpty() ? "(no output)" : out);
        }
    }

    /** Runs the command and waits for it: call it off the main thread. Never throws. */
    static Result run(Request q) {
        long t0 = System.nanoTime();
        int timeout = Math.max(1, Math.min(q.timeoutSeconds, MAX_TIMEOUT_S));
        if (q.cancel != null && q.cancel.cancelled()) return new Result(-1, false, true, "", 0, 0, 0, null, timeout, q.maxChars);
        // A host JVM (the tests) has no /system/bin/sh.
        String sh = new File("/system/bin/sh").canExecute() ? "/system/bin/sh" : "/bin/sh";
        ProcessBuilder pb = new ProcessBuilder(sh, "-c", q.command == null ? "" : q.command);
        pb.redirectErrorStream(true);
        if (q.dir != null) pb.directory(q.dir);
        final Process p;
        try {
            if (q.env != null) pb.environment().putAll(q.env);
            p = pb.start();
        } catch (IOException | RuntimeException e) {
            return new Result(-1, false, false, "", 0, 0, ms(t0), "the shell could not be started (" + e.getMessage() + ")",
                    timeout, q.maxChars);
        }
        // Nothing can be typed into it: a command that reads its input gets the end of it at once.
        try {
            p.getOutputStream().close();
        } catch (IOException ignored) {
        }
        final Capture kept = new Capture(KEEP_BYTES);
        // Its own thread: the pipe holds 64 KB, and a command that prints more than that would otherwise wait for a
        // reader that is waiting for the command.
        Thread reader = new Thread(() -> kept.drain(p.getInputStream()), "shell-output");
        reader.setDaemon(true);
        reader.start();

        long deadline = t0 + timeout * 1_000_000_000L;
        boolean timedOut = false, cancelled = false;
        try {
            while (!p.waitFor(50, TimeUnit.MILLISECONDS)) {
                if (q.cancel != null && q.cancel.cancelled()) {
                    cancelled = true;
                    break;
                }
                if (System.nanoTime() - deadline >= 0) {
                    timedOut = true;
                    break;
                }
            }
        } catch (InterruptedException e) {
            cancelled = true;
            Thread.currentThread().interrupt();
        }
        if (timedOut || cancelled) kill(p, q.killer);
        // What the pipe still holds is read. A child left in the background can keep the pipe open for as long as it
        // lives ("sleep 100 &"), so the reader gets a moment, not for ever; it is a daemon thread and ends with the pipe.
        try {
            reader.join(timedOut || cancelled ? 500 : 1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        int code = -1;
        if (!timedOut && !cancelled) {
            try {
                code = p.exitValue();
            } catch (IllegalThreadStateException ignored) {
            }
        }
        Capture.Text text = kept.text();
        return new Result(code, timedOut, cancelled, text.all, text.joinAt, text.droppedBytes, ms(t0), null, timeout, q.maxChars);
    }

    private static long ms(long t0) {
        return (System.nanoTime() - t0) / 1_000_000L;
    }

    /** The first and the last half of what was printed; what came between, once the budget was full, is only counted. */
    private static final class Capture {
        private final byte[] head, tail;
        private int headLen, tailAt;
        private long total;

        Capture(int keep) {
            head = new byte[keep / 2];
            tail = new byte[keep - keep / 2];
        }

        void drain(InputStream in) {
            byte[] buf = new byte[8192];
            try {
                for (int n; (n = in.read(buf)) >= 0; ) add(buf, n);
            } catch (IOException ignored) {
                // The process was killed and its pipe closed: what was read so far stands.
            }
        }

        private synchronized void add(byte[] b, int n) {
            int at = 0;
            if (headLen < head.length) {
                at = Math.min(n, head.length - headLen);
                System.arraycopy(b, 0, head, headLen, at);
                headLen += at;
            }
            for (; at < n; at++) {
                tail[tailAt] = b[at];
                tailAt = (tailAt + 1) % tail.length;
            }
            total += n;
        }

        static final class Text {
            final String all;
            final int joinAt;
            final long droppedBytes;

            Text(String all, int joinAt, long droppedBytes) {
                this.all = all;
                this.joinAt = joinAt;
                this.droppedBytes = droppedBytes;
            }
        }

        synchronized Text text() {
            long afterHead = total - headLen;
            int tailLen = (int) Math.min(afterHead, tail.length);
            byte[] end = new byte[tailLen];
            // The ring's oldest byte is at tailAt once it has wrapped.
            int from = afterHead > tail.length ? tailAt : 0;
            for (int i = 0; i < tailLen; i++) end[i] = tail[(from + i) % tail.length];
            long dropped = afterHead - tailLen;
            if (dropped == 0) {
                // One piece: a character whose bytes lie on both sides of the join stays whole.
                byte[] whole = new byte[headLen + tailLen];
                System.arraycopy(head, 0, whole, 0, headLen);
                System.arraycopy(end, 0, whole, headLen, tailLen);
                String s = clean(new String(whole, StandardCharsets.UTF_8));
                return new Text(s, s.length(), 0);
            }
            String first = clean(new String(head, 0, headLen, StandardCharsets.UTF_8));
            String last = clean(new String(end, StandardCharsets.UTF_8));
            return new Text(first + last, first.length(), dropped);
        }
    }

    // Colour and cursor codes (CSI), window titles and links (OSC), and the short two-character escapes.
    private static final Pattern ANSI = Pattern.compile(
            "\u001B\\[[0-?]*[ -/]*[@-~]|\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)?|\u001B[ -/]*[0-~]?");
    private static final Pattern CONTROL = Pattern.compile("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]");

    /**
     * Output as text a chat can show and a model can read: terminal escape codes and other control characters out,
     * line ends as \n. Bytes that are no UTF-8 have already become U+FFFD when the bytes were read as text.
     */
    static String clean(String s) {
        if (s == null || s.isEmpty()) return "";
        String t = ANSI.matcher(s).replaceAll("");
        t = t.replace("\r\n", "\n").replace('\r', '\n');
        return CONTROL.matcher(t).replaceAll("");
    }

    /** The head and the tail of a text longer than the budget, with a line between them that says how much is gone. */
    static String clip(String text, int maxChars) {
        return clip(text, text.length(), 0, maxChars);
    }

    /**
     * {@code droppedBytes}: output that was never kept (over KEEP_BYTES), lying between text[0, joinAt) and the rest.
     * Then the head is taken from before the join and the tail from after it, so the gap sits where the cut is.
     */
    private static String clip(String text, int joinAt, long droppedBytes, int maxChars) {
        int budget = Math.max(0, maxChars);
        if (droppedBytes == 0 && text.length() <= budget) return text;
        int n = text.length();
        int h, t;
        if (droppedBytes == 0) {
            h = budget / 2;
            t = budget - h;
        } else {
            t = Math.min(budget - budget / 2, n - joinAt);
            h = Math.min(budget - t, joinAt);
            t = Math.min(budget - h, n - joinAt);
        }
        int tailFrom = n - t;
        // Whole lines where a line end is near, and never half of a two-unit character.
        int nl = text.lastIndexOf('\n', h - 1);
        if (nl >= 0 && h - nl <= 120) h = nl + 1;
        int nl2 = text.indexOf('\n', tailFrom);
        if (tailFrom > 0 && nl2 >= 0 && nl2 - tailFrom <= 120) tailFrom = nl2 + 1;
        if (h > 0 && h < n && Character.isHighSurrogate(text.charAt(h - 1))) h--;
        if (tailFrom > 0 && tailFrom < n && Character.isLowSurrogate(text.charAt(tailFrom))) tailFrom++;
        if (tailFrom < h) tailFrom = h;
        long cut = (long) (tailFrom - h) + droppedBytes;
        String first = text.substring(0, h), last = text.substring(tailFrom);
        // Bytes are not characters, so with bytes in the count it is "about".
        String gap = "[... " + (droppedBytes > 0 ? "about " : "") + String.format(Locale.US, "%,d", cut) + " characters cut here ...]";
        return first + (first.isEmpty() || first.endsWith("\n") ? "" : "\n") + gap + (last.isEmpty() ? "" : "\n") + last;
    }

    /** An earlier result in the same answer: its status line and a little of its output, so the newest one has room. */
    static String older(String forModel, int maxChars) {
        if (forModel == null) return "";
        int nl = forModel.indexOf('\n');
        if (nl < 0 || forModel.length() - nl - 1 <= maxChars) return forModel;
        return forModel.substring(0, nl + 1) + clip(forModel.substring(nl + 1), maxChars);
    }

    /**
     * What the chat shows for one command: the command and its output in one fenced block (RichText draws a
     * "terminal" block in a fixed-width face, without code colours), and the status line under it.
     */
    static String transcript(String command, Result r, int maxChars) {
        String out = r.clipped(maxChars);
        return "```terminal\n$ " + unfence(command) + (out.isEmpty() ? "" : "\n" + unfence(out)) + "\n```\n" + r.status();
    }

    /** A command that did not run (declined, switched off, over the limit), in the same block. */
    static String transcript(String command, String why) {
        return "```terminal\n$ " + unfence(command) + "\n```\n" + why;
    }

    /** Output with ``` in it would end the block early. */
    private static String unfence(String s) {
        String t = s == null ? "" : s.replace("```", "'''");
        return t.endsWith("\n") ? t.substring(0, t.length() - 1) : t;
    }

    // Ending a command that ran out of time or was stopped.

    /**
     * Kills the shell and what it started. The children are found first: once the shell is dead they belong to init
     * and nothing links them to this command any more ("sleep 30" would sit there for its 30 s, holding the pipe).
     */
    static void kill(Process p, PidKiller killer) {
        int pid = pidOf(p);
        List<Integer> children = killer != null && pid > 0 ? descendants(pid) : new ArrayList<>();
        // A desktop JVM has process handles and kills the tree itself. Android has none (the method is not there),
        // so there the ids read from /proc go to the killer.
        try {
            Object handle = Process.class.getMethod("toHandle").invoke(p);
            Class<?> handles = Class.forName("java.lang.ProcessHandle");
            Object all = handles.getMethod("descendants").invoke(handle);
            java.lang.reflect.Method end = handles.getMethod("destroyForcibly");
            for (Object h : ((java.util.stream.Stream<?>) all).toArray()) end.invoke(h);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        // The shell by its id too, while it is still ours to name: destroyForcibly is only asked to be as hard.
        if (killer != null && pid > 0) {
            try {
                killer.kill(pid);
            } catch (RuntimeException ignored) {
            }
        }
        p.destroyForcibly();
        for (int child : children) {
            try {
                killer.kill(child);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static final Pattern PID_IN_NAME = Pattern.compile("pid=(\\d+)");

    /** The process id, or -1. Android's Process has no pid(); its toString() names it ("Process[pid=123, ...]"). */
    static int pidOf(Process p) {
        try {
            Object v = Process.class.getMethod("pid").invoke(p);
            if (v instanceof Long) return (int) (long) (Long) v;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        Matcher m = PID_IN_NAME.matcher(String.valueOf(p));
        try {
            return m.find() ? Integer.parseInt(m.group(1)) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Every process below {@code root}, from /proc/N/stat ("pid (name) state parent ..."). An app sees its own
     * processes there, which is all a command of its can have started.
     */
    static List<Integer> descendants(int root) {
        Map<Integer, List<Integer>> childrenOf = new HashMap<>();
        File[] procs = new File("/proc").listFiles();
        if (procs != null) for (File f : procs) {
            String name = f.getName();
            if (name.isEmpty() || name.charAt(0) < '0' || name.charAt(0) > '9') continue;
            try {
                String stat = new String(Files.readAllBytes(new File(f, "stat").toPath()), StandardCharsets.ISO_8859_1);
                // The name may hold spaces and brackets: the fields are counted from its last ")".
                String[] rest = stat.substring(stat.lastIndexOf(')') + 1).trim().split("\\s+");
                int parent = Integer.parseInt(rest[1]);
                childrenOf.computeIfAbsent(parent, k -> new ArrayList<>()).add(Integer.parseInt(name));
            } catch (IOException | RuntimeException ignored) {
                // Gone since the listing, or not ours to read.
            }
        }
        List<Integer> out = new ArrayList<>();
        List<Integer> next = new ArrayList<>();
        next.add(root);
        while (!next.isEmpty() && out.size() < 4096) {
            List<Integer> kids = childrenOf.remove(next.remove(next.size() - 1));
            if (kids == null) continue;
            out.addAll(kids);
            next.addAll(kids);
        }
        return out;
    }
}
