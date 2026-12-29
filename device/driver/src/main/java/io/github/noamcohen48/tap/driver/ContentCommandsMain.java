package io.github.noamcohen48.tap.driver;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * An app_process entry point, run by ADB as shell, never by the UI instrumentation: several of
 * Android's own {@code content} commands in one process.
 *
 * <p>Started on its own, each one takes a new process, and from Android 14 on that process waits
 * most of a second as it ends. This one ends at once.
 *
 * <p>The class path also has Android's {@code content.jar}. The first argument is a mark that no
 * data can have; it separates the commands that follow, and is printed on a line of its own
 * before the first command and after each one.
 */
public final class ContentCommandsMain {
    private ContentCommandsMain() {}

    public static void main(String[] args) {
        int status = 1;
        try {
            // One stream, so what a command prints stays between its marks.
            System.setErr(System.out);
            Method content = Class.forName("com.android.commands.content.Content").getMethod("main", String[].class);
            String mark = args[0];
            System.out.println(mark);
            List<String> command = new ArrayList<>();
            for (int i = 1; i <= args.length; i++) {
                if (i < args.length && !args[i].equals(mark)) {
                    command.add(args[i]);
                    continue;
                }
                content.invoke(null, (Object) command.toArray(new String[0]));
                System.out.println();
                System.out.println(mark);
                command.clear();
            }
            status = 0;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            // The type only: a message can hold the test's data.
            System.out.println(failure.getClass().getName());
        } finally {
            System.out.flush();
            Runtime.getRuntime().halt(status);
        }
    }
}
