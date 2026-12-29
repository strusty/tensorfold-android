package com.thinkoff.tensorfold;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The commands typed in the chat box: "/help", "/model qwen", "!ls". Plain Java, so the host tests run it; ChatActivity
 * does what each one names. A line is a command only when its first word is one of the names below: "/sdcard/x.txt" or
 * "/etc is a folder" is a message for the model like any other, since people paste paths.
 */
final class SlashCommands {
    private SlashCommands() {}

    static final class Command {
        final String name;
        final String[] aliases;
        /** What may follow the name, as /help shows it; "" when nothing does. */
        final String hint;
        final String about;

        Command(String name, String hint, String about, String... aliases) {
            this.name = name;
            this.hint = hint;
            this.about = about;
            this.aliases = aliases;
        }

        /** "/model [name]". */
        String usage() {
            return "/" + name + (hint.isEmpty() ? "" : " " + hint);
        }
    }

    /** In the order /help lists them. */
    static final List<Command> ALL = Collections.unmodifiableList(Arrays.asList(
            new Command("help", "", "List these commands", "?"),
            new Command("new", "", "Start a new chat", "clear"),
            new Command("stop", "", "Stop the reply being written"),
            new Command("model", "[name]", "Choose the model, or switch to one that is on this phone"),
            new Command("fast", "", "Fast mode on (starts a new chat)"),
            new Command("exact", "", "Fast mode off: Exact mode (starts a new chat)"),
            new Command("canvas", "[on|off]", "Canvas on or off"),
            new Command("tools", "", "The tools the model has now"),
            new Command("shell", "[off|ask|auto]", "Show or set whether the model may run shell commands"),
            new Command("sh", "<command>", "Run a shell command yourself; !<command> does the same"),
            new Command("ssh", "", "Show this phone's SSH key, for logging in to other machines from the shell"),
            new Command("sshd", "[start|stop|status|allow <public key>]", "The SSH server into this app's shell (port 8022, keys only)"),
            new Command("stats", "", "Speed of the last reply and how full the chat's memory is"),
            new Command("copy", "", "Copy the last reply"),
            new Command("settings", "", "Open Settings"),
            new Command("version", "", "App version and model")));

    static Command byName(String word) {
        String w = word == null ? "" : word.toLowerCase(Locale.ROOT);
        for (Command c : ALL) {
            if (c.name.equals(w)) return c;
            for (String a : c.aliases) if (a.equals(w)) return c;
        }
        return null;
    }

    static final class Parsed {
        final Command command;
        /** What follows the name, trimmed; "" when nothing does. For /sh it is the command line, line breaks kept. */
        final String args;

        Parsed(Command command, String args) {
            this.command = command;
            this.args = args;
        }
    }

    /**
     * The command a typed line is, or null when it is a message for the model. "/" and a known name, then the end or
     * white space. "!" and anything but a space or another "!" is /sh: "!ls -l". "! no" and "!!!" stay messages.
     */
    static Parsed parse(String line) {
        if (line == null || line.length() < 2) return null;
        if (line.charAt(0) == '!') {
            char next = line.charAt(1);
            if (Character.isWhitespace(next) || next == '!') return null;
            return new Parsed(byName("sh"), line.substring(1).trim());
        }
        if (line.charAt(0) != '/') return null;
        int end = 1;
        while (end < line.length() && !Character.isWhitespace(line.charAt(end))) end++;
        Command c = byName(line.substring(1, end));
        return c == null ? null : new Parsed(c, line.substring(end).trim());
    }

    /**
     * The commands to offer while a name is being typed: the box holds "/" and the start of a name or an alias, and no
     * white space yet. Nothing for ordinary text, for a path ("/sdcard/"), or once the one command is typed in full.
     */
    static List<Command> suggest(String typed) {
        List<Command> out = new ArrayList<>();
        if (typed == null || typed.isEmpty() || typed.charAt(0) != '/') return out;
        for (int i = 1; i < typed.length(); i++) if (Character.isWhitespace(typed.charAt(i))) return out;
        String start = typed.substring(1).toLowerCase(Locale.ROOT);
        for (Command c : ALL) {
            boolean hit = c.name.startsWith(start);
            for (String a : c.aliases) hit |= !start.isEmpty() && a.startsWith(start);
            if (hit) out.add(c);
        }
        if (out.size() == 1 && out.get(0).name.equals(start)) out.clear();
        return out;
    }

    /** What /help shows. */
    static String help() {
        StringBuilder sb = new StringBuilder("Commands (typed in the message box; they are not sent to the model):");
        for (Command c : ALL) {
            sb.append("\n").append(c.usage());
            for (String a : c.aliases) sb.append(", /").append(a);
            sb.append(": ").append(c.about);
        }
        return sb.append("\nA line that starts with / and is none of these is sent to the model as it is.").toString();
    }

    /** "on" or "off" (also yes, no, 1, 0); null for nothing or anything else. */
    static Boolean onOff(String arg) {
        String a = arg == null ? "" : arg.trim().toLowerCase(Locale.ROOT);
        if (a.equals("on") || a.equals("yes") || a.equals("1") || a.equals("true")) return Boolean.TRUE;
        if (a.equals("off") || a.equals("no") || a.equals("0") || a.equals("false")) return Boolean.FALSE;
        return null;
    }

    /** {@link #pick}: nothing matched, or more than one did. */
    static final int NONE = -1, AMBIGUOUS = -2;

    /**
     * Which of the named things {@code want} means: each row holds the names one thing goes by (a model's id and its
     * label). A whole name wins, then the start of a name, then a part of one; case and the marks between words
     * ("qwen 4", "Qwen4-35B") do not count. NONE when nothing fits, AMBIGUOUS when two things fit equally well.
     */
    static int pick(String want, List<String[]> names) {
        String w = plain(want);
        if (w.isEmpty()) return NONE;
        for (int pass = 0; pass < 3; pass++) {
            int hit = NONE;
            for (int i = 0; i < names.size(); i++) {
                boolean fits = false;
                for (String name : names.get(i)) {
                    String n = plain(name);
                    fits |= pass == 0 ? n.equals(w) : pass == 1 ? n.startsWith(w) : n.contains(w);
                }
                if (!fits) continue;
                if (hit != NONE) return AMBIGUOUS;
                hit = i;
            }
            if (hit != NONE) return hit;
        }
        return NONE;
    }

    private static String plain(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}.]+", "");
    }
}
