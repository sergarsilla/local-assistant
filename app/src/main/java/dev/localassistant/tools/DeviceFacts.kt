package dev.localassistant.tools

import android.content.Context
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import dev.localassistant.AssistantRuntime
import dev.localassistant.commands.DeviceFact
import java.util.Locale

/** What the phone knows about itself, asked of Android rather than read off the Settings app. */
internal object DeviceFacts {
    fun answer(fact: DeviceFact, spanish: Boolean): String = when (fact) {
        DeviceFact.BATTERY -> {
            val battery = AssistantRuntime.context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val charging = if (!battery.isCharging) "" else if (spanish) " y está cargando" else " and it is charging"
            if (spanish) "Tienes un $level % de batería$charging." else "The battery is at $level%$charging."
        }
        DeviceFact.STORAGE -> {
            // Settings counts in powers of ten, and the two should agree.
            val free = StatFs(Environment.getDataDirectory().path).availableBytes / 1e9
            val locale = if (spanish) Locale.forLanguageTag("es-ES") else Locale.ENGLISH
            val said = "%.1f GB".format(locale, free)
            if (spanish) "Te quedan $said libres." else "You have $said free."
        }
    }
}
