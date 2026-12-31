package br.casa.robo

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import android.util.Log
import br.casa.robo.rostos.Papel
import br.casa.robo.rostos.Pessoa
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
class Familia(contexto: Context) {
    private val arquivo = AtomicFile(File(contexto.filesDir, "familia.json"))
    private val estado = MutableStateFlow(ler())
    val pessoas: StateFlow<List<Pessoa>> = estado

    /** Adds the person, or replaces the one with the same id. */
    fun guardar(p: Pessoa) {
        val atual = estado.value
        gravar(if (atual.any { it.id == p.id }) atual.map { if (it.id == p.id) p else it } else atual + p)
    }

    fun apagar(id: String) = gravar(estado.value.filter { it.id != id })

    private fun gravar(lista: List<Pessoa>) {
        val json = JSONArray()
        for (p in lista) json.put(
            JSONObject().put("id", p.id).put("nome", p.nome).put("papel", p.papel.name)
                .put("assinaturas", JSONArray().also { a -> p.assinaturas.forEach { a.put(paraTexto(it)) } }),
        )
        val saida = arquivo.startWrite()
        try {
            saida.write(JSONObject().put("modelo", MODELO).put("pessoas", json).toString().toByteArray())
            arquivo.finishWrite(saida)
        } catch (e: IOException) {
            arquivo.failWrite(saida)
            throw e
        }
        estado.value = lista
    }

    private fun ler(): List<Pessoa> {
        if (!arquivo.baseFile.exists()) return emptyList()
        return try {
            val raiz = JSONObject(arquivo.readFully().decodeToString())
            // Signatures from another model cannot be compared: people stay, but need to redo their face.
            val serve = raiz.getString("modelo") == MODELO
            val json = raiz.getJSONArray("pessoas")
            List(json.length()) { i ->
                val o = json.getJSONObject(i); val a = o.getJSONArray("assinaturas")
                Pessoa(o.getString("id"), o.getString("nome"), Papel.valueOf(o.getString("papel")), if (serve) List(a.length()) { deTexto(a.getString(it)) } else emptyList())
            }
        } catch (e: Exception) {
            // Sets the damaged file aside instead of writing over it.
            Log.e("RoboRostos", "não deu para ler a família", e)
            arquivo.baseFile.renameTo(File(arquivo.baseFile.path + ".estragado"))
            emptyList()
        }
    }

    private fun paraTexto(v: FloatArray): String {
        val b = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { b.putFloat(it) }
        return Base64.encodeToString(b.array(), Base64.NO_WRAP)
    }

    private fun deTexto(s: String): FloatArray {
        val b = ByteBuffer.wrap(Base64.decode(s, Base64.NO_WRAP)).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(b.remaining() / 4) { b.float }
    }

    private companion object { const val MODELO = "sface_2021dec" }
}
