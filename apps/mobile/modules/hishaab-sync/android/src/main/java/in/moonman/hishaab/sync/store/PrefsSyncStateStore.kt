package `in`.moonman.hishaab.sync.store

import android.content.Context
import `in`.moonman.hishaab.sync.core.SyncState
import `in`.moonman.hishaab.sync.core.SyncStateCodec
import `in`.moonman.hishaab.sync.core.SyncStateStore

/** Status events to JS (R-M022-9). The module sets the listener while JS is listening (SPEC-M023). */
object SyncEvents {
    @Volatile
    var listener: ((SyncState) -> Unit)? = null

    fun emit(state: SyncState) {
        try {
            listener?.invoke(state)
        } catch (e: RuntimeException) {
            // A JS listener problem must never break a sync run.
        }
    }
}

/**
 * [SyncStateStore] in private SharedPreferences (no tokens, no bodies). Ticked senders are kept under their
 * own key and only [setTickedSenders] writes them, so a run that started before you changed them cannot
 * write the old set back when it saves.
 */
class PrefsSyncStateStore(context: Context) : SyncStateStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    override fun load(): SyncState {
        val state = SyncStateCodec.decode(prefs.getString(KEY_STATE, null))
        return state.copy(tickedSenders = prefs.getStringSet(KEY_TICKED, emptySet()).orEmpty().toSet())
    }

    @Synchronized
    override fun save(state: SyncState) {
        val ticked = prefs.getStringSet(KEY_TICKED, emptySet()).orEmpty().toSet()
        val stored = state.copy(tickedSenders = ticked)
        prefs.edit().putString(KEY_STATE, SyncStateCodec.encode(stored.copy(tickedSenders = emptySet()))).commit()
        SyncEvents.emit(stored)
    }

    @Synchronized
    fun setTickedSenders(middleParts: Set<String>) {
        prefs.edit().putStringSet(KEY_TICKED, middleParts.map { it.uppercase() }.toSet()).commit()
    }

    companion object {
        private const val PREFS = "hishaab_sync_state"
        private const val KEY_STATE = "state"
        private const val KEY_TICKED = "ticked_senders"
    }
}
