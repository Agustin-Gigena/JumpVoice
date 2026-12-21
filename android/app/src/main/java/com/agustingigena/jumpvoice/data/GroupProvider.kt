package com.agustingigena.jumpvoice.data

import com.agustingigena.jumpvoice.core.InviteInfo

data class SavedGroup(
    val groupId: String,
    val inviteCode: String,
    val groupName: String? = null,
    val lastUsedAt: Long = 0L,
)

interface GroupProvider {
    suspend fun currentGroup(): SavedGroup?
    suspend fun createGroup(): SavedGroup
}

class DefaultGroupProvider(
    private val readCurrent: suspend () -> SavedGroup?,
    private val saveGroup: suspend (SavedGroup) -> Unit,
    private val generateInvite: () -> InviteInfo,
) : GroupProvider {
    override suspend fun currentGroup(): SavedGroup? = readCurrent()

    override suspend fun createGroup(): SavedGroup {
        val info = generateInvite()
        val group = SavedGroup(groupId = info.groupId, inviteCode = info.code)
        saveGroup(group)
        return group
    }
}
