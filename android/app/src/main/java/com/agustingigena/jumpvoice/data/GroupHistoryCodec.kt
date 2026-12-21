package com.agustingigena.jumpvoice.data

import org.json.JSONArray
import org.json.JSONObject

object GroupHistoryCodec {
    fun encode(groups: List<SavedGroup>, encrypt: (String) -> String): String {
        val array = JSONArray()
        groups.sortedByDescending { it.lastUsedAt }.forEach { group ->
            array.put(
                JSONObject()
                    .put("groupId", group.groupId)
                    .put("inviteCodeEncrypted", encrypt(group.inviteCode))
                    .put("groupName", group.groupName ?: JSONObject.NULL)
                    .put("lastUsedAt", group.lastUsedAt),
            )
        }
        return array.toString()
    }

    fun decode(raw: String?, decrypt: (String) -> String?): List<SavedGroup> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val entry = array.optJSONObject(index) ?: continue
                    val groupId = entry.optString("groupId").trim()
                    val encrypted = entry.optString("inviteCodeEncrypted")
                    if (groupId.isEmpty() || encrypted.isEmpty()) continue
                    val inviteCode = decrypt(encrypted) ?: continue
                    val name = if (entry.isNull("groupName")) {
                        null
                    } else {
                        entry.optString("groupName").trim().takeIf { it.isNotEmpty() }
                    }
                    add(
                        SavedGroup(
                            groupId = groupId,
                            inviteCode = inviteCode,
                            groupName = name,
                            lastUsedAt = entry.optLong("lastUsedAt", 0L),
                        ),
                    )
                }
            }.distinctBy { it.groupId }.sortedByDescending { it.lastUsedAt }
        }.getOrDefault(emptyList())
    }

    fun upsert(entries: List<SavedGroup>, group: SavedGroup): List<SavedGroup> {
        val existing = entries.firstOrNull { it.groupId == group.groupId }
        val merged = group.copy(
            groupName = group.groupName?.takeIf { it.isNotBlank() } ?: existing?.groupName,
            lastUsedAt = if (group.lastUsedAt > 0L) group.lastUsedAt else existing?.lastUsedAt ?: 0L,
        )
        return (entries.filterNot { it.groupId == group.groupId } + merged)
            .sortedByDescending { it.lastUsedAt }
    }

    fun withCurrent(entries: List<SavedGroup>, current: SavedGroup?): List<SavedGroup> {
        if (current == null) return entries
        val index = entries.indexOfFirst { it.groupId == current.groupId }
        if (index == -1) return (entries + current).sortedByDescending { it.lastUsedAt }
        val existing = entries[index]
        val merged = existing.copy(
            inviteCode = current.inviteCode,
            groupName = current.groupName?.takeIf { it.isNotBlank() } ?: existing.groupName,
        )
        return entries.toMutableList().also { it[index] = merged }
            .sortedByDescending { it.lastUsedAt }
    }
}
