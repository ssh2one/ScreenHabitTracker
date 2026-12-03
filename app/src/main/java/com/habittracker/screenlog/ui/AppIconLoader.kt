package com.habittracker.screenlog.ui

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import com.habittracker.screenlog.R
import java.util.concurrent.ConcurrentHashMap

object AppIconLoader {

    private val cache = ConcurrentHashMap<String, Drawable>()

    fun getIcon(context: Context, packageName: String): Drawable? {
        cache[packageName]?.let { return it }
        val loaded = try {
            context.packageManager.getApplicationIcon(packageName)
        } catch (e: Exception) {
            ContextCompat.getDrawable(context, R.drawable.ic_app_fallback)
        }
        if (loaded != null) {
            cache[packageName] = loaded
        }
        return loaded
    }
}
