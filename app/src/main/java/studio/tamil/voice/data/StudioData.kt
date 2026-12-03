package studio.tamil.voice.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.*

object Status {
    const val Draft = "draft"
    const val Queued = "queued"
    const val Ready = "ready"
    const val Failed = "failed"
    const val Cancelled = "cancelled"
}

/** History queries omit script bodies and sentence timelines. */
data class ProjectSummary(
    val id: String,
    val title: String,
    val language: String,
    val voiceId: String,
    val provider: String,
    val modified: Long,
    val path: String,
    val status: String,
    val duration: Long,
    val favorite: Boolean,
    val format: String,
    val issue: String,
)

@Entity(indices = [Index("modified")])
data class Project(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String,
    val original: String,
    val normalized: String = "",
    val language: String = "mixed",
    val voiceId: String = "",
    val provider: String = "offline",
    val expression: String = "{}",
    val created: Long = System.currentTimeMillis(),
    val modified: Long = created,
    val path: String = "",
    val status: String = Status.Draft,
    val duration: Long = 0,
    val favorite: Boolean = false,
    val timeline: String = "[]",
    val format: String = "wav",
    val issue: String = "",
    val progress: Int = 0,
    val endpoint: String = "",
    val freshTake: Boolean = false,
    val preparation: String = "",
)

@Entity
data class Rule(
    @PrimaryKey val original: String,
    val spoken: String,
    val preserve: Boolean = false,
)

@Dao
interface StudioDao {
    @Query(
        "SELECT id,title,language,voiceId,provider,modified,path,status,duration,favorite,format,issue FROM Project WHERE :query='' OR instr(lower(title),lower(:query))>0 OR instr(lower(original),lower(:query))>0 ORDER BY modified DESC"
    )
    fun projects(query: String = ""): Flow<List<ProjectSummary>>

    @Query("SELECT * FROM Project WHERE id=:id") fun observe(id: String): Flow<Project?>

    @Query("SELECT * FROM Project WHERE status='queued'") suspend fun pending(): List<Project>

    @Query("SELECT * FROM Project WHERE id=:id") suspend fun get(id: String): Project?

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(p: Project)

    @Query("UPDATE Project SET status=:state,issue=:issue WHERE id=:id AND status='queued'")
    suspend fun finish(id: String, state: String, issue: String = ""): Int

    @Query("UPDATE Project SET progress=:value WHERE id=:id AND status='queued'")
    suspend fun progress(id: String, value: Int)

    @Query(
        "UPDATE Project SET status='ready',progress=100,path=:path,duration=:duration,timeline=:timeline WHERE id=:id AND status='queued'"
    )
    suspend fun ready(id: String, path: String, duration: Long, timeline: String): Int

    @Query("UPDATE Project SET title=:title, modified=:now WHERE id=:id")
    suspend fun rename(id: String, title: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE Project SET favorite=NOT favorite WHERE id=:id") suspend fun favorite(id: String)

    @Query("DELETE FROM Project WHERE id IN (:ids)") suspend fun delete(ids: List<String>)

    @Query("SELECT * FROM Rule ORDER BY original") fun rules(): Flow<List<Rule>>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun rule(rule: Rule)

    @Query("DELETE FROM Rule WHERE original=:key") suspend fun removeRule(key: String)
}

@Database(entities = [Project::class, Rule::class], version = 1, exportSchema = true)
abstract class StudioDatabase : RoomDatabase() {
    abstract fun dao(): StudioDao
}

private val Context.store by preferencesDataStore("studio")

@Singleton
class StudioPrefs @Inject constructor(@ApplicationContext private val ctx: Context) {
    val data =
        ctx.store.data
            .catch { if (it is java.io.IOException) emit(emptyPreferences()) else throw it }
            .map { p -> p.asMap().mapKeys { it.key.name }.mapValues { it.value.toString() } }

    suspend fun set(key: String, value: String) {
        ctx.store.edit { it[stringPreferencesKey(key)] = value }
    }

    suspend fun setAll(values: Map<String, String>) {
        ctx.store.edit { p -> values.forEach { (k, v) -> p[stringPreferencesKey(k)] = v } }
    }
}
