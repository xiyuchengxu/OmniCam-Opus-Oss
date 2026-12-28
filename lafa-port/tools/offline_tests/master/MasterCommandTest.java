package local.jiege.ui;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;

/** Runs the compiled Kotlin command helper against short-lived local Java processes, never su. */
public final class MasterCommandTest {
    private static CommandResult execute(List<String> command, long timeout) throws Exception {
        Method run = DiagnosticsKt.class.getDeclaredMethod("runCommand", List.class, long.class);
        run.setAccessible(true);
        return (CommandResult) run.invoke(null, command, timeout);
    }

    private static List<String> fixture(String arg) {
        return List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), MasterCommandTest.class.getName(), arg);
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1) {
            switch (args[0]) {
                case "sleep" -> Thread.sleep(15_000);
                case "success" -> System.out.print("test");
                case "error" -> {
                    System.err.print("Permission denied");
                    System.exit(1);
                }
                default -> throw new AssertionError(args[0]);
            }
            return;
        }
        CommandResult success = execute(fixture("success"), 5);
        if (!"test".equals(success.successOutput()) || success.getExitCode() != 0)
            throw new AssertionError("lost stdout");
        CommandResult failure = execute(fixture("error"), 5);
        if (failure.getExitCode() != 1 || failure.successOutput() != null
                || !"Permission denied".equals(failure.getOutput()))
            throw new AssertionError("lost exit code/stderr");
        CommandResult absent = execute(List.of("omnicam-test-missing-command-gt8"), 2);
        if (absent.getExitCode() != null || !absent.getFailure().contains("无法启动"))
            throw new AssertionError("missing binary");
        CommandResult slow = execute(fixture("sleep"), 1);
        if (slow.getExitCode() != null || !slow.getFailure().contains("超时"))
            throw new AssertionError("timeout");
        System.out.println("PASS compiled Kotlin process helper: success, error, missing executable and timeout");
    }
}
