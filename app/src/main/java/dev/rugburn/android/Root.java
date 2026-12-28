package dev.rugburn.android;

import java.io.File;
import java.util.concurrent.TimeUnit;

/** One command as root. Only ever called after the player switched a root feature on. */
final class Root {
    private Root() {}

    /** What the command printed, or null if there is no root to be had. */
    static String run(String command, int seconds) {
        for (String su : new String[] {"su", "/system/bin/su"}) {
            File out = null;
            try {
                out = File.createTempFile("root", ".txt");
                Process p = new ProcessBuilder(su, "-c", command).redirectErrorStream(true).redirectOutput(out).start();
                if (!p.waitFor(seconds, TimeUnit.SECONDS)) p.destroy();
                String text = new String(java.nio.file.Files.readAllBytes(out.toPath()), "UTF-8");
                boolean refused = !p.isAlive() && p.exitValue() != 0 && text.toLowerCase().contains("denied");
                return refused ? null : text;
            } catch (java.io.IOException e) {
                // No such su: try the next.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } finally {
                if (out != null) out.delete();
            }
        }
        return null;
    }
}
