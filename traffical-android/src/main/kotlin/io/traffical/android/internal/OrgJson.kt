package io.traffical.android.internal

import org.json.JSONArray
import org.json.JSONObject

/** Converts the JSON types that are part of Android. Returns any other value as it is. */
internal fun fromOrgJson(value: Any): Any? =
    when {
        value === JSONObject.NULL -> null
        value is JSONObject -> value.keys().asSequence().associateWith(value::opt)
        value is JSONArray -> List(value.length(), value::opt)
        else -> value
    }
