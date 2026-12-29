package com.homerobot.plugin

import android.content.Intent
import org.godotengine.godot.Godot
import org.godotengine.godot.plugin.GodotPlugin
import org.godotengine.godot.plugin.SignalInfo
import org.godotengine.godot.plugin.UsedByGodot

class HomeRobotPlugin(godot: Godot) : GodotPlugin(godot) {
    override fun getPluginName() = "HomeRobotNative"

    override fun getPluginSignals() =
        mutableSetOf(SignalInfo("command_heard", String::class.java))

    @UsedByGodot
    fun startListening() {
        val context = activity ?: return
        context.startForegroundService(Intent(context, ListenerService::class.java))
    }
}
