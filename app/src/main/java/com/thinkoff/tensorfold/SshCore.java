package com.thinkoff.tensorfold;

import java.util.regex.Pattern;

/**
 * SSH from and into the app's shell, with Dropbear (libdropbearmulti.so: one program that is ssh, scp, the key tool
 * and the server, by the name it is started under). Plain Java: the command lines and the checks, which the host tests
 * read. ShellTool puts the programs on the shell's PATH and gives the shell a private home; ChatActivity runs what
 * /ssh and /sshd build here through the same path as a typed "!command".
 *
 * Keys only. The server takes no passwords (the build has no password login at all), listens on PORT, and runs only
 * after "/sshd start"; it is a child of the app and ends with it. Whoever holds a key in authorized_keys gets the same
 * shell the shell tool has: this app's own Linux user, its files, and with them the Google, Slack and Outlook
 * connections. That is why a key is added by the person with "/sshd allow" and by nothing else in the app.
 */
final class SshCore {
    private SshCore() {}

    /** Above 1024: an app cannot take port 22. The number Termux made usual. */
    static final int PORT = 8022;

    /** The names libdropbearmulti.so answers to; ShellTool links each of them in ~/bin. */
    static final String[] PROGRAMS = {"ssh", "dbclient", "scp", "dropbear", "dropbearkey"};

    static final String LIBRARY = "libdropbearmulti.so";

    /** What the shell tool's description gains when the programs are there. */
    static final String TOOL_NOTE = " ssh and scp (Dropbear) are on the PATH, keys in ~/.ssh.";

    private static final String SETUP = "mkdir -p \"$HOME/.ssh\" && chmod 700 \"$HOME/.ssh\" || exit 1\n";

    /** This phone's own key for logging in elsewhere: made when missing, then its public line is printed. */
    static String showKey() {
        return SETUP
                + "[ -f \"$HOME/.ssh/id_dropbear\" ] || dropbearkey -t ed25519 -f \"$HOME/.ssh/id_dropbear\" >/dev/null 2>&1"
                + " || { echo 'The key could not be made.'; exit 1; }\n"
                + "echo \"This phone's public key (put it in the other machine's ~/.ssh/authorized_keys):\"\n"
                + "dropbearkey -y -f \"$HOME/.ssh/id_dropbear\" | grep '^ssh-'";
    }

    /**
     * Starts the server unless it runs. Its output goes to a file: a server that kept the shell's pipe open would
     * hold the command until its time ran out.
     */
    static String start() {
        return SETUP
                + "[ -s \"$HOME/.ssh/authorized_keys\" ] || { echo 'No key may log in yet. Add one first: /sshd allow <public key line>'; exit 1; }\n"
                + "chmod 600 \"$HOME/.ssh/authorized_keys\"\n"
                + "[ -f \"$HOME/.ssh/host_ed25519\" ] || dropbearkey -t ed25519 -f \"$HOME/.ssh/host_ed25519\" >/dev/null 2>&1"
                + " || { echo 'The host key could not be made.'; exit 1; }\n"
                + running() + " && { echo \"Already running on port " + PORT + ".\"; exit 0; }\n"
                + "dropbear -E -s -e -p " + PORT + " -r \"$HOME/.ssh/host_ed25519\" -D \"$HOME/.ssh\" -P \"$HOME/.ssh/sshd.pid\""
                + " </dev/null >>\"$HOME/.ssh/sshd.log\" 2>&1\n"
                + "sleep 1\n"
                + running() + " || { echo 'The server did not start:'; tail -n 5 \"$HOME/.ssh/sshd.log\"; exit 1; }\n"
                + "echo \"SSH server running on port " + PORT + " (keys only). It stops when the app closes.\"\n"
                + addresses();
    }

    static String stop() {
        return running() + " || { echo 'Not running.'; exit 0; }\n"
                + "kill \"$(cat \"$HOME/.ssh/sshd.pid\")\" && rm -f \"$HOME/.ssh/sshd.pid\" && echo 'SSH server stopped.'";
    }

    static String status() {
        return "if " + running() + "; then echo \"Running on port " + PORT + ".\"; else echo 'Not running.'; fi\n"
                + "n=0; [ -f \"$HOME/.ssh/authorized_keys\" ] && n=$(grep -c '^[a-z]' \"$HOME/.ssh/authorized_keys\")\n"
                + "echo \"Keys that may log in: $n\"\n"
                + addresses();
    }

    private static String running() {
        return "{ [ -f \"$HOME/.ssh/sshd.pid\" ] && kill -0 \"$(cat \"$HOME/.ssh/sshd.pid\")\" 2>/dev/null; }";
    }

    /** Where to connect: the phone's addresses, as far as an app may read them. */
    private static String addresses() {
        return "a=$(ip -4 -o addr show scope global 2>/dev/null | awk '{sub(/\\/.*/,\"\",$4); print $4}' | tr '\\n' ' ')\n"
                + "[ -n \"$a\" ] && echo \"Connect with: ssh -p " + PORT + " phone@<one of: $a>\"\n"
                + "true";
    }

    private static final Pattern KEY = Pattern.compile(
            "^(ssh-ed25519|ssh-rsa|ecdsa-sha2-nistp(256|384|521)|sk-ssh-ed25519@openssh\\.com|sk-ecdsa-sha2-nistp256@openssh\\.com)"
                    + " [A-Za-z0-9+/]{40,}={0,3}( [^\\r\\n]{0,200})?$");

    /**
     * The one line to append to authorized_keys, or null when the text is not a public key. No options before the
     * key type (a "command=" prefix would be a way to run something on login), one line, nothing after a line break.
     */
    static String publicKeyLine(String typed) {
        if (typed == null) return null;
        String line = typed.trim().replaceAll("[ \\t]+", " ");
        return KEY.matcher(line).matches() ? line : null;
    }

    /** "start", "stop", "status" or "allow"; "status" for nothing; null for anything else. */
    static String verb(String args) {
        String a = args == null ? "" : args.trim();
        if (a.isEmpty()) return "status";
        String first = a.split("\\s+", 2)[0].toLowerCase(java.util.Locale.ROOT);
        return first.equals("start") || first.equals("stop") || first.equals("status") || first.equals("allow") ? first : null;
    }

    /** What follows the verb. */
    static String rest(String args) {
        String[] parts = (args == null ? "" : args.trim()).split("\\s+", 2);
        return parts.length < 2 ? "" : parts[1].trim();
    }
}
