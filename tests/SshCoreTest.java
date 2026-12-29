package com.thinkoff.tensorfold;

/** SshCore: which text is a public key, how /sshd reads its words, and that the command lines hold together. */
public final class SshCoreTest {
    private static int checks = 0;

    private static void yes(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) throws Exception {
        String ed = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIGq0p1x9b0mXkq0p1x9b0mXkq0p1x9b0mXkq0p1x9b0m";
        yes(ed.equals(SshCore.publicKeyLine(ed)), "a bare ed25519 key");
        yes((ed + " stuart@laptop").equals(SshCore.publicKeyLine("  " + ed + "   stuart@laptop  ")), "spaces are tidied, the name kept");
        yes(SshCore.publicKeyLine("ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAABAQC7vbqajDhA0p1x9b0mXkq0p1x9b0mXkq0p1x9b0mXkq0p1x9b0m== me") != null, "rsa");
        yes(SshCore.publicKeyLine("ecdsa-sha2-nistp256 AAAAE2VjZHNhLXNoYTItbmlzdHAyNTYAAAAIbmlzdHAyNTYAAABBBEmKSENjQEezOmxkZMy7opKgwFB9nkt5YRrYMjNuG5N87uRgg6CLrbo5wAdT/y6v0mKV0U2w0WZ2YB/++Tpockg=") != null, "ecdsa");
        // Options before the key type would run something at login.
        yes(SshCore.publicKeyLine("command=\"rm -rf ~\" " + ed) == null, "a command= prefix is refused");
        yes(SshCore.publicKeyLine("no-pty " + ed) == null, "any option prefix is refused");
        yes(SshCore.publicKeyLine(ed + "\nssh-ed25519 AAAA") == null, "two lines are refused");
        yes(SshCore.publicKeyLine(ed + "\rx") == null, "a carriage return is refused");
        yes(SshCore.publicKeyLine("ssh-ed25519 short") == null, "too short to be a key");
        yes(SshCore.publicKeyLine("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIGq0p1x9b0mXkq0p1x9b0mXkq0p1x9b0m$(id)") == null, "shell marks in the key are refused");
        yes(SshCore.publicKeyLine("-----BEGIN OPENSSH PRIVATE KEY-----") == null, "a private key is not a public one");
        yes(SshCore.publicKeyLine(null) == null && SshCore.publicKeyLine("") == null, "nothing");

        yes("status".equals(SshCore.verb("")) && "status".equals(SshCore.verb(null)) && "status".equals(SshCore.verb("status")), "status");
        yes("start".equals(SshCore.verb(" START ")), "start, any case");
        yes("stop".equals(SshCore.verb("stop now")), "stop");
        yes("allow".equals(SshCore.verb("allow " + ed)) && ed.equals(SshCore.rest("allow   " + ed)), "allow and its key");
        yes(SshCore.verb("restart") == null && SshCore.verb("rm -rf") == null, "anything else is no verb");
        yes(SshCore.rest("start").isEmpty() && SshCore.rest("").isEmpty(), "nothing after the verb");

        // The command lines: sh must be able to read them, and the server's line must hold its safety switches.
        for (String script : new String[] {SshCore.showKey(), SshCore.start(), SshCore.stop(), SshCore.status()}) {
            Process p = new ProcessBuilder("/bin/sh", "-n", "-c", script).redirectErrorStream(true).start();
            String said = new String(p.getInputStream().readAllBytes());
            yes(p.waitFor() == 0, "sh reads the script: " + said);
        }
        String start = SshCore.start();
        yes(start.contains(" -s "), "the server takes no passwords");
        yes(start.contains("-p " + SshCore.PORT), "the server's port");
        yes(start.contains("</dev/null >>"), "the server does not keep the shell's pipe");
        yes(start.indexOf("authorized_keys") < start.indexOf("dropbear -E"), "no server before a key may log in");
        yes(SshCore.PORT > 1024, "an app cannot take a port under 1024");

        // Run for real with stand-ins for the programs: no key, no server.
        java.io.File home = java.nio.file.Files.createTempDirectory("sshcore").toFile();
        ProcessBuilder pb = new ProcessBuilder("/bin/sh", "-c", SshCore.start()).redirectErrorStream(true);
        pb.environment().put("HOME", home.getAbsolutePath());
        Process p = pb.start();
        String said = new String(p.getInputStream().readAllBytes());
        yes(p.waitFor() == 1 && said.contains("No key may log in yet"), "start without a key stops: " + said);
        pb = new ProcessBuilder("/bin/sh", "-c", SshCore.stop()).redirectErrorStream(true);
        pb.environment().put("HOME", home.getAbsolutePath());
        p = pb.start();
        said = new String(p.getInputStream().readAllBytes());
        yes(p.waitFor() == 0 && said.contains("Not running"), "stop when nothing runs: " + said);
        pb = new ProcessBuilder("/bin/sh", "-c", SshCore.status()).redirectErrorStream(true);
        pb.environment().put("HOME", home.getAbsolutePath());
        p = pb.start();
        said = new String(p.getInputStream().readAllBytes());
        yes(p.waitFor() == 0 && said.contains("Not running") && said.contains("Keys that may log in: 0"), "status: " + said);
        new java.io.File(home, ".ssh").delete();
        home.delete();
        System.out.println("SshCoreTest: " + checks + " checks passed");
    }
}
