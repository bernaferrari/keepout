package com.bernaferrari.bravedns.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.putJsonObject

class JsonHelperTest {
    @Test
    fun jsonNullAndNonPrimitiveValuesAreSafe() {
        val obj =
            buildJsonObject {
                put("nullValue", JsonNull)
                putJsonObject("objectValue") { put("nested", 1) }
                putJsonArray("arrayValue") {}
            }

        assertNull(JsonHelper.getString(obj, "missing"))
        assertNull(JsonHelper.getString(obj, "nullValue"))
        assertNull(JsonHelper.getString(obj, "objectValue"))
        assertNull(JsonHelper.getString(obj, "arrayValue"))

        assertEquals(7, JsonHelper.getInt(obj, "nullValue", 7))
        assertEquals(7L, JsonHelper.getLong(obj, "nullValue", 7L))
        assertEquals(true, JsonHelper.getBoolean(obj, "nullValue", true))
        assertEquals(7, JsonHelper.getInt(obj, "objectValue", 7))
        assertEquals(7L, JsonHelper.getLong(obj, "arrayValue", 7L))
        assertEquals(true, JsonHelper.getBoolean(obj, "objectValue", true))
        assertNull(JsonHelper.getObject(obj, "nullValue"))
        assertNull(JsonHelper.getObject(obj, "missing"))
    }

    @Test
    fun primitiveAndObjectValuesStillParse() {
        val obj =
            buildJsonObject {
                put("string", "value")
                put("int", 42)
                put("long", 42L)
                put("boolean", true)
                putJsonObject("object") { put("nested", "ok") }
            }

        assertEquals("value", JsonHelper.getString(obj, "string"))
        assertEquals(42, JsonHelper.getInt(obj, "int"))
        assertEquals(42L, JsonHelper.getLong(obj, "long"))
        assertEquals(true, JsonHelper.getBoolean(obj, "boolean"))
        assertEquals("ok", JsonHelper.getObject(obj, "object")?.get("nested")?.jsonPrimitive?.content)
    }
}
