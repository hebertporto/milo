package io.github.hebertporto.milo

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import android.util.Log
import io.github.hebertporto.milo.faces.Role
import io.github.hebertporto.milo.faces.Person
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Who lives in the house. Kept in a file in the app's private folder: other apps cannot read it, Android backup does not take it
 * and uninstalling erases it. Keeps name, role and face signatures, never photos.
 */
class Family(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "family.json"))
    private val state = MutableStateFlow(read())
    val people: StateFlow<List<Person>> = state

    /** Adds the person, or replaces the one with the same id. */
    fun store(p: Person) {
        val current = state.value
        persist(if (current.any { it.id == p.id }) current.map { if (it.id == p.id) p else it } else current + p)
    }

    fun erase(id: String) = persist(state.value.filter { it.id != id })

    private fun persist(list: List<Person>) {
        val json = JSONArray()
        for (p in list) json.put(
            JSONObject().put("id", p.id).put("name", p.name).put("role", p.role.name)
                .put("signatures", JSONArray().also { a -> p.signatures.forEach { a.put(toText(it)) } }),
        )
        val output = file.startWrite()
        try {
            output.write(JSONObject().put("model", MODEL).put("people", json).toString().toByteArray())
            file.finishWrite(output)
        } catch (e: IOException) {
            file.failWrite(output)
            throw e
        }
        state.value = list
    }

    private fun read(): List<Person> {
        if (!file.baseFile.exists()) return emptyList()
        return try {
            val root = JSONObject(file.readFully().decodeToString())
            // Signatures from another model cannot be compared: people stay, but need to redo their face.
            val serve = root.getString("model") == MODEL
            val json = root.getJSONArray("people")
            List(json.length()) { i ->
                val o = json.getJSONObject(i); val a = o.getJSONArray("signatures")
                Person(o.getString("id"), o.getString("name"), Role.valueOf(o.getString("role")), if (serve) List(a.length()) { fromText(a.getString(it)) } else emptyList())
            }
        } catch (e: Exception) {
            // Sets the damaged file aside instead of writing over it.
            Log.e("MiloFaces", "could not read the family", e)
            file.baseFile.renameTo(File(file.baseFile.path + ".broken"))
            emptyList()
        }
    }

    private fun toText(v: FloatArray): String {
        val b = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { b.putFloat(it) }
        return Base64.encodeToString(b.array(), Base64.NO_WRAP)
    }

    private fun fromText(s: String): FloatArray {
        val b = ByteBuffer.wrap(Base64.decode(s, Base64.NO_WRAP)).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(b.remaining() / 4) { b.float }
    }

    private companion object { const val MODEL = "sface_2021dec" }
}
