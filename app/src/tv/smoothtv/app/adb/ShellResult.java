package tv.smoothtv.app.adb;

/** Result of executing a command over an ADB shell stream. */
public final class ShellResult {
    public final int exitCode;
    public final String output;

    public ShellResult(int exitCode, String output) {
        this.exitCode = exitCode;
        this.output = output == null ? "" : output;
    }

    public boolean ok() {
        return exitCode == 0;
    }

    public String firstLine() {
        String s = output.replace("\r", "");
        int nl = s.indexOf('\n');
        return (nl >= 0 ? s.substring(0, nl) : s).trim();
    }

    public String trimmed() {
        return output.replace("\r", "").trim();
    }
}
