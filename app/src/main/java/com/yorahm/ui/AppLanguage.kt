package com.yorahm.ui

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import androidx.annotation.StringRes
import com.yorahm.R

/**
 * D161: the app's language. Kept by Android as the app's own language (Settings → Apps → language shows and changes the
 * same value), so the app stores nothing; [SYSTEM] follows the phone. Picking one redraws the app in it.
 */
enum class AppLanguage(val tag: String?, @StringRes val label: Int) {
    SYSTEM(null, R.string.language_system),
    ENGLISH("en", R.string.language_english),
    KOREAN("ko", R.string.language_korean);

    companion object {
        fun current(context: Context): AppLanguage {
            val picked = context.getSystemService(LocaleManager::class.java).applicationLocales
            if (picked.isEmpty) return SYSTEM
            return entries.firstOrNull { it.tag == picked[0].language } ?: SYSTEM
        }

        fun set(context: Context, language: AppLanguage) {
            context.getSystemService(LocaleManager::class.java).applicationLocales =
                language.tag?.let(LocaleList::forLanguageTags) ?: LocaleList.getEmptyLocaleList()
        }
    }
}
