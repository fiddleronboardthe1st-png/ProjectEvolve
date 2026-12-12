package com.projectevolve.app.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "chat_messages")
data class ChatMessage(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String, // "user", "assistant" (model output) or "system" (app notices)
    val text: String,
    val ts: Long = System.currentTimeMillis()
)

@Entity(tableName = "notes")
data class Note(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val body: String,
    val updated: Long = System.currentTimeMillis()
)

@Entity(tableName = "proposals")
data class Proposal(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val description: String,
    val status: String = "PENDING", // PENDING, APPROVED, REJECTED
    val ts: Long = System.currentTimeMillis()
)

@Dao
interface EvolveDao {
    @Query("SELECT * FROM chat_messages ORDER BY id") fun messages(): Flow<List<ChatMessage>>
    @Insert suspend fun insertMessage(m: ChatMessage)
    @Query("SELECT * FROM chat_messages WHERE role IN ('user','assistant') ORDER BY id DESC LIMIT :n")
    suspend fun recentChat(n: Int): List<ChatMessage>
    @Query("DELETE FROM chat_messages") suspend fun clearChat()

    @Query("SELECT * FROM notes ORDER BY updated DESC") fun notes(): Flow<List<Note>>
    @Upsert suspend fun upsertNote(n: Note)
    @Delete suspend fun deleteNote(n: Note)

    @Query("SELECT * FROM proposals ORDER BY id DESC") fun proposals(): Flow<List<Proposal>>
    @Insert suspend fun insertProposal(p: Proposal)
    @Query("UPDATE proposals SET status = :status WHERE id = :id")
    suspend fun setStatus(id: Long, status: String)
}

@Database(entities = [ChatMessage::class, Note::class, Proposal::class], version = 1, exportSchema = false)
abstract class EvolveDb : RoomDatabase() {
    abstract fun dao(): EvolveDao

    companion object {
        @Volatile private var inst: EvolveDb? = null
        fun get(ctx: Context): EvolveDb = inst ?: synchronized(this) {
            inst ?: Room.databaseBuilder(ctx.applicationContext, EvolveDb::class.java, "evolve.db")
                .build().also { inst = it }
        }
    }
}
