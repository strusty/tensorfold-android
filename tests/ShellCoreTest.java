package com.thinkoff.tensorfold;

import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

/**
 * The shell tool on the host: real commands through /bin/sh. What is checked is what the chat relies on: the exit
 * code and the merged output, the time limit and Stop ending the command and what it started, a cut that keeps the
 * head and the tail, the folder and the environment, and output that is no clean text.
 */
public final class ShellCoreTest {
    private static int n;

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        n++;
    }

    private static ShellCore.Result run(String command) {
        return ShellCore.run(new ShellCore.Request(command));
    }

    /** A process counts as gone when /proc no longer lists it, or lists it as a zombie nobody has collected yet. */
    private static boolean gone(int pid) throws Exception {
        File stat = new File("/proc/" + pid + "/stat");
        for (int i = 0; i < 40; i++) {
            if (!stat.exists()) return true;
            try {
                String s = new String(Files.readAllBytes(stat.toPath()), "ISO-8859-1");
                if (s.substring(s.lastIndexOf(')') + 1).trim().startsWith("Z")) return true;
            } catch (java.io.IOException e) {
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }

    /** Some live process has this word among its arguments (a zombie has none). */
    private static boolean running(String word) throws Exception {
        for (int i = 0; i < 40; i++) {
            boolean found = false;
            File[] procs = new File("/proc").listFiles();
            if (procs != null) for (File f : procs) {
                if (!f.getName().matches("\\d+")) continue;
                try {
                    String line = new String(Files.readAllBytes(new File(f, "cmdline").toPath()), "ISO-8859-1");
                    found |= java.util.Arrays.asList(line.split("\0")).contains(word);
                } catch (java.io.IOException gone) {
                    // ended since the listing
                }
            }
            if (!found) return false;
            Thread.sleep(50);
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        // Echo, exit codes, stderr in the same stream and in order.
        ShellCore.Result r = run("echo hello");
        check(r.exitCode == 0 && r.output.equals("hello\n") && !r.timedOut && !r.cancelled && !r.truncated && r.error == null,
                "echo: " + r.exitCode + " [" + r.output + "]");
        check(r.forModel().matches("exit 0 \\(\\d+ ms\\)\nhello\n"), "forModel: " + r.forModel());
        check(r.wallMs >= 0 && r.wallMs < 5000, "wall time " + r.wallMs);
        r = run("exit 3");
        check(r.exitCode == 3 && r.output.isEmpty(), "exit 3: " + r.exitCode);
        check(r.forModel().matches("exit 3 \\(\\d+ ms\\)\n\\(no output\\)"), "empty output says so: " + r.forModel());
        r = run("echo out; echo err 1>&2; echo out2");
        check(r.output.equals("out\nerr\nout2\n"), "stderr merged: [" + r.output + "]");
        r = run("no_such_command_here_42");
        check(r.exitCode == 127 && r.output.contains("not found"), "unknown command: " + r.exitCode + " [" + r.output + "]");
        r = run("false && echo no; echo \"a < b > c\" | tr a-z A-Z");
        check(r.exitCode == 0 && r.output.equals("A < B > C\n"), "operators and quotes: [" + r.output + "]");
        r = run("printf 'one\\ntwo\\n'\nprintf 'three\\n'");
        check(r.output.equals("one\ntwo\nthree\n"), "two lines of script: [" + r.output + "]");
        r = run("cat");
        check(r.exitCode == 0 && r.output.isEmpty() && r.wallMs < 5000, "stdin is closed: cat ends at once, " + r.wallMs + " ms");
        r = run("");
        check(r.exitCode == 0 && r.output.isEmpty(), "empty command: " + r.exitCode);

        // The folder and the environment.
        File dir = Files.createTempDirectory("shellcore").toFile();
        try {
            ShellCore.Request q = new ShellCore.Request("pwd; echo \"$HOME|$TF_TEST_VALUE|${PATH:+path}\"; echo made > here.txt");
            q.dir = dir;
            Map<String, String> env = new HashMap<>();
            env.put("HOME", dir.getPath());
            env.put("TF_TEST_VALUE", "it's \"set\"");
            q.env = env;
            r = ShellCore.run(q);
            check(r.output.equals(dir.getCanonicalPath() + "\n" + dir.getPath() + "|it's \"set\"|path\n")
                    || r.output.equals(dir.getPath() + "\n" + dir.getPath() + "|it's \"set\"|path\n"), "dir and env: [" + r.output + "]");
            check(new File(dir, "here.txt").isFile(), "a relative file lands in the folder");
            q = new ShellCore.Request("echo x");
            q.dir = new File(dir, "missing");
            r = ShellCore.run(q);
            check(r.error != null && r.exitCode == -1 && r.forModel().startsWith("not run: the shell could not be started"),
                    "a folder that is not there: " + r.forModel());
        } finally {
            new File(dir, "here.txt").delete();
            dir.delete();
        }

        // The time limit ends the command, and what it started in the background.
        ShellCore.Request slow = new ShellCore.Request("echo before; sleep 30 & echo $!; sleep 30 & echo $!; wait");
        slow.timeoutSeconds = 1;
        long t0 = System.nanoTime();
        r = ShellCore.run(slow);
        long took = (System.nanoTime() - t0) / 1_000_000;
        check(r.timedOut && !r.cancelled && r.exitCode == -1, "timeout flag");
        check(took >= 900 && took < 2500, "timeout returns within about 2 s: " + took + " ms");
        check(r.output.startsWith("before\n"), "output before the timeout is kept: [" + r.output + "]");
        check(r.forModel().startsWith("timed out after 1 s and was killed\nbefore\n"), "timeout for the model: " + r.forModel());
        String[] pids = r.output.trim().split("\n");
        check(pids.length == 3, "two child ids printed: " + r.output);
        for (int i = 1; i < pids.length; i++) check(gone(Integer.parseInt(pids[i].trim())), "child " + pids[i] + " still runs after the timeout");
        // The plain case, found again by its odd length: no "sleep 30.0173" is left anywhere on the machine.
        slow = new ShellCore.Request("sleep 30.0173");
        slow.timeoutSeconds = 1;
        t0 = System.nanoTime();
        r = ShellCore.run(slow);
        took = (System.nanoTime() - t0) / 1_000_000;
        check(r.timedOut && took < 2500, "plain sleep 30 with a 1 s limit: " + took + " ms");
        check(r.forModel().equals("timed out after 1 s and was killed\n(no output)"), "timeout with nothing printed: " + r.forModel());
        check(!running("30.0173"), "sleep 30.0173 still runs after its timeout");
        slow = new ShellCore.Request("sleep 1");
        slow.timeoutSeconds = 10_000;
        check(ShellCore.run(slow).exitCode == 0, "a limit over the cap still runs");

        // Android's way to end the children: their ids from /proc, given to the killer.
        Process tree = new ProcessBuilder("/bin/sh", "-c", "sleep 30 & sleep 30 & wait").start();
        int root = ShellCore.pidOf(tree);
        check(root > 0, "pid of a process");
        java.util.List<Integer> kids = new java.util.ArrayList<>();
        for (int i = 0; i < 40 && kids.size() < 2; i++) {
            Thread.sleep(25);
            kids = ShellCore.descendants(root);
        }
        check(kids.size() == 2, "two children found in /proc: " + kids);
        java.util.List<Integer> asked = new java.util.ArrayList<>();
        ShellCore.kill(tree, asked::add);
        check(asked.containsAll(kids) && asked.contains(root) && asked.size() == 3, "the killer got the shell and both children: " + asked);
        check(tree.waitFor(2, java.util.concurrent.TimeUnit.SECONDS), "the shell itself is dead");
        for (int k : kids) check(gone(k), "child " + k + " still runs after kill");
        check(ShellCore.descendants(root).isEmpty(), "nothing left below it");

        // Stop.
        final ShellCore.Cancel stop = new ShellCore.Cancel();
        ShellCore.Request held = new ShellCore.Request("echo started; sleep 30");
        held.cancel = stop;
        Thread presser = new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException ignored) {
            }
            stop.cancel();
        });
        t0 = System.nanoTime();
        presser.start();
        r = ShellCore.run(held);
        took = (System.nanoTime() - t0) / 1_000_000;
        check(r.cancelled && !r.timedOut && r.exitCode == -1, "cancel flag");
        check(took >= 250 && took < 2000, "cancel returns soon: " + took + " ms");
        check(r.output.equals("started\n") && r.forModel().startsWith("stopped by the user after "), "cancel keeps the output: " + r.forModel());
        r = ShellCore.run(held);
        check(r.cancelled && r.wallMs == 0 && r.output.isEmpty(), "already stopped: nothing is started");

        // A child left in the background holds the pipe open; the result does not wait for it.
        t0 = System.nanoTime();
        r = run("sleep 5 & echo left $!");
        took = (System.nanoTime() - t0) / 1_000_000;
        check(r.exitCode == 0 && r.output.startsWith("left ") && took < 3000, "background child: " + took + " ms [" + r.output + "]");
        new ProcessBuilder("/bin/sh", "-c", "kill " + r.output.trim().substring(5)).start().waitFor();

        // More output than the model should get: head and tail, and how much is gone.
        ShellCore.Request many = new ShellCore.Request("i=1; while [ $i -le 2000 ]; do echo \"line $i of the listing\"; i=$((i+1)); done");
        many.maxChars = 600;
        r = ShellCore.run(many);
        check(r.truncated && r.exitCode == 0, "truncated flag");
        check(r.output.startsWith("line 1 of the listing\nline 2 of the listing\n"), "head kept: " + r.output.substring(0, 60));
        check(r.output.endsWith("line 1999 of the listing\nline 2000 of the listing\n"), "tail kept");
        java.util.regex.Matcher gap = java.util.regex.Pattern.compile("\n\\[\\.\\.\\. ([0-9,]+) characters cut here \\.\\.\\.\\]\n").matcher(r.output);
        check(gap.find(), "the gap is named: " + r.output);
        int cut = Integer.parseInt(gap.group(1).replace(",", ""));
        int whole = 0;
        for (int i = 1; i <= 2000; i++) whole += ("line " + i + " of the listing\n").length();
        check(r.output.length() - gap.group().length() + 1 + cut == whole, "kept + cut = all: " + r.output.length() + " + " + cut + " vs " + whole);
        check(r.output.length() <= 600 + 60, "within the budget and its gap line: " + r.output.length());
        boolean wholeLines = true;
        for (String line : r.output.split("\n")) wholeLines &= line.matches("line \\d+ of the listing|\\[\\.\\.\\. .*");
        check(wholeLines, "only whole lines: " + r.output);
        check(r.clipped(100_000).length() == whole && r.forModel(100_000).endsWith("line 2000 of the listing\n"), "the same result, a larger budget");
        check(r.forModel(200).length() < r.forModel().length(), "and a smaller one");
        ShellCore.Request fits = new ShellCore.Request("echo short");
        fits.maxChars = 6;
        check(!ShellCore.run(fits).truncated && ShellCore.run(fits).output.equals("short\n"), "exactly the budget is not cut");

        // Far more than is kept in memory: the first and the last of it, and no waiting on a full pipe.
        ShellCore.Request flood = new ShellCore.Request("head -c 3000000 /dev/zero | tr '\\0' 'a'; echo; echo the-end");
        flood.timeoutSeconds = 30;
        r = ShellCore.run(flood);
        check(r.exitCode == 0 && r.truncated, "flood ran: " + r.status());
        check(r.output.length() <= ShellCore.DEFAULT_CHARS + 80 && r.output.startsWith("aaaa") && r.output.endsWith("\nthe-end\n"),
                "flood: head and tail, " + r.output.length() + " characters");
        java.util.regex.Matcher about = java.util.regex.Pattern.compile("\\[\\.\\.\\. about ([0-9,]+) characters cut here \\.\\.\\.\\]").matcher(r.output);
        check(about.find() && Long.parseLong(about.group(1).replace(",", "")) > 2_900_000, "flood: the gap counts what was never kept");
        check(r.clipped(10_000_000).length() <= ShellCore.KEEP_BYTES + 80, "never more than KEEP_BYTES in memory: " + r.clipped(10_000_000).length());

        // Colour codes and other terminal marks are taken out.
        r = run("printf '\\033[1;31mred\\033[0m plain \\033[2K\\033]0;title\\007done\\r\\nnext\\rline\\tx\\n'");
        check(r.output.equals("red plain done\nnext\nline\tx\n"), "ansi stripped: [" + r.output.replace("\u001B", "ESC") + "]");
        check(ShellCore.clean("a\u001B[38;5;196mb\u001B[mc\u0007\u0000d\u001B(Be").equals("abcde"), "clean: " + ShellCore.clean("a\u001B[38;5;196mb\u001B[mc\u0007\u0000d\u001B(Be"));
        check(ShellCore.clean("tab\there\nnew").equals("tab\there\nnew") && ShellCore.clean(null).isEmpty(), "tabs and line ends stay");

        // Bytes that are no text do not throw and leave no control characters.
        r = run("head -c 4096 /dev/urandom; echo; echo after");
        check(r.exitCode == 0 && r.output.endsWith("\nafter\n"), "binary junk: " + r.status());
        // One check for the lot, so the number of checks printed is the same on every run.
        int control = -1;
        for (int i = 0; i < r.output.length(); i++) {
            char c = r.output.charAt(i);
            if (!(c == '\n' || c == '\t' || (c >= 0x20 && c != 0x7F))) control = c;
        }
        check(control < 0, "control character left in the output: " + control);
        r = run("printf '\\377\\376ok\\300\\n'; printf 'caf\\303\\251 \\360\\237\\230\\200\\n'");
        check(r.output.equals("��ok�\ncafé 😀\n"), "bad bytes replaced, good UTF-8 kept: [" + r.output + "]");

        // clip() on its own.
        check(ShellCore.clip("short", 10).equals("short") && ShellCore.clip("", 0).isEmpty(), "clip leaves a short text");
        String c = ShellCore.clip("abcdefghijklmnopqrstuvwxyz", 10);
        check(c.equals("abcde\n[... 16 characters cut here ...]\nvwxyz"), "clip: " + c);
        String emoji = ShellCore.clip("ab😀cd😀ef😀gh", 6);
        boolean pairs = true;
        for (int i = 0; i < emoji.length(); i++) {
            if (Character.isHighSurrogate(emoji.charAt(i))) pairs &= i + 1 < emoji.length() && Character.isLowSurrogate(emoji.charAt(i + 1));
            if (Character.isLowSurrogate(emoji.charAt(i))) pairs &= i > 0 && Character.isHighSurrogate(emoji.charAt(i - 1));
        }
        check(pairs && emoji.contains("characters cut here"), "half an emoji: " + emoji);
        check(ShellCore.clip("abcdef", 0).equals("[... 6 characters cut here ...]"), "no budget: " + ShellCore.clip("abcdef", 0));

        // An earlier result is shortened to its status line and a little output.
        StringBuilder big = new StringBuilder("exit 0 (12 ms)\n");
        for (int i = 0; i < 100; i++) big.append("row ").append(i).append('\n');
        String old = ShellCore.older(big.toString(), 60);
        check(old.startsWith("exit 0 (12 ms)\nrow 0\n") && old.endsWith("row 99\n") && old.contains("characters cut here") && old.length() < 160, "older: " + old);
        check(ShellCore.older("exit 0 (1 ms)\nok\n", 60).equals("exit 0 (1 ms)\nok\n") && ShellCore.older("exit 1 (1 ms)", 5).equals("exit 1 (1 ms)"), "older leaves a short one");

        // What the chat shows.
        r = run("echo 'a ``` b'");
        String shown = ShellCore.transcript("echo 'a ``` b'", r, 4000);
        check(shown.startsWith("```terminal\n$ echo 'a ''' b'\na ''' b\n```\nexit 0 ("), "transcript: " + shown);
        check(shown.indexOf("```", 3) == shown.lastIndexOf("```"), "one block only: " + shown);
        check(ShellCore.transcript("rm -rf x", "Not run: you said no.").equals("```terminal\n$ rm -rf x\n```\nNot run: you said no."), "declined transcript");
        check(ShellCore.transcript("true", run("true"), 4000).matches("(?s)```terminal\n\\$ true\n```\nexit 0 \\(\\d+ ms\\)"), "no output, no empty line");

        // The mode and the time limit as the model or the person may write them.
        check(ShellCore.mode(null).equals("ask") && ShellCore.mode("").equals("ask") && ShellCore.mode("banana").equals("ask"), "unknown mode asks");
        check(ShellCore.mode("OFF").equals("off") && ShellCore.mode(" Auto ").equals("auto") && ShellCore.mode("ask").equals("ask"), "modes");
        check(ShellCore.isMode("Ask") && ShellCore.isMode("off") && ShellCore.isMode("AUTO") && !ShellCore.isMode("on") && !ShellCore.isMode(null), "isMode");
        check(ShellCore.timeoutSeconds(null) == 20 && ShellCore.timeoutSeconds("") == 20 && ShellCore.timeoutSeconds("soon") == 20, "default limit");
        check(ShellCore.timeoutSeconds("45") == 45 && ShellCore.timeoutSeconds(" 60s ") == 60 && ShellCore.timeoutSeconds("30.5") == 30
                && ShellCore.timeoutSeconds("90 seconds") == 90, "limits as written");
        check(ShellCore.timeoutSeconds("600") == 120 && ShellCore.timeoutSeconds("999999") == 120 && ShellCore.timeoutSeconds("0") == 20
                && ShellCore.timeoutSeconds("-5") == 20, "limit capped");
        check(ShellCore.TOOL_LINES.startsWith("\nshell: command, timeout_seconds") && ShellCore.TOOL_LINES.contains("never root")
                && !ShellCore.TOOL_LINES.endsWith("\n"), "the tool line");
        System.out.println("ShellCoreTest: " + n + " checks passed");
    }
}
