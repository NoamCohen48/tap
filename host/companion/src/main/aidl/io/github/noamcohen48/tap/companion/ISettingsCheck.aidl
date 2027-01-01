package io.github.noamcohen48.tap.companion;

interface ISettingsCheck {
    /** Run a fixed, read-and-tap check in Android Settings. Null means it passed. */
    @nullable String runCheck() = 0;
    void destroy() = 16777114;
}
