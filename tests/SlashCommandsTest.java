package com.thinkoff.tensorfold;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The chat box's commands: every name and alias is read, a path or an unknown /word stays a message for the model,
 * "!" runs a shell line, and the list offered while typing shows only for the start of a command.
 */
public final class SlashCommandsTest {
    private static int n;

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        n++;
    }

    private static String name(String line) {
        SlashCommands.Parsed p = SlashCommands.parse(line);
        return p == null ? null : p.command.name;
    }

    private static String args(String line) {
        SlashCommands.Parsed p = SlashCommands.parse(line);
        return p == null ? null : p.args;
    }

    private static String names(List<SlashCommands.Command> list) {
        StringBuilder sb = new StringBuilder();
        for (SlashCommands.Command c : list) sb.append(sb.length() > 0 ? "," : "").append(c.name);
        return sb.toString();
    }

    public static void main(String[] a) {
        // Every command, by its name and by each alias, alone and with something after it.
        String[] expected = {"help", "new", "stop", "model", "fast", "exact", "canvas", "tools", "shell", "sh", "ssh", "sshd", "stats", "copy",
                "settings", "version"};
        check(SlashCommands.ALL.size() == expected.length, "the table has " + SlashCommands.ALL.size() + " commands");
        for (int i = 0; i < expected.length; i++) {
            SlashCommands.Command c = SlashCommands.ALL.get(i);
            check(c.name.equals(expected[i]), "command " + i + " is " + c.name);
            check(!c.about.isEmpty() && c.about.indexOf('\n') < 0, c.name + " has a one-line description");
            check(c.name.equals(name("/" + c.name)) && "".equals(args("/" + c.name)), "/" + c.name + " alone");
            check(c.name.equals(name("/" + c.name + " x y")) && "x y".equals(args("/" + c.name + " x y")), "/" + c.name + " with arguments");
            check(c.name.equals(name("/" + c.name.toUpperCase() + "\tZ")), "/" + c.name + " in capitals, tab after it");
            check(c.usage().startsWith("/" + c.name), "usage of " + c.name);
            for (String alias : c.aliases) {
                check(c.name.equals(name("/" + alias)), "alias /" + alias);
                check(c.name.equals(name("/" + alias + " more")) && "more".equals(args("/" + alias + " more")), "alias /" + alias + " with arguments");
                check(SlashCommands.byName(alias) == c, "byName " + alias);
            }
        }
        check("help".equals(name("/?")) && "new".equals(name("/clear")) && "new".equals(name("/CLEAR")), "the two aliases");
        check("help".equals(name("/Help")) && "model".equals(name("/MoDeL Qwen4")) && "Qwen4".equals(args("/MoDeL Qwen4")), "case of the name, not of the argument");
        check(SlashCommands.byName("retry") == null && name("/retry") == null, "no /retry: the app cannot write a reply again");

        // Not commands: they go to the model as typed.
        for (String text : new String[]{"/sdcard/Download/x.txt", "/etc is a folder", "/unknown", "/unknown arg", "/", "/ help", "//help",
                "/helpme", "/help/", "/sh/", "/model.", "/newchat", "/stop!", "/home/user/new", "hello /help", " /help", "what does /help do?",
                "1/2 cup", "", "/?x", "/\nhelp", "and/or", "-/help"}) {
            check(SlashCommands.parse(text) == null, "should be a message, not a command: [" + text + "]");
        }
        check(SlashCommands.parse(null) == null, "null");

        // Arguments.
        check("ls -la /sdcard".equals(args("/sh ls -la /sdcard")), "sh arguments");
        check("echo \"a  b\" > f && cat < f".equals(args("/sh   echo \"a  b\" > f && cat < f  ")), "sh keeps the line, trims its ends");
        check("for f in *; do\n  echo $f\ndone".equals(args("/sh for f in *; do\n  echo $f\ndone")), "sh over several lines");
        check("cat x".equals(args("/sh\ncat x")), "a line break after the name");
        check("auto".equals(args("/shell auto")) && "".equals(args("/shell  ")), "shell mode argument");
        check("on".equals(args("/canvas on")) && "OFF".equals(args("/canvas OFF")), "canvas argument as typed");
        check("mini cpm".equals(args("/model   mini cpm ")), "model argument with a space");

        // "!" is /sh.
        check("sh".equals(name("!ls")) && "ls".equals(args("!ls")), "!ls");
        check("ls -l | head -3".equals(args("!ls -l | head -3")), "! with arguments");
        check("/system/bin/toybox --version".equals(args("!/system/bin/toybox --version")), "! and a path");
        check("echo hi\necho there".equals(args("!echo hi\necho there")), "! over two lines");
        check(SlashCommands.parse("! not a command") == null, "! and a space is a message");
        check(SlashCommands.parse("!") == null && SlashCommands.parse("!!") == null && SlashCommands.parse("!!! wow") == null
                && SlashCommands.parse("!\tx") == null && SlashCommands.parse("!\nls") == null, "bare and doubled ! are messages");
        check(SlashCommands.parse("wow!ls") == null && SlashCommands.parse(" !ls") == null, "! only at the start");

        // The list while typing.
        check(names(SlashCommands.suggest("/")).equals(String.join(",", expected)), "/ offers all: " + names(SlashCommands.suggest("/")));
        check(names(SlashCommands.suggest("/s")).equals("stop,shell,sh,ssh,sshd,stats,settings"), "/s: " + names(SlashCommands.suggest("/s")));
        check(names(SlashCommands.suggest("/sh")).equals("shell,sh"), "/sh: " + names(SlashCommands.suggest("/sh")));
        check(names(SlashCommands.suggest("/ST")).equals("stop,stats"), "/ST: " + names(SlashCommands.suggest("/ST")));
        check(names(SlashCommands.suggest("/cl")).equals("new"), "an alias's start: " + names(SlashCommands.suggest("/cl")));
        check(names(SlashCommands.suggest("/?")).equals("help"), "/?: " + names(SlashCommands.suggest("/?")));
        check(names(SlashCommands.suggest("/c")).equals("new,canvas,copy"), "/c: " + names(SlashCommands.suggest("/c")));
        check(SlashCommands.suggest("/help").isEmpty() && SlashCommands.suggest("/version").isEmpty(), "typed in full: nothing more to offer");
        check(SlashCommands.suggest("/shell").isEmpty(), "/shell in full, and /sh no longer fits");
        for (String text : new String[]{"", "hello", "h", "/sdcard/", "/x", "/help ", "/model q", "/sh ls", "!ls", "!", " /", "what /h", "/s\n"}) {
            check(SlashCommands.suggest(text).isEmpty(), "no list for [" + text + "]");
        }
        check(SlashCommands.suggest(null).isEmpty(), "null");

        // /help names every command and alias.
        String help = SlashCommands.help();
        for (SlashCommands.Command c : SlashCommands.ALL) {
            check(help.contains("\n" + c.usage()), "help lists " + c.usage());
            check(help.contains(c.about), "help describes " + c.name);
        }
        check(help.contains("/help, /?: ") && help.contains("/new, /clear: ") && help.contains("\n/sh <command>: ")
                && help.contains("\n/shell [off|ask|auto]: ") && help.contains("\n/model [name]: ") && help.contains("\n/canvas [on|off]: "), "help text: " + help);

        // on / off.
        check(SlashCommands.onOff("on") == Boolean.TRUE && SlashCommands.onOff(" ON ") == Boolean.TRUE && SlashCommands.onOff("off") == Boolean.FALSE
                && SlashCommands.onOff("Off") == Boolean.FALSE, "on and off");
        check(SlashCommands.onOff("") == null && SlashCommands.onOff(null) == null && SlashCommands.onOff("maybe") == null, "neither");

        // Which model a typed name means: ids and labels as ModelSpec has them.
        List<String[]> models = new ArrayList<>(Arrays.asList(
                new String[]{"lfm3-1.7b", "LFM3-1.7B"},
                new String[]{"minicpm5-2b", "MiniCPM5-2B"},
                new String[]{"minicpm5-15b", "MiniCPM5-15B"},
                new String[]{"qwen4", "Qwen4-35B-A3B"}));
        check(SlashCommands.pick("qwen4", models) == 3 && SlashCommands.pick("QWEN", models) == 3 && SlashCommands.pick("qwen4-35b", models) == 3, "qwen");
        check(SlashCommands.pick("lfm", models) == 0 && SlashCommands.pick("LFM3-1.7B", models) == 0 && SlashCommands.pick("1.7", models) == 0, "lfm");
        check(SlashCommands.pick("minicpm5-2b", models) == 1 && SlashCommands.pick("MiniCPM5 2B", models) == 1 && SlashCommands.pick("15b", models) == 2, "minicpm by size");
        check(SlashCommands.pick("mini", models) == SlashCommands.AMBIGUOUS && SlashCommands.pick("b", models) == SlashCommands.AMBIGUOUS, "two fit");
        check(SlashCommands.pick("gemma", models) == SlashCommands.NONE && SlashCommands.pick("", models) == SlashCommands.NONE
                && SlashCommands.pick("  ", models) == SlashCommands.NONE && SlashCommands.pick(null, models) == SlashCommands.NONE, "none fits");
        check(SlashCommands.pick("35b", models) == 3 && SlashCommands.pick("a3b", models) == 3, "a part of the label");
        models.add(new String[]{"qwen4-listed", "Qwen4 from your list"});
        check(SlashCommands.pick("qwen4", models) == 3, "the whole id wins over the start of another");
        check(SlashCommands.pick("qwen", models) == SlashCommands.AMBIGUOUS && SlashCommands.pick("listed", models) == 4
                && SlashCommands.pick("your list", models) == 4, "with a second Qwen4");
        System.out.println("SlashCommandsTest: " + n + " checks passed");
    }
}
