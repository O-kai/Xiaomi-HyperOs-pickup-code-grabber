package io.github.okaidev.pickupcode;

import org.junit.Test;
import static org.junit.Assert.*;

/** Real pipes and processes, including enough output to fill both OS pipe buffers. */
public class ProcessOutputTest {
    private static Process fixture(String mode) throws Exception {
        String javaBin = System.getProperty("java.home") + java.io.File.separator + "bin"
                + java.io.File.separator + (isWindows() ? "java.exe" : "java");
        ProcessBuilder builder = new ProcessBuilder(javaBin, "-cp", System.getProperty("java.class.path"),
                Fixture.class.getName(), mode);
        clearJvmOptionEnvironment(builder);
        return builder.start();
    }

    private static void clearJvmOptionEnvironment(ProcessBuilder builder) {
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        builder.environment().remove("_JAVA_OPTIONS");
        builder.environment().remove("JDK_JAVA_OPTIONS");
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    @Test public void successfulQueryReturnsStdoutAndStderr() throws Exception {
        ProcessOutput.Result result = ProcessOutput.collect(fixture("success"), 3000);
        assertFalse(result.timedOut);
        assertEquals(0, result.code);
        assertEquals("42\n", result.out);
        assertEquals("warning\n", result.err);
    }

    @Test public void largeOutputDrainsBothPipesWithoutDeadlock() throws Exception {
        ProcessOutput.Result result = ProcessOutput.collect(fixture("large"), 5000);
        assertFalse(result.timedOut);
        assertEquals(0, result.code);
        assertEquals(262144, result.err.length());
        assertTrue(result.out.endsWith("PICKUP_ROW:19\n"));
    }

    @Test public void nonzeroExitRetainsDiagnosticOutput() throws Exception {
        ProcessOutput.Result result = ProcessOutput.collect(fixture("error"), 3000);
        assertEquals(7, result.code);
        assertEquals("bad sql", result.err);
    }

    @Test public void hangingChildTimesOutAndIsDestroyed() throws Exception {
        Process child = fixture("sleep");
        long start = System.nanoTime();
        ProcessOutput.Result result = ProcessOutput.collect(child, 150);
        assertTrue(result.timedOut);
        assertEquals(-1, result.code);
        assertTrue(java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 2000);
        assertTrue(child.waitFor(2, java.util.concurrent.TimeUnit.SECONDS));
    }

    @Test public void descendantHoldingPipesCannotBlockTimeoutCleanup() throws Exception {
        Process child = fixture("descendant");
        long start = System.nanoTime();
        ProcessOutput.Result result = ProcessOutput.collect(child, 150);
        assertTrue(result.timedOut);
        assertTrue(java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 2000);
        assertTrue(child.waitFor(2, java.util.concurrent.TimeUnit.SECONDS));
    }

    /** Small Java-only child process fixture so the test runs on Windows and Unix alike. */
    public static final class Fixture {
        public static void main(String[] args) throws Exception {
            String mode = args.length == 0 ? "success" : args[0];
            switch (mode) {
                case "success":
                    System.out.print("42\n");
                    System.err.print("warning\n");
                    return;
                case "large":
                    byte[] block = new byte[262144];
                    System.out.write(block);
                    System.out.flush();
                    System.err.write(block);
                    System.err.flush();
                    System.out.print("PICKUP_ROW:19\n");
                    return;
                case "error":
                    System.err.print("bad sql");
                    System.err.flush();
                    System.exit(7);
                    return;
                case "descendant":
                    String javaBin = System.getProperty("java.home") + java.io.File.separator + "bin"
                            + java.io.File.separator + (isWindows() ? "java.exe" : "java");
                    ProcessBuilder builder = new ProcessBuilder(javaBin, "-cp", System.getProperty("java.class.path"),
                            Fixture.class.getName(), "sleep");
                    clearJvmOptionEnvironment(builder);
                    Process child = builder.inheritIO().start();
                    child.waitFor();
                    return;
                case "sleep":
                    Thread.sleep(10000L);
                    return;
                default:
                    throw new IllegalArgumentException(mode);
            }
        }
    }
}
