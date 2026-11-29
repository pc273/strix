package dev.strix.core.data

import org.json.JSONArray
import org.json.JSONObject

object ChannelGroups {
    fun encode(groups: List<ChannelGroup>): JSONArray = JSONArray().apply {
        ChannelGroupRules.validate(groups)
        groups.forEach { put(JSONObject().put("name", it.name).put("ids", JSONArray(it.ids))) }
    }
    fun decode(array: JSONArray): List<ChannelGroup> {
        require(array.length() <= 50)
        val groups = (0 until array.length()).map { i ->
            val item = array.getJSONObject(i)
            val ids = item.getJSONArray("ids")
            require(ids.length() <= 500)
            ChannelGroup(item.getString("name"), (0 until ids.length()).map { j -> ids.getString(j) }.distinct())
        }
        ChannelGroupRules.validate(groups)
        return groups.map { group -> group.copy(ids = group.ids.map(dev.strix.core.model.PlaylistIdentity::savedId).distinct()) }
    }
}
