package dev.strix.core.data

import dev.strix.core.database.dao.EpgChannelName
import dev.strix.core.model.epg.normalizeEpgId

/** Resolves guide IDs to catalogue IDs once per refresh. Keep HD and language markers in names. */
internal class XmltvChannelMatcher(catalogue: List<EpgChannelName>) {
    private val directIds = HashSet<String>()
    private val targetByName = HashMap<String, String?>()
    private val declaredDirectIds = HashSet<String>()
    private val sourceByTarget = HashMap<String, String?>()

    init {
        for ((name, id) in catalogue) {
            val target = normalizeEpgId(id)
            if (target.isEmpty()) continue
            directIds += target
            val key = nameKey(name)
            if (key.length >= 3) targetByName.putUnique(key, target)
        }
    }

    fun onChannel(source: String, name: String?) {
        if (source in directIds) {
            declaredDirectIds += source
            return
        }
        val target = name?.let { targetByName[nameKey(it)] } ?: return
        sourceByTarget.putUnique(target, source)
    }

    // XMLTV channel declarations precede programmes. Ambiguous names never replace an exact ID.
    private val aliases by lazy(LazyThreadSafetyMode.NONE) {
        val bySource = HashMap<String, String?>()
        for ((target, source) in sourceByTarget) {
            if (source != null && target !in declaredDirectIds) bySource.putUnique(source, target)
        }
        bySource
    }

    fun match(source: String): String? = if (source in directIds) source else aliases[source]

    private fun nameKey(name: String): String = normalizeEpgId(name.replace(resolutionSuffix, ""))

    private fun MutableMap<String, String?>.putUnique(key: String, value: String) {
        if (!containsKey(key)) put(key, value)
        else if (get(key) != value) put(key, null)
    }

    private companion object {
        val resolutionSuffix = Regex("""\s*\(\d{3,4}[pi]\)\s*$""", RegexOption.IGNORE_CASE)
    }
}
