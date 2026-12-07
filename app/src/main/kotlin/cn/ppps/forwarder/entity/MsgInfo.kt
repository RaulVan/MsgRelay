package cn.ppps.forwarder.entity

import android.annotation.SuppressLint
import cn.ppps.forwarder.App.Companion.CALL_TYPE_MAP
import cn.ppps.forwarder.R
import cn.ppps.forwarder.utils.AppUtils
import cn.ppps.forwarder.utils.BatteryUtils
import cn.ppps.forwarder.utils.HttpServerUtils
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.PhoneUtils
import cn.ppps.forwarder.utils.RuleAndTaskCache
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.SettingUtils.Companion.enableSmsTemplate
import cn.ppps.forwarder.utils.SettingUtils.Companion.extraDeviceMark
import cn.ppps.forwarder.utils.SettingUtils.Companion.smsTemplate
import cn.ppps.forwarder.utils.task.TaskUtils
import com.xuexiang.xutil.net.NetworkUtils
import com.xuexiang.xutil.resource.ResUtils.getString
import java.io.Serializable
import java.net.URLEncoder
import java.util.Date

@Suppress("unused")
data class MsgInfo(
    var type: String = "sms",
    var from: String,
    var content: String,
    var date: Date,
    var simInfo: String,
    var simSlot: Int = -1, //卡槽id：-1=获取失败、0=卡槽1、1=卡槽2
    var subId: Int = 0, //卡槽主键
    var callType: Int = 0, //通话类型：1.来电挂机 2.去电挂机 3.未接来电 4.来电提醒 5.来电接通 6.去电拨出
    var uid: Int = 0, //APP通知的UID
) : Serializable {

    // 改为按需计算属性，避免每次 new MsgInfo(...) 构造时白跑两遍完整模板渲染与系统 IPC
    val titleForSend: String
        get() = getTitleForSend()

    val smsVoForSend: String
        get() = getContentForSend()

    fun getTitleForSend(titleTemplate: String = "", regexReplace: String = "", ruleTitle: String = ""): String {
        var template = titleTemplate.replace("null", "")
        if (template.isEmpty()) template = getString(R.string.tag_from)
        return replaceTemplate(template, regexReplace, "", ruleTitle)
    }

    fun getContentForSend(ruleSmsTemplate: String = "", regexReplace: String = "", ruleTitle: String = ""): String {
        val customSmsTemplate: String = if (ruleSmsTemplate.isNotEmpty()) {
            // 优先取转发规则的自定义模板
            ruleSmsTemplate.replace("null", "")
        } else {
            val globalTemplate = smsTemplate.trim()
            if (enableSmsTemplate && globalTemplate.isNotEmpty()) {
                globalTemplate.replace("null", "")
            } else {
                buildDefaultTemplate()
            }
        }

        return replaceTemplate(customSmsTemplate, regexReplace, "", ruleTitle)
    }

    private fun buildDefaultTemplate(): String {
        val sb = StringBuilder(96)
        sb.append(getString(R.string.tag_from)).append('\n')
            .append(getString(R.string.tag_sms)).append('\n')
            .append(getString(R.string.tag_card_slot)).append('\n')
        when (type) {
            "sms", "call" -> sb.append("SubId：").append(getString(R.string.tag_card_subid)).append('\n')
            "app" -> sb.append("UID：").append(getString(R.string.tag_uid)).append('\n')
        }
        sb.append(getString(R.string.tag_receive_time)).append('\n')
            .append(getString(R.string.tag_device_name))
        return sb.toString()
    }

    fun getContentFromJson(jsonTemplate: String, ruleTitle: String = ""): String {
        var template = jsonTemplate.replace("null", "")
        if (template.isEmpty()) template = getString(R.string.tag_from)
        return replaceTemplate(template, "", "Gson", ruleTitle)
    }

    @SuppressLint("SimpleDateFormat")
    fun replaceTemplate(template: String, regexReplace: String = "", encoderName: String = "", ruleTitle: String = ""): String {
        if (!template.contains("{{")) {
            return template.regexReplace(regexReplace).trim()
        }

        return template
            .replaceTagLazy(getString(R.string.tag_from), encoderName) { from }
            .replaceTagLazy(getString(R.string.tag_package_name), encoderName) { from }
            .replaceTagLazy(getString(R.string.tag_sms), encoderName) { content }
            .replaceTagLazy(getString(R.string.tag_msg), encoderName) { content }
            .replaceTagLazy(getString(R.string.tag_card_slot), encoderName) { simInfo }
            .replaceTagLazy(getString(R.string.tag_card_subid), encoderName) { subId.toString() }
            .replaceTagLazy(getString(R.string.tag_title), encoderName) { simInfo }
            .replaceTagLazy(getString(R.string.tag_uid), encoderName) { uid.toString() }
            .replaceTagLazy(getString(R.string.tag_rule_title), encoderName) { ruleTitle.replace("null", "") }
            .replaceTagLazy(getString(R.string.tag_receive_time), encoderName) { RuleAndTaskCache.formatDate(date) }
            .replaceTagLazy(getString(R.string.tag_current_time), encoderName) { RuleAndTaskCache.formatDate(Date()) }
            .replaceTagLazy(getString(R.string.tag_device_name), encoderName) { extraDeviceMark.trim() }
            .replaceTagLazy(getString(R.string.tag_app_version), encoderName) { AppUtils.getAppVersionName() }
            .replaceTagLazy(getString(R.string.tag_call_type), encoderName) {
                CALL_TYPE_MAP[callType.toString()] ?: getString(R.string.unknown_call)
            }
            .replaceTagLazy(getString(R.string.tag_ipv4), encoderName) { TaskUtils.ipv4 }
            .replaceTagLazy(getString(R.string.tag_ipv6), encoderName) { TaskUtils.ipv6 }
            .replaceTagLazy(getString(R.string.tag_ip_list), encoderName) { TaskUtils.ipList }
            .replaceTagLazy(getString(R.string.tag_battery_pct), encoderName) { "%.0f%%".format(TaskUtils.batteryPct) }
            .replaceTagLazy(getString(R.string.tag_battery_status), encoderName) { BatteryUtils.getStatus(TaskUtils.batteryStatus) }
            .replaceTagLazy(getString(R.string.tag_battery_plugged), encoderName) { BatteryUtils.getPlugged(TaskUtils.batteryPlugged) }
            .replaceTagLazy(getString(R.string.tag_battery_info), encoderName) { TaskUtils.batteryInfo }
            .replaceTagLazy(getString(R.string.tag_battery_info_simple), encoderName) {
                "%.0f%%".format(TaskUtils.batteryPct) + with(BatteryUtils.getPlugged(TaskUtils.batteryPlugged)) {
                    if (this == getString(R.string.battery_unknown)) "" else " - $this"
                }
            }
            .replaceTagLazy(getString(R.string.tag_net_type), encoderName) {
                with(NetworkUtils.getNetStateType()) {
                    if (this == NetworkUtils.NetState.NET_NO || this == NetworkUtils.NetState.NET_UNKNOWN) {
                        this.name
                    } else {
                        this.name.removePrefix("NET_")
                    }
                }
            }
            .replaceAppNameTag(from, encoderName)
            .replaceLocationTag(encoderName)
            .replaceContactNameTag(encoderName)
            .replacePhoneAreaTag(encoderName)
            .regexReplace(regexReplace)
            .trim()
    }

    /**
     * 惰性标签替换：仅当模板中存在对应标签前缀（兼容 {{TAG}} 与 {{TAG###...}}）时才求值
     */
    private inline fun String.replaceTagLazy(tag: String, encoderName: String, valueProvider: () -> String): String {
        if (this.isEmpty()) return this
        val prefix = tag.removeSuffix("}}")
        if (!this.contains(prefix, ignoreCase = true)) return this
        return this.replaceTag(tag, valueProvider(), encoderName)
    }

    //正则替换内容
    private fun String.regexReplace(regexReplace: String): String {
        if (regexReplace.isEmpty()) return this
        return try {
            var newContent = this
            for (line in regexReplace.lineSequence()) {
                if (line.isEmpty()) continue
                val sepIdx = line.indexOf("===")
                val regexStr: String
                val replacement: String
                if (sepIdx >= 0) {
                    regexStr = line.substring(0, sepIdx)
                    replacement = line.substring(sepIdx + 3).replace("\\n", "\n")
                } else {
                    regexStr = line
                    replacement = ""
                }
                if (regexStr.isNotEmpty()) {
                    newContent = newContent.replace(RuleAndTaskCache.getRegex(regexStr), replacement)
                }
            }
            newContent
        } catch (e: Exception) {
            Log.e("RegexReplace", "Failed to apply regexReplace: ${e.message}")
            this
        }
    }

    //对外提供正则替换能力：供发送通道对已渲染内容执行 正则===替换 规则（每行一条），如提取验证码
    fun applyRegexReplace(content: String, regexReplace: String): String {
        return content.regexReplace(regexReplace)
    }

    //替换标签（支持正则替换）
    private fun String.replaceTag(tag: String, info: String, encoderName: String = "", ignoreCase: Boolean = true): String {
        var result = when (encoderName) {
            "Gson" -> this.replace(tag, toJsonStr(info), ignoreCase)
            "URLEncoder" -> this.replace(tag, URLEncoder.encode(info, "UTF-8"), ignoreCase)
            else -> this.replace(tag, info, ignoreCase)
        }

        // 仅当剩余文本仍存在 ### 时才尝试提取标签级正则替换，省去 99% 无用正则匹配
        if (!result.contains("###")) return result

        val tagName = tag.removePrefix("{{").removeSuffix("}}")
        if (!result.contains("{{$tagName###", ignoreCase = true)) return result

        //使用 (.+?) 而非 ([^=]+)：正则部分可能包含 "=" 字符（如 (?=...) 正向先行断言）
        val tagRegex = RuleAndTaskCache.getTagExtractRegex(tagName)
        tagRegex.findAll(result).toList().forEach {
            try {
                val regex = it.groupValues[1]
                val replacement = it.groupValues[2]
                val temp = info.replace(RuleAndTaskCache.getRegex(regex), replacement)
                val encodedTemp = when (encoderName) {
                    "Gson" -> toJsonStr(temp)
                    "URLEncoder" -> URLEncoder.encode(temp, "UTF-8")
                    else -> temp
                }
                result = result.replace(it.value, encodedTemp, ignoreCase)
            } catch (e: Exception) {
                Log.e("MsgInfo", "Failed to replace tagRegex: ${e.message}")
            }
        }

        return result
    }

    //替换{{CONTACT_NAME}}标签
    private fun String.replaceContactNameTag(encoderName: String = ""): String {
        return replaceTagLazy(getString(R.string.tag_contact_name), encoderName) {
            if (from.isBlank()) {
                getString(R.string.unknown_number)
            } else {
                RuleAndTaskCache.getCachedContactName(from) {
                    val contacts = PhoneUtils.getContactByNumber(from)
                    if (contacts.isNotEmpty()) contacts[0].name else getString(R.string.unknown_number)
                }
            }
        }
    }

    //替换{{PHONE_AREA}}标签
    private fun String.replacePhoneAreaTag(encoderName: String = ""): String {
        return replaceTagLazy(getString(R.string.tag_phone_area), encoderName) {
            if (from.isBlank()) "" else RuleAndTaskCache.getCachedPhoneArea(from) { PhoneUtils.getPhoneArea(from) }
        }
    }

    //替换{{APP_NAME}}标签
    private fun String.replaceAppNameTag(packageName: String, encoderName: String = ""): String {
        return replaceTagLazy(getString(R.string.tag_app_name), encoderName) {
            RuleAndTaskCache.lookupAppName(
                packageName,
                SettingUtils.enableLoadUserAppList,
                SettingUtils.enableLoadSystemAppList
            )
        }
    }

    //替换{{LOCATION}}系列标签（先检查是否包含任何定位标签，避免无谓的 SP Java 反序列化）
    private fun String.replaceLocationTag(encoderName: String = ""): String {
        if (this.isEmpty()) return this
        val tagLoc = getString(R.string.tag_location)
        val tagLng = getString(R.string.tag_location_longitude)
        val tagLat = getString(R.string.tag_location_latitude)
        val tagAddr = getString(R.string.tag_location_address)

        if (!contains(tagLoc.removeSuffix("}}"), true)
            && !contains(tagLng.removeSuffix("}}"), true)
            && !contains(tagLat.removeSuffix("}}"), true)
            && !contains(tagAddr.removeSuffix("}}"), true)
        ) {
            return this
        }

        val location = HttpServerUtils.apiLocationCache
        return this.replaceTagLazy(tagLoc, encoderName) { location.toString() }
            .replaceTagLazy(tagLng, encoderName) { location.longitude.toString() }
            .replaceTagLazy(tagLat, encoderName) { location.latitude.toString() }
            .replaceTagLazy(tagAddr, encoderName) { location.address }
    }

    //直接插入json字符串需要转义
    private fun toJsonStr(string: String?): String {
        if (string == null) return "null"
        val jsonStr: String = RuleAndTaskCache.GSON.toJson(string)
        return if (jsonStr.length >= 2) jsonStr.substring(1, jsonStr.length - 1) else jsonStr
    }

    override fun toString(): String {
        return "MsgInfo{" +
                "mobile='" + from + '\'' +
                ", content='" + content + '\'' +
                ", date=" + date +
                ", simInfo=" + simInfo +
                '}'
    }
}
