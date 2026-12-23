package com.bopomofobruce.decoder.personal

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import java.io.Closeable

/** 欄位照 DEVPLAN W2-A。[lastUsedAt] 是 epoch 毫秒；[zhuyin] 是 [ZhuyinReading.key]。 */
@Entity(tableName = "personal_dict", primaryKeys = ["zhuyin", "word"])
internal data class PersonalDictEntry(
    val zhuyin: String,
    val word: String,
    val freq: Int,
    @ColumnInfo(name = "last_used_at") val lastUsedAt: Long,
)

@Dao
internal interface PersonalDictDao {
    @Query(
        "SELECT * FROM personal_dict WHERE zhuyin = :zhuyin ORDER BY last_used_at DESC, freq DESC, word"
    )
    fun find(zhuyin: String): List<PersonalDictEntry>

    /**
     * 時間取「現在」與「同讀音最新的一筆加 1」較大者：系統時鐘被調回去、或同一毫秒連選兩次時，剛選的詞仍要排第一。
     *
     * 不用 `ON CONFLICT DO UPDATE`：它需要 SQLite 3.24，minSdk 28 內建的是 3.22。
     */
    @Query(
        """
        INSERT OR REPLACE INTO personal_dict (zhuyin, word, freq, last_used_at) VALUES (
            :zhuyin,
            :word,
            1 + COALESCE((SELECT freq FROM personal_dict WHERE zhuyin = :zhuyin AND word = :word), 0),
            MAX(:now, 1 + COALESCE((SELECT MAX(last_used_at) FROM personal_dict WHERE zhuyin = :zhuyin), 0))
        )
        """
    )
    fun record(zhuyin: String, word: String, now: Long)

    @Query("DELETE FROM personal_dict WHERE zhuyin = :zhuyin AND word = :word")
    fun delete(zhuyin: String, word: String)
}

@Database(entities = [PersonalDictEntry::class], version = 1)
internal abstract class PersonalDictDatabase : RoomDatabase() {
    abstract fun dao(): PersonalDictDao
}

/** 存在 App 私有目錄的 [PersonalDictionary]。持有者負責 [close]；和 decoder 一樣整個行程只需要一份。 */
class RoomPersonalDictionary
internal constructor(
    private val database: PersonalDictDatabase,
    private val now: () -> Long = System::currentTimeMillis,
) : PersonalDictionary, Closeable {

    override fun find(reading: ZhuyinReading): List<String> =
        database.dao().find(reading.key).map { it.word }

    override fun record(reading: ZhuyinReading, word: String) =
        database.dao().record(reading.key, word, now())

    override fun delete(reading: ZhuyinReading, word: String) =
        database.dao().delete(reading.key, word)

    override fun close() = database.close()

    companion object {
        private const val FILE_NAME = "personal_dict.db"

        /** 只建立物件，第一次讀寫時才開檔。 */
        fun open(context: Context): RoomPersonalDictionary = open(context, FILE_NAME)

        internal fun open(context: Context, fileName: String): RoomPersonalDictionary =
            RoomPersonalDictionary(
                Room.databaseBuilder(
                        context.applicationContext,
                        PersonalDictDatabase::class.java,
                        fileName,
                    )
                    .build()
            )
    }
}
