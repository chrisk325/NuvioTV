package com.nuvio.tv.ui.components

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.nuvio.tv.R
import com.nuvio.tv.data.remote.supabase.AvatarCatalogItem

/** The profile pictures that ship with the app, so choosing one needs no account or connection. */
object AvatarPresets {
    const val CATEGORY = "presets"
    private const val ID_PREFIX = "preset_"

    private class Preset(
        val id: String,
        @param:StringRes val name: Int,
        @param:DrawableRes val image: Int,
        val color: String
    )

    private val presets = listOf(
        Preset("star", R.string.avatar_preset_star, R.drawable.avatar_star, "#FF9A46"),
        Preset("bolt", R.string.avatar_preset_bolt, R.drawable.avatar_bolt, "#5A44EA"),
        Preset("moon", R.string.avatar_preset_moon, R.drawable.avatar_moon, "#33477A"),
        Preset("flame", R.string.avatar_preset_flame, R.drawable.avatar_flame, "#EE4F58"),
        Preset("leaf", R.string.avatar_preset_leaf, R.drawable.avatar_leaf, "#3FB777"),
        Preset("heart", R.string.avatar_preset_heart, R.drawable.avatar_heart, "#F05C88"),
        Preset("note", R.string.avatar_preset_note, R.drawable.avatar_note, "#9A4AE4"),
        Preset("controller", R.string.avatar_preset_controller, R.drawable.avatar_controller, "#2F8DEA"),
        Preset("popcorn", R.string.avatar_preset_popcorn, R.drawable.avatar_popcorn, "#D13A48"),
        Preset("rocket", R.string.avatar_preset_rocket, R.drawable.avatar_rocket, "#2E9BA6"),
        Preset("clapper", R.string.avatar_preset_clapper, R.drawable.avatar_clapper, "#5B6679"),
        Preset("planet", R.string.avatar_preset_planet, R.drawable.avatar_planet, "#B274E5")
    )

    fun isPreset(avatarId: String?): Boolean = avatarId?.startsWith(ID_PREFIX) == true

    fun imageUrl(context: Context, avatarId: String): String? {
        if (!isPreset(avatarId)) return null
        return presets.firstOrNull { ID_PREFIX + it.id == avatarId }?.let { imageUrl(context, it) }
    }

    fun catalog(context: Context): List<AvatarCatalogItem> = presets.mapIndexed { index, preset ->
        AvatarCatalogItem(
            id = ID_PREFIX + preset.id,
            displayName = context.getString(preset.name),
            imageUrl = imageUrl(context, preset),
            category = CATEGORY,
            sortOrder = index,
            bgColor = preset.color
        )
    }

    private fun imageUrl(context: Context, preset: Preset) =
        "android.resource://${context.packageName}/${preset.image}"
}
