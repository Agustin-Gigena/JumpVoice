package com.agustingigena.jumpvoice.data

import java.util.Base64

object GroupInviteCodec {
    private const val SEPARATOR = "~"
    private const val MAX_NAME_LENGTH = 64

    fun encode(inviteCode: String, groupName: String): String {
        val name = groupName.trim().take(MAX_NAME_LENGTH)
        if (name.isEmpty()) return inviteCode
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(name.toByteArray(Charsets.UTF_8))
        return "$inviteCode$SEPARATOR$encoded"
    }

    fun decode(code: String): Pair<String, String?> {
        val trimmed = code.trim()
        val index = trimmed.lastIndexOf(SEPARATOR)
        if (index <= 0) return trimmed to null
        val core = trimmed.substring(0, index)
        val encoded = trimmed.substring(index + 1)
        val name = runCatching {
            String(Base64.getUrlDecoder().decode(encoded), Charsets.UTF_8)
                .trim()
                .take(MAX_NAME_LENGTH)
        }.getOrNull()?.takeIf { it.isNotEmpty() }
        return core to name
    }
}
