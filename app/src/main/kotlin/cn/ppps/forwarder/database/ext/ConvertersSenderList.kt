package cn.ppps.forwarder.database.ext

import androidx.room.TypeConverter
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.utils.RuleAndTaskCache

class ConvertersSenderList {

    @TypeConverter
    fun stringToObject(value: String): List<Sender> {
        if (value.isBlank()) return emptyList()
        RuleAndTaskCache.getSendersByIdsFromMemory(value)?.let { return it }
        val ids = value.split(",").mapNotNull { it.trim().toLongOrNull() }
        if (ids.isEmpty()) return emptyList()
        return Core.sender.getByIds(ids, value)
    }

    @TypeConverter
    fun objectToString(list: List<Sender>): String {
        return list.joinToString(",") { it.id.toString() }
    }
}