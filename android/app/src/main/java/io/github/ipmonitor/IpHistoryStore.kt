package io.github.ipmonitor

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

object HistoryCodec {
    fun decode(text: String): List<IpHistoryEntry> {
        val array = JSONArray(text)
        return (0 until array.length()).map { i ->
            val j = array.getJSONObject(i)
            IpHistoryEntry(j.getLong("timeMillis"), j.getString("oldIp"), j.getString("newIp"),
                j.optString("country").takeUnless { it.isEmpty() || it == "null" },
                j.optString("isp").takeUnless { it.isEmpty() || it == "null" },
                ConnType.valueOf(j.getString("connType")), j.getBoolean("vpnActive"))
        }.takeLast(50)
    }
    fun encode(entries: List<IpHistoryEntry>): String = JSONArray().apply {
        entries.takeLast(50).forEach { e -> put(JSONObject().apply {
            put("timeMillis", e.timeMillis); put("oldIp", e.oldIp); put("newIp", e.newIp)
            put("country", e.country ?: JSONObject.NULL); put("isp", e.isp ?: JSONObject.NULL)
            put("connType", e.connType.name); put("vpnActive", e.vpnActive)
        }) }
    }.toString(2)
}

class IpHistoryStore(private val file: File) {
    @Synchronized
    fun read(): Result<List<IpHistoryEntry>> = runCatching {
        if (!file.exists()) emptyList() else HistoryCodec.decode(file.readText())
    }
    @Synchronized
    fun append(entry: IpHistoryEntry): Result<Unit> = runCatching {
        val entries = read().getOrThrow() + entry
        write(HistoryCodec.encode(entries))
    }
    @Synchronized
    fun clear(): Result<Unit> = runCatching { write("[]") }
    private fun write(text: String) {
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.outputStream().use { stream ->
            stream.write(text.toByteArray(Charsets.UTF_8))
            stream.flush()
            stream.fd.sync()
        }
        check(temp.renameTo(file)) { "無法提交紀錄檔案" }
    }
}
