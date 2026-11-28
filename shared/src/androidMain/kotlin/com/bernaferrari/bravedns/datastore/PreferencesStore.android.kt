/*
 * Copyright 2026 RethinkDNS and its authors
 */
package com.bernaferrari.bravedns.datastore

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

actual fun createPreferencesStore(platformContext: Any?): PreferencesStore {
    val ctx = platformContext as? Context
        ?: error("Android PreferencesStore requires android.content.Context")
    return AndroidPreferencesStore(ctx.applicationContext)
}

class AndroidPreferencesStore(
    context: Context,
    produceFile: () -> File = { context.preferencesDataStoreFile(PreferencesKeys.DATASTORE_NAME) },
    migrations: List<DataMigration<Preferences>> = listOf(
        SharedPreferencesMigration(context, PreferencesKeys.LEGACY_PREFS_NAME),
    ),
) : PreferencesStore {
    constructor(context: Context) : this(
        context,
        produceFile = { context.preferencesDataStoreFile(PreferencesKeys.DATASTORE_NAME) },
        migrations = listOf(SharedPreferencesMigration(context, PreferencesKeys.LEGACY_PREFS_NAME)),
    )

    private val dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val dataStore: DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            migrations = migrations,
            scope = dataStoreScope,
            produceFile = produceFile,
        )

    private sealed interface WriteCommand {
        class Set(val key: String, val apply: (MutablePreferences) -> Unit) : WriteCommand
        class Restore(val values: Map<String, Any>, val restoreSeq: Long, val done: CompletableDeferred<Unit>) : WriteCommand
        class Flush(val done: CompletableDeferred<Unit>) : WriteCommand
    }

    private val writeQueue = Channel<WriteCommand>(Channel.UNLIMITED)
    private val cache = ConcurrentHashMap<String, Any>()
    private val cacheLock = Any()
    private var writeSeq = 0L
    private val keySeq = HashMap<String, Long>()
    private val loaded = CompletableDeferred<Unit>()
    private val _preferenceKeyChanges = MutableSharedFlow<String>(extraBufferCapacity = 64)
    override val preferenceKeyChanges: SharedFlow<String> = _preferenceKeyChanges.asSharedFlow()

    // Read the store in the background: the process can keep starting while the file (and, once,
    // the legacy SharedPreferences migration) is read. Only a caller that needs a value before the
    // load completes waits, and it waits for the real value, never a default. All later writes are
    // serialized behind that load on one FIFO consumer, independent of DataStore's own scope.
    init {
        writeScope.launch {
            loadInitial()
            for (command in writeQueue) {
                process(command)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Preference startup must still complete if storage initialization fails.
    private suspend fun loadInitial() {
        try {
            dataStore.data.first().asMap().forEach { (key, value) ->
                cache.putIfAbsent(key.name, value)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Unable to load preferences", error)
        } finally {
            loaded.complete(Unit)
        }
    }

    private suspend fun process(command: WriteCommand) {
        when (command) {
            is WriteCommand.Set -> processSet(command)
            is WriteCommand.Restore -> processRestore(command)
            is WriteCommand.Flush -> command.done.complete(Unit)
        }
    }

    @Suppress("TooGenericExceptionCaught") // One failed write must not kill the FIFO consumer; cancellation propagates.
    private suspend fun processSet(command: WriteCommand.Set) {
        try {
            dataStore.edit { command.apply(it) }
            _preferenceKeyChanges.emit(command.key)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Unable to write preference ${command.key}", error)
        }
    }

    @Suppress("TooGenericExceptionCaught") // Restore completion must be signalled without killing later writes.
    private suspend fun processRestore(command: WriteCommand.Restore) {
        try {
            dataStore.edit { preferences ->
                preferences.clear()
                command.values.forEach { (key, value) -> writeRestoredValue(preferences, key, value) }
            }
            val (removedKeys, updatedKeys) = updateCacheAfterRestore(command)
            (removedKeys + updatedKeys).toSet().forEach { _preferenceKeyChanges.emit(it) }
            command.done.complete(Unit)
        } catch (error: CancellationException) {
            command.done.completeExceptionally(error)
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Unable to restore preferences", error)
            command.done.completeExceptionally(error)
        }
    }


    private fun writeRestoredValue(preferences: MutablePreferences, key: String, value: Any) {
        when (value) {
            is Boolean -> preferences[booleanPreferencesKey(key)] = value
            is Int -> preferences[intPreferencesKey(key)] = value
            is Long -> preferences[longPreferencesKey(key)] = value
            is String -> preferences[stringPreferencesKey(key)] = value
        }
    }

    private fun updateCacheAfterRestore(command: WriteCommand.Restore): Pair<List<String>, List<String>> =
        synchronized(cacheLock) {
            val removed = cache.keys.filter { key ->
                (keySeq[key] ?: 0L) <= command.restoreSeq && key !in command.values
            }
            removed.forEach { key ->
                cache.remove(key)
                keySeq.remove(key)
            }
            val updated = mutableListOf<String>()
            command.values.forEach { (key, value) ->
                if ((keySeq[key] ?: 0L) <= command.restoreSeq) {
                    cache[key] = value
                    keySeq[key] = command.restoreSeq
                    updated += key
                }
            }
            removed to updated
        }

    /** Suspends until the stored preferences are in memory. */
    suspend fun awaitLoaded() = loaded.await()

    private fun ensureLoaded() {
        if (!loaded.isCompleted) runBlocking { loaded.await() }
    }

    override fun boolean(key: String, default: Boolean) = BooleanProperty(key, default)
    override fun int(key: String, default: Int) = IntProperty(key, default)
    override fun long(key: String, default: Long) = LongProperty(key, default)
    override fun string(key: String, default: String) = StringProperty(key, default)
    override fun snapshot(): Map<String, Any?> {
        ensureLoaded()
        return cache.toMap()
    }

    override fun restore(snapshot: Map<String, Any?>) {
        snapshot.forEach { (key, value) ->
            when (value) {
                is Boolean -> setBoolean(key, value)
                is Int -> setInt(key, value)
                is Long -> setLong(key, value)
                is String -> setString(key, value)
            }
        }
    }

    override suspend fun restoreAndAwait(snapshot: Map<String, Any?>) {
        loaded.await()
        val values = snapshot.mapNotNull { (key, value) ->
            when (value) {
                is Boolean -> key to value
                is Int -> key to value
                is Long -> key to value
                is String -> key to value
                else -> null
            }
        }.toMap()
        val done = CompletableDeferred<Unit>()
        synchronized(cacheLock) {
            val restoreSeq = ++writeSeq
            writeQueue.trySend(WriteCommand.Restore(values, restoreSeq, done))
        }
        done.await()
    }

    suspend fun flush() {
        val done = CompletableDeferred<Unit>()
        writeQueue.send(WriteCommand.Flush(done))
        done.await()
    }

    suspend fun close() {
        writeScope.coroutineContext.job.cancelAndJoin()
        dataStoreScope.coroutineContext.job.cancelAndJoin()
    }

    private fun setBoolean(key: String, value: Boolean) {
        ensureLoaded()
        synchronized(cacheLock) {
            val seq = ++writeSeq
            keySeq[key] = seq
            cache[key] = value
            writeQueue.trySend(WriteCommand.Set(key) { preferences ->
                preferences[booleanPreferencesKey(key)] = value
            })
        }
    }

    private fun setInt(key: String, value: Int) {
        ensureLoaded()
        synchronized(cacheLock) {
            val seq = ++writeSeq
            keySeq[key] = seq
            cache[key] = value
            writeQueue.trySend(WriteCommand.Set(key) { preferences ->
                preferences[intPreferencesKey(key)] = value
            })
        }
    }

    private fun setLong(key: String, value: Long) {
        ensureLoaded()
        synchronized(cacheLock) {
            val seq = ++writeSeq
            keySeq[key] = seq
            cache[key] = value
            writeQueue.trySend(WriteCommand.Set(key) { preferences ->
                preferences[longPreferencesKey(key)] = value
            })
        }
    }

    private fun setString(key: String, value: String) {
        ensureLoaded()
        synchronized(cacheLock) {
            val seq = ++writeSeq
            keySeq[key] = seq
            cache[key] = value
            writeQueue.trySend(WriteCommand.Set(key) { preferences ->
                preferences[stringPreferencesKey(key)] = value
            })
        }
    }

    private fun read(key: String): Any? {
        ensureLoaded()
        return cache[key]
    }

    inner class BooleanProperty(private val key: String, private val default: Boolean) :
        ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Boolean =
            (read(key) as? Boolean) ?: default

        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) =
            setBoolean(key, value)
    }

    inner class IntProperty(private val key: String, private val default: Int) :
        ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Int =
            (read(key) as? Int) ?: default

        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) =
            setInt(key, value)
    }

    inner class LongProperty(private val key: String, private val default: Long) :
        ReadWriteProperty<Any?, Long> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Long =
            (read(key) as? Long) ?: default

        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Long) =
            setLong(key, value)
    }

    inner class StringProperty(private val key: String, private val default: String) :
        ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): String =
            (read(key) as? String) ?: default

        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) =
            setString(key, value)
    }

    private companion object {
        const val TAG = "AndroidPreferencesStore"
    }
}
