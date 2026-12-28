package com.dimapp.android.homeyautomotive.api.models

import androidx.annotation.Keep
import com.google.gson.annotations.SerializedName

/**
 * Data Transfer Object representing the user's profile and settings in Homey Cloud.
 *
 * Public data class.
 * Retrieved from `/manager/users/user/me`.
 */
@Keep
data class UserMeDto(
    @SerializedName("id")
    val id: String?,
    @SerializedName("name")
    val name: String?,
    @SerializedName("properties")
    val properties: UserPropertiesDto?
)

/**
 * Nested properties of the user, containing custom dashboard items like favorites.
 *
 * Public data class.
 *
 * @property favoriteDevices List of Homey device UUIDs starred as favorites.
 * @property favoriteFlows List of Homey flow UUIDs starred as favorites.
 */
@Keep
data class UserPropertiesDto(
    @SerializedName("favoriteDevices")
    val favoriteDevices: List<String>?,
    @SerializedName("favoriteFlows")
    val favoriteFlows: List<String>? = null
)
