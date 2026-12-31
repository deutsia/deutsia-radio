package com.opensource.i2pradio.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/** What an encrypted library keeps for the app, see [com.opensource.i2pradio.utils.HiddenSettings]. A plain one has none. */
@Entity(tableName = "hidden_values")
data class HiddenValue(@PrimaryKey val name: String, val value: String)

/** A piece of a picture that the user has chosen, see [com.opensource.i2pradio.util.OwnPictures]. Android can't read a row of more than 2 MB. */
@Entity(tableName = "pictures", primaryKeys = ["id", "part"])
class PicturePart(val id: String, val part: Int, val bytes: ByteArray)
