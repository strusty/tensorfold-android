package com.thinkoff.tensorfold;

import java.util.Date;

/**
 * The shell tool's call in every form the parser reads for the other tools (AgentToolsParseTest), with what a command
 * line holds and a search query does not: "<", ">", "&&", quotes and line breaks. A command is read whole or the call
 * has none; it is never cut short, because half a command is another command.
 */
public final class ShellToolParseTest {
    private static int n;

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        n++;
    }

    /** The one shell call in the reply, or a failure that shows what was parsed instead. */
    private static AgentTools.Call one(String reply) {
        AgentTools.Parsed p = AgentTools.parse(reply);
        check(p.calls.size() == 1, "one call expected, got " + p.calls.size() + " for: " + reply);
        check(p.calls.get(0).name.equals("shell"), "the call is " + p.calls.get(0).name + " for: " + reply);
        return p.calls.get(0);
    }

    private static void command(String reply, String want) {
        AgentTools.Call c = one(reply);
        check(want.equals(c.args.get("command")), "command [" + c.args.get("command") + "], wanted [" + want + "] for: " + reply);
        check(!c.args.containsKey("_raw") && !c.args.containsKey("cmd"), "only command is left: " + c.args);
    }

    private static void noCommand(String reply) {
        AgentTools.Call c = one(reply);
        check(!c.args.containsKey("command") && !c.args.containsKey("_raw"), "no command expected, got " + c.args + " for: " + reply);
    }

    public static void main(String[] a) {
        final String hard = "cat < in.txt | grep -v \"^#\" > out.txt && echo 'done & dusted' || echo \"failed: $?\" 2>&1";
        final String lines = "for f in *.log; do\n  wc -l < \"$f\"\ndone";

        // The form the model is shown, with and without the <tool_call> the engine leaves out.
        command("<tool_call>\n<function=shell>\n<parameter=command>\nls -la\n</parameter>\n</function>\n</tool_call>", "ls -la");
        command("<function=shell>\n<parameter=command>\n" + hard + "\n</parameter>\n</function>", hard);
        command("<function=shell>\n<parameter=command>\n" + lines + "\n</parameter>\n</function>\n</tool_call>", lines);
        command("<function=shell><parameter=command>" + hard + "</parameter></function>", hard);
        AgentTools.Parsed said = AgentTools.parse("Let me look.\n\n<tool_call>\n<function=shell>\n<parameter=command>\ndf -h /data\n</parameter>\n</function>\n</tool_call>");
        check(said.calls.size() == 1 && said.text.equals("Let me look.") && "df -h /data".equals(said.calls.get(0).args.get("command")), "words before the call: " + said.text);
        AgentTools.Parsed sure = AgentTools.parse("Sure! function=shell>\n<parameter=command>\nuptime\n</parameter>\n</function>");
        check(sure.calls.size() == 1 && sure.text.equals("Sure!") && "uptime".equals(sure.calls.get(0).args.get("command")), "function= without its <");
        command("<function=tool_call>\n<function=shell>\n<parameter=command>\ngetprop ro.product.model\n</parameter>\n</function>\n</tool_call>", "getprop ro.product.model");
        command("<tool_call>\n<function=shell>\n<parameter=command>\nls\n</parameter>\n</tool_call>", "ls");

        // The time limit beside it, in either order.
        AgentTools.Call t = one("<function=shell>\n<parameter=command>\nping -c 3 1.1.1.1\n</parameter>\n<parameter=timeout_seconds>\n60\n</parameter>\n</function>");
        check("ping -c 3 1.1.1.1".equals(t.args.get("command")) && "60".equals(t.args.get("timeout_seconds")), "timeout after: " + t.args);
        t = one("<function=shell>\n<parameter=timeout_seconds>\n90\n</parameter>\n<parameter=command>\nfind / -name '*.so' 2>/dev/null | head\n</parameter>\n</function>");
        check("find / -name '*.so' 2>/dev/null | head".equals(t.args.get("command")) && "90".equals(t.args.get("timeout_seconds")), "timeout before: " + t.args);
        check(ShellCore.timeoutSeconds(t.args.get("timeout_seconds")) == 90, "and it is read as 90 s");

        // The parameter left open. Closed by the call's own end tag: the whole command, "<" included.
        command("<function=shell>\n<parameter=command>\n" + hard + "\n</function>", hard);
        command("<tool_call>\n<function=shell>\n<parameter=command>\n" + lines + "\n</tool_call>", lines);
        t = one("<function=shell>\n<parameter=timeout_seconds>\n30\n</parameter>\n<parameter=command>\nsort < a > b\n</function>");
        check("sort < a > b".equals(t.args.get("command")) && "30".equals(t.args.get("timeout_seconds")), "open tail after a closed one: " + t.args);
        t = one("<function=shell>\n<parameter=command>\nsort < a > b\n<parameter=timeout_seconds>\n30\n</function>");
        check("sort < a > b".equals(t.args.get("command")) && "30".equals(t.args.get("timeout_seconds")), "two open parameters: " + t.args);
        // Open to the end of the reply: it may have been cut by the reply limit, so it is no command.
        noCommand("<function=shell>\n<parameter=command>\nrm -r /sdcard/Download/tmp");
        noCommand("<tool_call>\n<function=shell>\n<parameter=command>\ncat a < b");
        noCommand("<function=shell>\n</function>");
        noCommand("<function=shell>\n<parameter=command>\n\n</parameter>\n</function>");

        // Arguments as JSON inside the call.
        command("<function=shell>{\"command\": \"ls -la\"}</function>", "ls -la");
        command("<function=shell>\n{\"command\": \"echo \\\"hi there\\\" > f && cat < f\", \"timeout_seconds\": 5}\n</function>", "echo \"hi there\" > f && cat < f");
        command("<function=shell>{\"cmd\": \"id\"}</function>", "id");
        noCommand("<function=shell>{\"timeout_seconds\": 5}</function>");

        // Qwen's own JSON call: alone, in tags after words, in a fence; quotes, a line break, a tab and braces inside.
        command("{\"name\": \"shell\", \"arguments\": {\"command\": \"ls -la /sdcard | head -5\"}}", "ls -la /sdcard | head -5");
        AgentTools.Parsed jt = AgentTools.parse("Checking.\n<tool_call>\n{\"name\": \"shell\", \"arguments\": {\"command\": \"grep -c \\\"a b\\\" < x.txt && echo ok\", \"timeout_seconds\": 45}}\n</tool_call>");
        check(jt.calls.size() == 1 && jt.text.equals("Checking.") && "grep -c \"a b\" < x.txt && echo ok".equals(jt.calls.get(0).args.get("command"))
                && "45".equals(jt.calls.get(0).args.get("timeout_seconds")), "json call in tags: " + (jt.calls.isEmpty() ? "none" : jt.calls.get(0).args));
        command("```json\n{\"name\": \"shell\", \"parameters\": {\"command\": \"echo one\\necho two\\tend\"}}\n```", "echo one\necho two\tend");
        command("{\"name\": \"shell\", \"arguments\": {\"command\": \"awk '{print $1}' f | sed 's/}}/x/' \"}}", "awk '{print $1}' f | sed 's/}}/x/'");
        command("{\"name\": \"shell\", \"arguments\": {\"command\": \"printf 'a\\\\nb' ; echo \\u0041/\\/\"}}", "printf 'a\\nb' ; echo A//");
        check(AgentTools.parse("Here is the format: {\"name\": \"shell\", \"arguments\": {\"command\": \"ls\"}}").calls.isEmpty(), "json after prose is text");
        check("a\"b\\c\n".equals(AgentTools.jsonString("{\"k\": \"a\\\"b\\\\c\\n\"}", "k")) && AgentTools.jsonString("{\"k\": \"never ends", "k") == null
                && AgentTools.jsonString("{\"other\": \"x\"}", "k") == null, "jsonString");

        // The tool's name as a tag, and the tool list's own "name: value" line.
        command("<shell>\n<command>\nls -la | grep x > out.txt\n</command>\n</tool>", "ls -la | grep x > out.txt");
        AgentTools.Parsed nt = AgentTools.parse("Looking.\n<tool_call>\n<shell>\n<command>" + hard + "</command>\n</shell>\n</tool_call>");
        check(nt.calls.size() == 1 && nt.text.equals("Looking.") && hard.equals(nt.calls.get(0).args.get("command")), "name-tag call in tags: " + nt.calls.size());
        command("<shell>\npwd\n</shell>", "pwd");
        check(AgentTools.parse("<shell><command>ls</command></shell> is how I would list the folder.").calls.isEmpty(), "name-tag with prose after is text");
        check(AgentTools.parse("Open a <shell> and type ls.").calls.isEmpty(), "the word in brackets inside a sentence is text");
        AgentTools.Parsed word = AgentTools.parse("<shell> is the place where commands are typed");
        check(word.calls.isEmpty() && word.text.startsWith("<shell> is the place"), "the word in brackets with no command is text");
        check(AgentTools.parse("Use it like this.\n<shell>").calls.isEmpty(), "the bare tag is text");
        AgentTools.Parsed pv = AgentTools.parse("I will check the folder. <tool_call> shell: ls -la /sdcard/Download </tool_call>");
        check(pv.calls.size() == 1 && "ls -la /sdcard/Download".equals(pv.calls.get(0).args.get("command")) && pv.text.equals("I will check the folder."), "name: value call");
        StringBuilder longLine = new StringBuilder("echo");
        for (int i = 0; i < 60; i++) longLine.append(" word").append(i);
        check(longLine.length() > 200, "the long line is over the 200 characters other tools keep");
        command("<tool_call> shell: " + longLine + " </tool_call>", longLine.toString());
        command("<function=shell>\n" + longLine + "\n</function>", longLine.toString());
        command("<function=shell>\nuname -a\n</function>", "uname -a");
        command("<tool_call> =shell <parameter=command> df -h | sort -k5 > /dev/null && echo ok </parameter> </function>", "df -h | sort -k5 > /dev/null && echo ok");

        // The other chat templates' spelling (BridgesCore.callForm).
        command("<invoke name=\"shell\">\n<parameter name=\"command\">" + hard + "</parameter>\n</invoke>", hard);
        command("<function name='shell'><parameter name='cmd'>whoami</parameter></function>", "whoami");

        // Quoted, explained, or followed by more words: text, not a call.
        String fenced = "Example only:\n```xml\n<function=shell>\n<parameter=command>\nrm -rf x\n</parameter>\n</function>\n```\nThat is the format.";
        check(AgentTools.parse(fenced).calls.isEmpty() && AgentTools.visible(fenced).contains("That is the format."), "a fenced example runs nothing");
        check(AgentTools.parse("For example:\n<function=shell>\n<parameter=command>\nrm -rf x\n</parameter>\n</function>").calls.isEmpty(), "an example after a lead-in");
        check(AgentTools.parse("To list files, write <function=shell><parameter=command>ls</parameter></function>").calls.isEmpty(), "an inline example at the end");
        check(AgentTools.parse("<function=shell><parameter=command>ls</parameter></function> lists the files.").calls.isEmpty(), "words after the call");
        AgentTools.Parsed both = AgentTools.parse(fenced + "\n<function=shell>\n<parameter=command>\nls\n</parameter>\n</function>");
        check(both.calls.size() == 1 && "ls".equals(both.calls.get(0).args.get("command")), "the real call after the example runs, the example does not");

        // Two calls at the end, and one beside another tool's.
        AgentTools.Parsed two = AgentTools.parse("Okay.\n<function=shell><parameter=command>cd /sdcard && ls</parameter></function>\n"
                + "<function=shell><parameter=command>df -h . 2>&1</parameter></function>");
        check(two.calls.size() == 2 && "cd /sdcard && ls".equals(two.calls.get(0).args.get("command")) && "df -h . 2>&1".equals(two.calls.get(1).args.get("command")), "two trailing calls");
        AgentTools.Parsed mix = AgentTools.parse("<function=save_note><parameter=text>a < b</parameter></function>\n<function=shell><parameter=command>date</parameter></function>");
        check(mix.calls.size() == 2 && "a < b".equals(mix.calls.get(0).args.get("text")) && mix.calls.get(0).name.equals("save_note")
                && "date".equals(mix.calls.get(1).args.get("command")), "beside another tool");
        // Other tools keep their loose reading: only shell's command is treated this way.
        AgentTools.Parsed open = AgentTools.parse("<function=tap>\n<parameter=id>\n12\n</function>");
        check("12".equals(open.calls.get(0).args.get("id")), "another tool's open parameter still reads");
        check("the Stopwatch tab".equals(AgentTools.parse("<function=tap>\nthe Stopwatch tab\n</function>").calls.get(0).args.get("_raw")), "another tool keeps _raw");

        // While the reply streams, the call is not on screen.
        String streaming = "Let me check.\n<function=shell>\n<parameter=command>\ncat /proc/memin";
        check(AgentTools.visible(streaming).equals("Let me check."), "visible while streaming: " + AgentTools.visible(streaming));

        // The tool list names shell only when it is not switched off, as its last line.
        Date now = new Date(0);
        String with = AgentTools.systemBlock(now, false, "", false, false, false, false, false, false, false, true);
        String without = AgentTools.systemBlock(now, false, "", false, false, false, false, false, false, false, false);
        check(with.equals(without + ShellCore.TOOL_LINES) && with.endsWith(ShellCore.TOOL_LINES), "shell is the last line of the list");
        check(!without.contains("shell") && without.equals(AgentTools.systemBlock(now, false, "", false, false, false, false, false, false, false)), "off: not named, the list as before");
        check(with.contains(AgentTools.LIST_HEAD + "set_timer: minutes\n") && with.contains("\nshell: command, timeout_seconds"), "the list and its head");
        String phone = AgentTools.systemBlock(now, true, "\nPhone control:\nread_screen", false, false, false, false, false, false, false, true);
        check(phone.endsWith("\nread_screen" + ShellCore.TOOL_LINES) && phone.contains("web_search"), "after the phone tools too");
        System.out.println("ShellToolParseTest: " + n + " checks passed");
    }
}
