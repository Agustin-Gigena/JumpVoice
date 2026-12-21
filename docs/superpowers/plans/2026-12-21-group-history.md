# Historial local de grupos Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let riders return to any group they created or joined before, without scanning or pasting its invite again.

**Architecture:** Store a JSON list of saved groups in the existing Preferences DataStore, encrypting every invite code with `GroupCipher`. Keep the existing current-group keys for session compatibility, add history operations to `SettingsStore`, expose the list and actions through `JumpVoiceViewModel`, and render it on Home with the group name as the primary visual element.

**Tech Stack:** Kotlin, Jetpack Compose Material 3, Preferences DataStore, `org.json`, `GroupCipher` (Android Keystore AES-GCM), JUnit 4, Robolectric, kotlinx-coroutines-test.

## Global Constraints

- Android minSdk 29, targetSdk 35, versionCode 3 / versionName 1.1.1 (do not bump for this feature unless requested).
- No new Gradle dependencies.
- Spec: `docs/superpowers/specs/2026-12-21-group-history-design.md`.
- Invite codes must never be stored or logged in plaintext.
- Group name is the primary element in the history list; group ID is secondary and muted.
- User-facing strings must be added in English and Spanish.
- Specs and plans remain in Spanish.

---

### Task 1: Persistencia y lógica del historial

**Files:**
- Create: `android/app/src/main/java/com/agustingigena/jumpvoice/data/GroupHistoryCodec.kt`
- Modify: `android/app/src/main/java/com/agustingigena/jumpvoice/data/GroupProvider.kt` (extend `SavedGroup` with `lastUsedAt`)
- Modify: `android/app/src/main/java/com/agustingigena/jumpvoice/data/SettingsStore.kt` (store/decode history, select/remove, preserve history when leaving)
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/data/GroupHistoryCodecTest.kt`

**Interfaces:**
- Consumes: `SavedGroup(groupId: String, inviteCode: String, groupName: String? = null, lastUsedAt: Long = 0L)` and `GroupCipher`.
- Produces:
  - `GroupHistoryCodec.encode(groups: List<SavedGroup>, encrypt: (String) -> String): String`
  - `GroupHistoryCodec.decode(raw: String?, decrypt: (String) -> String?): List<SavedGroup>`
  - `GroupHistoryCodec.upsert(entries: List<SavedGroup>, group: SavedGroup): List<SavedGroup>`
  - `GroupHistoryCodec.withCurrent(entries: List<SavedGroup>, current: SavedGroup?): List<SavedGroup>`
  - `SettingsStore.selectGroup(groupId: String): SavedGroup?`
  - `SettingsStore.removeGroup(groupId: String)`

- [ ] **Step 1: Write the failing codec test**

```kotlin
package com.agustingigena.jumpvoice.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class GroupHistoryCodecTest {
    private val encrypt = { value: String -> "enc:$value" }
    private val decrypt = { value: String? ->
        value?.takeIf { it.startsWith("enc:") }?.removePrefix("enc:")
    }

    @Test
    fun roundTripEncryptsInviteCodesAndSortsNewestFirst() {
        val raw = GroupHistoryCodec.encode(
            listOf(
                SavedGroup("g1", "jv1.aaa", "Ruta Norte", 10L),
                SavedGroup("g2", "jv1.bbb", "Equipo Sur", 30L),
            ),
            encrypt,
        )
        assertTrue(raw.contains("enc:jv1.aaa"))
        assertTrue(!raw.contains("jv1.aaa"))
        assertEquals(listOf("g2", "g1"), GroupHistoryCodec.decode(raw, decrypt).map { it.groupId })
    }

    @Test
    fun upsertReplacesSameGroupAndKeepsExistingName() {
        val existing = listOf(SavedGroup("g1", "jv1.old", "Ruta Norte", 10L))
        val updated = GroupHistoryCodec.upsert(existing, SavedGroup("g1", "jv1.new", null, 20L))
        assertEquals(1, updated.size)
        assertEquals("Ruta Norte", updated.single().groupName)
        assertEquals(20L, updated.single().lastUsedAt)
    }

    @Test
    fun withCurrentSeedsLegacyGroupPreservingItsTimestamp() {
        val current = SavedGroup("g1", "jv1.current", "Ruta Norte")
        assertEquals(listOf(current), GroupHistoryCodec.withCurrent(emptyList(), current))
        val existing = listOf(SavedGroup("g1", "jv1.current", "Ruta Norte", 42L))
        assertEquals(42L, GroupHistoryCodec.withCurrent(existing, current).single().lastUsedAt)
    }

    @Test
    fun decodeIgnoresCorruptJsonAndUndecryptableEntries() {
        val valid = JSONObject()
            .put("groupId", "g1")
            .put("inviteCodeEncrypted", "enc:jv1.good")
            .put("groupName", "Ruta Norte")
            .put("lastUsedAt", 5L)
        val invalid = JSONObject()
            .put("groupId", "g2")
            .put("inviteCodeEncrypted", "not-encrypted")
            .put("lastUsedAt", 1L)
        val raw = JSONArray().put(invalid).put(valid).toString()
        val decoded = GroupHistoryCodec.decode(raw) { encrypted ->
            decrypt(encrypted)
        }
        assertEquals(listOf("g1"), decoded.map { it.groupId })
        assertEquals(emptyList<SavedGroup>(), GroupHistoryCodec.decode("{not-json", decrypt))
    }
}
```

- [ ] **Step 2: Run the test and verify it fails because `GroupHistoryCodec` doesn't exist**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.data.GroupHistoryCodecTest' --no-daemon --console=plain`

Expected: compilation failure referencing missing `GroupHistoryCodec`.

- [ ] **Step 3: Implement `SavedGroup` and `GroupHistoryCodec`**

In `GroupProvider.kt`:

```kotlin
data class SavedGroup(
    val groupId: String,
    val inviteCode: String,
    val groupName: String? = null,
    val lastUsedAt: Long = 0L,
)
```

Create `GroupHistoryCodec.kt`:

```kotlin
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
```

- [ ] **Step 4: Integrate history into `SettingsStore`**

Add `lastUsedAt` support to `StoredSettings`:

```kotlin
val groupHistory: List<SavedGroup> = emptyList(),
```

In the `settings` flow decoder, build the current group and resolve history:

```kotlin
val currentGroup = if (groupId != null && inviteCode != null) {
    SavedGroup(groupId, inviteCode, groupName)
} else {
    null
}
val storedHistory = GroupHistoryCodec.decode(preferences[Keys.GROUP_HISTORY], cipher::decrypt)
val history = GroupHistoryCodec.withCurrent(storedHistory, currentGroup)
```

Return `groupHistory = history` in `StoredSettings`.

Inject `private val now: () -> Long = System::currentTimeMillis` into `SettingsStore` and update `saveGroup` so it seeds the previous current group, encrypts the new invite, stores the current keys, and upserts the history entry with `now()`. `clearGroup()` must only remove `INVITE`, `GROUP_ID`, and `GROUP_NAME`, leaving `GROUP_HISTORY` untouched. Add `selectGroup(groupId)` and `removeGroup(groupId)` as specified in the spec: selecting copies the history invite to current keys and updates `lastUsedAt`; removing deletes the entry and also clears current keys when it matches the current group. Add `val GROUP_HISTORY = stringPreferencesKey("group_history")` to `Keys`.

- [ ] **Step 5: Run codec tests and compile**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.data.GroupHistoryCodecTest' --no-daemon --console=plain`

Expected: `BUILD SUCCESSFUL` and all four tests pass.

---

### Task 2: Estado y acciones del ViewModel

**Files:**
- Modify: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceViewModel.kt`
- Modify: `android/app/src/main/res/values/strings.xml`
- Modify: `android/app/src/main/res/values-es/strings.xml`
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/ui/JumpVoiceViewModelTest.kt` (add history state/active-session tests only if they can use the existing Robolectric container without changing production APIs)

**Interfaces:**
- Consumes: `SettingsStore.groupHistory`, `SettingsStore.selectGroup`, `SettingsStore.removeGroup`, `SessionPhase.ACTIVE`.
- Produces:
  - `AppState.groupHistory: List<SavedGroup>`
  - `JumpVoiceViewModel.selectHistoryGroup(groupId: String)`
  - `JumpVoiceViewModel.removeHistoryGroup(groupId: String)`

- [ ] **Step 1: Add history state**

Add `val groupHistory: List<SavedGroup> = emptyList()` to `AppState`, import `SavedGroup`, and copy `stored.groupHistory` in the settings collection.

- [ ] **Step 2: Add actions with active-session guard**

Implement:

```kotlin
fun selectHistoryGroup(groupId: String) {
    if (_state.value.session.phase == SessionPhase.ACTIVE) {
        _state.update { it.copy(error = getApplication<Application>().getString(R.string.group_history_blocked)) }
        return
    }
    viewModelScope.launch {
        _state.update { it.copy(error = null, notice = null) }
        val selected = store.selectGroup(groupId)
        if (selected == null) {
            _state.update { it.copy(error = getApplication<Application>().getString(R.string.group_history_error)) }
            return@launch
        }
        val name = selected.groupName?.takeIf { it.isNotBlank() }
            ?: getApplication<Application>().getString(R.string.default_group_name)
        _state.update {
            it.copy(
                groupId = selected.groupId,
                inviteCode = selected.inviteCode,
                groupName = name,
                notice = getApplication<Application>().getString(R.string.group_entered, name),
            )
        }
    }
}

fun removeHistoryGroup(groupId: String) {
    if (_state.value.session.phase == SessionPhase.ACTIVE && groupId == _state.value.groupId) {
        _state.update { it.copy(error = getApplication<Application>().getString(R.string.group_history_blocked)) }
        return
    }
    viewModelScope.launch {
        _state.update { it.copy(error = null, notice = null) }
        store.removeGroup(groupId)
    }
}
```

- [ ] **Step 3: Add strings in both languages**

Add to `values/strings.xml`:

```xml
<string name="group_history_title">Group history</string>
<string name="group_history_current">Current</string>
<string name="group_history_switch">Switch</string>
<string name="group_history_remove">Remove</string>
<string name="group_history_remove_title">Remove group from history?</string>
<string name="group_history_remove_body">The group \\"%1$s\\" will no longer appear in your history.</string>
<string name="group_history_remove_current_body">The group \\"%1$s\\" is your current group. Removing it will also leave it.</string>
<string name="group_history_blocked">Stop the voice session before changing the current group.</string>
<string name="group_history_error">Could not open that group. Try again.</string>
```

Add the Spanish equivalents in `values-es/strings.xml`:

```xml
<string name="group_history_title">Historial de grupos</string>
<string name="group_history_current">Actual</string>
<string name="group_history_switch">Cambiar</string>
<string name="group_history_remove">Quitar</string>
<string name="group_history_remove_title">¿Quitar grupo del historial?</string>
<string name="group_history_remove_body">El grupo \\"%1$s\\" dejará de aparecer en tu historial.</string>
<string name="group_history_remove_current_body">El grupo \\"%1$s\\" es tu grupo actual. Si lo quitás, también saldrás de él.</string>
<string name="group_history_blocked">Detené la sesión de voz antes de cambiar el grupo actual.</string>
<string name="group_history_error">No se pudo abrir ese grupo. Probá de nuevo.</string>
```

- [ ] **Step 4: Compile**

Run: `cd android && ./gradlew :app:compileDebugKotlin --no-daemon --console=plain`

Expected: compilation succeeds.

---

### Task 3: Historial en Inicio

**Files:**
- Modify: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceApp.kt`

**Interfaces:**
- Consumes: `AppState.groupHistory`, `AppState.groupId`, `JumpVoiceViewModel.selectHistoryGroup`, `JumpVoiceViewModel.removeHistoryGroup`, `R.string.group_history_*`.
- Produces: visible history list and remove confirmation dialog on Home.

- [ ] **Step 1: Render the history section**

In `HomeScreen`, after the current-group card/empty-state card and before the `state.notice` block, add the history card whenever `state.groupHistory` is not empty. Each row must render `group.groupName` (fallback `defaultGroupName`) as the prominent title and `group.groupId` as a small muted monospaced secondary line. Mark the entry whose `group.groupId == state.groupId` with `R.string.group_history_current`. For non-current rows show a `TextButton` calling `viewModel.selectHistoryGroup(group.groupId)`; for all rows show `TextButton` calling a remove-confirmation state. Disable switching and removing the current entry while `state.session.phase == SessionPhase.ACTIVE`, and show `group_history_blocked` as a small note in that case.

- [ ] **Step 2: Add remove confirmation**

Add `var pendingRemoveGroupId by rememberSaveable { mutableStateOf<String?>(null) }` in `HomeScreen`. When non-null, show an `AlertDialog` with the group name resolved from `state.groupHistory`, using `group_history_remove_current_body` when it is the current group and `group_history_remove_body` otherwise. On confirm call `viewModel.removeHistoryGroup(id)` and clear the state; on dismiss clear it.

- [ ] **Step 3: Compile and run debug build**

Run: `cd android && ./gradlew :app:assembleDebug --no-daemon --max-workers=2 --console=plain`

Expected: `BUILD SUCCESSFUL`.

---

### Task 4: Guías, verificación y limpieza

**Files:**
- Modify: `docs/en/user-guide.md`
- Modify: `docs/es/user-guide.md`

- [ ] **Step 1: Document the history in both guides**

Add a short paragraph/section explaining that Home keeps a local encrypted history of created/joined groups, that “Switch”/“Cambiar” returns to a group, that “Remove”/“Quitar” deletes it, and that “Leave group”/“Salir del grupo” keeps it in history.

- [ ] **Step 2: Run focused tests and build**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.data.GroupHistoryCodecTest' --no-daemon --console=plain`

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.ui.JumpVoiceViewModelTest' --no-daemon --console=plain`

Run: `cd android && ./gradlew :app:assembleDebug --no-daemon --max-workers=2 --console=plain`

Expected: all pass.

- [ ] **Step 3: Manual emulator check**

Install `android/app/build/outputs/apk/debug/app-debug.apk` on the emulator, create two groups, verify both appear in “Group history” with group name prominent and ID secondary, switch to the first, leave the group, verify it remains in history, remove an entry with confirmation, and verify the active-session block shows its notice. Capture any UI defects and fix them before finishing.
