package com.agustingigena.jumpvoice.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.session.ParticipantInfo

internal const val PARTICIPANT_COLOR_COUNT = 6
private val participantPalette = listOf(
    Color(0xFF6C4AB6), Color(0xFF00796B), Color(0xFFC2185B),
    Color(0xFF455A64), Color(0xFF5D4037), Color(0xFF2E7D32),
)

internal fun participantInitials(name: String): String {
    val words = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return "?"
    val first = words.first().firstOrNull()?.uppercaseChar() ?: '?'
    val last = if (words.size > 1) words.last().firstOrNull()?.uppercaseChar() else null
    return if (last != null && last != first) "$first$last" else "$first"
}

internal fun participantColorIndex(nodeId: String): Int {
    val hash = nodeId.fold(0) { acc, ch -> (acc * 31 + ch.code) and 0x7fffffff }
    return hash % PARTICIPANT_COLOR_COUNT
}

@Composable
internal fun ParticipantAvatars(
    participants: List<ParticipantInfo>,
    modifier: Modifier = Modifier,
) {
    if (participants.isEmpty()) return
    val speaking = participants.filter { it.isSpeaking }
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            participants.forEach { participant ->
                val label = participant.displayName.ifBlank {
                    if (participant.isLocal) {
                        stringResource(R.string.local_fallback)
                    } else {
                        stringResource(R.string.node_fallback, participant.nodeId.take(4).uppercase())
                    }
                }
                val speakingDescription = if (participant.isSpeaking) {
                    stringResource(R.string.participant_speaking, label)
                } else {
                    label
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.semantics { contentDescription = speakingDescription },
                ) {
                    val color = participantPalette[participantColorIndex(participant.nodeId)]
                    Surface(
                        shape = CircleShape,
                        color = color,
                        border = if (participant.isSpeaking) {
                            BorderStroke(3.dp, MaterialTheme.colorScheme.primary)
                        } else {
                            null
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .then(
                                if (participant.isSpeaking) {
                                    Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        Text(
                            text = participantInitials(label),
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .background(color)
                                .padding(12.dp),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 72.dp),
                    )
                }
            }
        }
        if (speaking.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            val names = speaking.map { participant ->
                participant.displayName.ifBlank {
                    if (participant.isLocal) {
                        stringResource(R.string.local_fallback)
                    } else {
                        stringResource(R.string.node_fallback, participant.nodeId.take(4).uppercase())
                    }
                }
            }
            Text(
                text = stringResource(R.string.speaking_label, names.joinToString(", ")),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
