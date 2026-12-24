package io.github.noamcohen48.tap.daemon.cli

import io.github.noamcohen48.tap.api.v1.LearnedApp
import io.github.noamcohen48.tap.api.v1.SetLearningRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/** `tap learn`: the apps whose sessions all add to their map, or one of them switched on or off. */
internal fun learningReport(
    line: CommandLine,
    admin: Administration,
): CliReport {
    admin.requireCompatible()
    val name = line.arguments.singleOrNull()
    if (name == null) {
        val apps = admin.listLearning()
        val text = apps.joinToString("\n", transform = ::learnedText).ifEmpty { "no app is learned; tap learn PACKAGE switches one on" }
        return CliReport(0, buildJsonObject { put("apps", JsonArray(apps.map(::learnedJson))) }, text)
    }
    val off = "--off" in line.options
    val pictures = "--no-pictures" !in line.options
    val request =
        SetLearningRequest
            .newBuilder()
            .setPackageName(name)
            .setOn(!off)
            .setMapName(line.options["--map"].orEmpty())
            .setPictures(pictures)
    val reply = admin.setLearning(request.build())
    if (off) {
        val data =
            buildJsonObject {
                put("package_name", name)
                put("learned", false)
            }
        return CliReport(0, data, "$name is not learned; a map it has stays")
    }
    val text =
        learnedText(reply.app) + "\nEvery session that uses it adds what it saw, until tap learn $name --off." +
            if (pictures) "\nIts pictures are not redacted: they show what the app shows. --no-pictures leaves them out." else ""
    return CliReport(0, learnedJson(reply.app), text)
}

private fun learnedJson(app: LearnedApp): JsonObject =
    buildJsonObject {
        put("package_name", app.packageName)
        put("learned", true)
        put("map_name", app.mapName)
        put("pictures", app.pictures)
        put("since_epoch_ms", app.sinceMs)
        if (app.hasLastAddedAtMs()) put("last_added_at_epoch_ms", app.lastAddedAtMs)
        put("steps", app.visits)
        if (app.stopped.isNotEmpty()) put("stopped", app.stopped)
    }

private fun learnedText(app: LearnedApp): String {
    val pictures = if (app.pictures) "with pictures" else "without pictures"
    val steps = if (app.visits == 1) "1 step" else "${app.visits} steps"
    val last = if (app.hasLastAddedAtMs()) "last added ${Instant.ofEpochMilli(app.lastAddedAtMs)}" else "nothing added yet"
    val stopped = if (app.stopped.isEmpty()) "" else "\n  nothing is learned now: ${app.stopped}"
    return "${app.packageName}  into map ${app.mapName}, $pictures, $steps, $last$stopped"
}
