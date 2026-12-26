package io.github.noamcohen48.tap.host

/** Runs every command through a fake child answering [stdout]/[exitCode]; records argv. */
internal fun scriptedAdb(
    stdout: String,
    exitCode: Int = 0,
    commands: MutableList<List<String>> = mutableListOf(),
): Adb =
    testAdb(
        ProcessStarter { command ->
            commands += command
            FakeProcess(stdout = stdout, exitCode = exitCode)
        },
    )
