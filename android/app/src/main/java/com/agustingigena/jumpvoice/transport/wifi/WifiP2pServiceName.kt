package com.agustingigena.jumpvoice.transport.wifi

internal object WifiP2pServiceName {
    private const val PREFIX = "jv"
    private const val MAX_INSTANCE_BYTES = 30
    private const val TAG_CHARS = 16
    private const val NODE_PREFIX_CHARS = 8

    fun encode(record: Map<String, String>): String? {
        val tag = record["tag"]?.lowercase()?.takeIf(::isHex)?.take(TAG_CHARS) ?: return null
        if (tag.length != TAG_CHARS) return null
        val node = record["node"]?.lowercase()?.takeIf(::isHex)?.takeLast(NODE_PREFIX_CHARS)
            ?: return null
        if (node.length != NODE_PREFIX_CHARS) return null
        val go = if (record["go"] == "1") "1" else "0"
        val value = "${PREFIX}_${tag}_${node}_${go}"
        return value.takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_INSTANCE_BYTES }
    }

    fun decode(instanceName: String): Map<String, String>? {
        val parts = instanceName.split('_')
        if (parts.size != 4 || parts[0] != PREFIX) return null
        val tag = parts[1]
        val node = parts[2]
        val go = parts[3]
        if (tag.length != TAG_CHARS || !isHex(tag)) return null
        if (node.length != NODE_PREFIX_CHARS || !isHex(node)) return null
        if (go != "0" && go != "1") return null
        return mapOf(
            "tag" to tag,
            "node" to node,
            "go" to go,
        )
    }

    private fun isHex(value: String): Boolean =
        value.all { it in '0'..'9' || it in 'a'..'f' }
}
