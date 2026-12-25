package com.kai.companion

import android.content.Context
import android.content.SharedPreferences
import java.util.Calendar
import java.util.Locale

object MemoryStore {
    private const val PREFS_NAME = "kai_memory"
    private const val KEY_BDAY_SHOWN = "bday_2026_shown"

    data class FamilyMember(val name: String, val role: String, val desc: String)

    val family = listOf(
        FamilyMember("Brandon", "Dad", "Created KaiCompanion and takes Kai on camping & road trips."),
        FamilyMember("Makayla", "Mom", "The sweetest mom ever! Phrase 'kai buddo its mom' unlocks Mom Mode."),
        FamilyMember("Yuki", "Wife (Deceased)", "Kai's beloved orange Shiba wife. Forever in our hearts."),
        FamilyMember("Saiya", "Daughter", "Kai's living black, tan, and white Shiba daughter."),
        FamilyMember("Sassy", "Granddaughter", "Kai's living Shiba granddaughter."),
        FamilyMember("The Big 3", "Trips", "Epic outdoor camping trips with the Shiba family.")
    )

    fun checkSpecialPhrase(input: String): DeviceTools.KaiReply? {
        val q = input.lowercase(Locale.ROOT).trim().replace("'", "")
        if (q.contains("kai buddo its mom")) {
            return DeviceTools.KaiReply("happy_greeting", "Oh hi MOM! I've missed you so much!")
        }
        return null
    }

    fun isBirthdayTime(): Boolean {
        val now = Calendar.getInstance()
        return now.get(Calendar.YEAR) == 2026 &&
               now.get(Calendar.MONTH) == Calendar.DECEMBER &&
               now.get(Calendar.DAY_OF_MONTH) == 26
    }

    fun wasBirthdayShown(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_BDAY_SHOWN, false)
    }

    fun markBirthdayShown(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_BDAY_SHOWN, true).apply()
    }

    fun resetBirthday(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().remove(KEY_BDAY_SHOWN).apply()
    }
}
