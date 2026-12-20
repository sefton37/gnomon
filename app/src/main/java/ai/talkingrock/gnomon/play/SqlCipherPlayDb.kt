package ai.talkingrock.gnomon.play

import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * [PlayDb] over the memory's own SQLCipher handle: the Play shares the chat memory's file, key and lock. Every call runs under
 * [lock], the memory store's own monitor, so a Play write and a chat write never interleave on the one connection. [handle] is
 * asked on every call, so a handle the vault closed and reopened (or a file made new by forget-everything) is picked up.
 */
internal class SqlCipherPlayDb(
    private val lock: Any,
    private val handle: () -> SQLiteDatabase,
    private val compactFile: () -> Unit,
) : PlayDb {
    override fun exec(sql: String, vararg args: Any?) = synchronized(lock) {
        if (args.isEmpty()) handle().execSQL(sql) else handle().execSQL(sql, arrayOf<Any?>(*args))
    }

    override fun rows(sql: String, vararg args: Any?): List<List<Any?>> = synchronized(lock) {
        val cursor = if (args.isEmpty()) handle().query(sql) else handle().query(sql, Array<Any>(args.size) { args[it]!! })
        cursor.use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        (0 until c.columnCount).map { i ->
                            when (c.getType(i)) {
                                android.database.Cursor.FIELD_TYPE_NULL -> null
                                android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                                android.database.Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                                android.database.Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                                else -> c.getString(i)
                            }
                        },
                    )
                }
            }
        }
    }

    override fun <T> inTransaction(block: () -> T): T = synchronized(lock) {
        val d = handle()
        d.beginTransaction()
        try {
            val out = block()
            d.setTransactionSuccessful()
            out
        } finally {
            d.endTransaction()
        }
    }

    override fun compact() = synchronized(lock) { compactFile() }
}
