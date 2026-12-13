package app.absentmotion.ai

import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode

/**
 * Layer-level delta sync for realtime collab. A patch carries changed or new
 * top-level scene children (layers include their effects, keyframes and
 * easing inside their node), removed child keys, the full child order, and
 * the root(scene) attributes. Media children are keyed by content hash so a
 * file rewritten to a local URI on the receiving phone still matches.
 */
internal data class CollabPatch(
    /** Root(scene) attrs changed vs the diff base; apply() merges them
     *  onto the receiver's root attrs instead of replacing them. */
    val rootAttrs: Map<String, String>,
    val upserts: List<String>,
    val removes: List<String>,
    val order: List<String>,
    /** Sender-space child key for each entry in [upserts] (parallel list).
     *  Empty on patches from older clients, where apply() falls back to
     *  recomputing keys from the upserted nodes themselves. */
    val keys: List<String> = emptyList(),
)

internal object CollabSync {
    fun childKey(node: XmlNode, unnamedCounters: MutableMap<String, Int>): String {
        val stable = when (node.name) {
            "media" -> node["collabSha"] ?: node["uri"] ?: ""
            else -> node["id"] ?: ""
        }
        if (stable.isNotEmpty()) return node.name + "|" + stable
        val n = unnamedCounters.getOrPut(node.name) { 0 }
        unnamedCounters[node.name] = n + 1
        return node.name + "#" + n
    }

    fun keyedChildren(root: XmlNode): LinkedHashMap<String, XmlNode> {
        val counters = HashMap<String, Int>()
        val seen = HashMap<String, Int>()
        val out = LinkedHashMap<String, XmlNode>()
        for (child in root.children) {
            val base = childKey(child, counters)
            // Duplicate stable keys (two layers sharing an id, a media
            // declaration repeated) must not collapse into one entry:
            // keep the first at the base key and suffix later copies so
            // order/upserts can still address every child.
            val n = seen.getOrPut(base) { 0 }
            seen[base] = n + 1
            out[if (n == 0) base else "$base~$n"] = child
        }
        return out
    }

    fun diff(oldXml: String, newXml: String): CollabPatch {
        val oldRoot = XmlNode.parse(oldXml)
        val newRoot = XmlNode.parse(newXml)
        val oldKids = keyedChildren(oldRoot)
        val newKids = keyedChildren(newRoot)
        val upsertEntries = newKids.entries.filter { (key, node) ->
            val old = oldKids[key]
            old == null || old.toXml() != node.toXml()
        }
        val removes = oldKids.keys.filter { it !in newKids }
        return CollabPatch(
            // Changed-only: apply() merges these onto the receiver's root
            // attrs, so a patch computed against an older base cannot
            // revert settings a newer concurrent edit changed (the full
            // map previously made every patch a settings take-over).
            rootAttrs = newRoot.attrs.filter { (k, v) -> oldRoot.attrs[k] != v },
            upserts = upsertEntries.map { it.value.toXml() },
            removes = removes,
            order = newKids.keys.toList(),
            keys = upsertEntries.map { it.key },
        )
    }

    /** [rewrite] maps an incoming node to its local form (media URI rewrite)
     *  while pool keys stay in sender space, so order still resolves. */
    fun apply(xml: String, patch: CollabPatch, rewrite: (XmlNode) -> XmlNode = { it }): String {
        val root = XmlNode.parse(xml, XmlNode.PROJECT_NODES)
        val pool = keyedChildren(root).toMutableMap()
        for (key in patch.removes) {
            if (pool.remove(key) == null) {
                // Sender "~n" duplicate suffixes count the sender's copies,
                // which may not line up with the receiver's; fall back to
                // removing the first pool entry with the same stable key.
                val entries = pool.entries.iterator()
                while (entries.hasNext()) {
                    if (matchesStableKey(entries.next().value, key)) {
                        entries.remove()
                        break
                    }
                }
            }
        }
        // Legacy patches (no keys) carry unnamed upserts whose sender
        // positions are only recoverable from the order list: assign them
        // to this tag's unnamed order keys in order of appearance.
        val legacyUnnamed = HashMap<String, ArrayDeque<String>>()
        if (patch.keys.size != patch.upserts.size) {
            for (key in patch.order) {
                if ('|' !in key && '#' in key) {
                    legacyUnnamed.getOrPut(key.substringBefore('#')) { ArrayDeque() }.addLast(key)
                }
            }
        }
        val assignedBase = HashMap<String, Int>()
        patch.upserts.forEachIndexed { index, upsert ->
            val node = XmlNode.parse(upsert, 500_000)
            val named = childKey(node, HashMap())
            val key = when {
                index < patch.keys.size -> patch.keys[index]
                '|' in named -> disambiguate(assignedBase, named)
                else -> legacyUnnamed[node.name]?.removeFirstOrNull()
                    ?: disambiguate(assignedBase, "$named~up$index")
            }
            pool[key] = rewrite(node)
        }
        val used = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<XmlNode, Boolean>())
        val children = ArrayList<XmlNode>(patch.order.size)
        for (key in patch.order) {
            var node = pool[key]
            if (node == null) node = pool.values.firstOrNull { matchesStableKey(it, key) }
            if (node == null && '|' !in key && '#' in key) {
                // Positional fallback for unnamed children (bookmarks and
                // other id-less top-level nodes) from older senders. The
                // used-set below stops this from inserting a second copy
                // of a node that already appears under its own key.
                val tag = key.substringBefore('#')
                val nth = key.substringAfter('#', "").substringBefore('~').toIntOrNull() ?: 0
                node = root.children.filter { it.name == tag }.getOrNull(nth)
            }
            // A missing named key is dropped, never replaced by an
            // unrelated node: substituting e.g. the first media node for
            // a missing one duplicated that declaration and silently
            // lost the intended child (the remote-add glitch).
            if (node != null && used.add(node)) children.add(node)
        }
        // Preserve children the patch order does not mention (added
        // locally/concurrently since the patch's base): a patch must
        // upsert/remove only what it knows about, never silently drop a
        // concurrent local layer — that disappearance-and-return was
        // half of the simultaneous-edit jitter. Sequential patches list
        // every child in order, so this changes nothing for them.
        for (node in pool.values) {
            if (used.add(node)) children.add(node)
        }
        // Root attrs merge changed-only onto ours (see diff()).
        val mergedAttrs = LinkedHashMap(root.attrs).apply { putAll(patch.rootAttrs) }
        return XmlNode(root.name, mergedAttrs, children, root.text).toXml()
    }

    private fun disambiguate(counts: HashMap<String, Int>, base: String): String {
        val n = counts.getOrPut(base) { 0 }
        counts[base] = n + 1
        return if (n == 0) base else "$base~$n"
    }

    /** True when [node]'s stable key (media collabSha/uri, otherwise id)
     *  matches the stable part of a sender [key] such as `media|<sha>` or
     *  `shape|123`, ignoring any "~n" duplicate suffix. */
    private fun matchesStableKey(node: XmlNode, key: String): Boolean {
        if ('|' !in key) return false
        val stable = key.substringAfter('|').substringBefore('~')
        val tag = key.substringBefore('|')
        if (node.name != tag) return false
        return if (tag == "media") node["collabSha"] == stable || node["uri"] == stable
        else node["id"] == stable
    }

    /** Top-level media declarations of a scene XML. */
    fun mediaNodes(xml: String): List<XmlNode> = XmlNode.parse(xml).children.filter { it.name == "media" }

    /** Every media declaration in the tree, including those nested inside
     *  group/embedded scenes (whose layers reference them just the same). */
    fun allMediaNodes(xml: String): List<XmlNode> {
        val out = ArrayList<XmlNode>()
        fun walk(node: XmlNode) {
            if (node.name == "media") out.add(node)
            node.children.forEach(::walk)
        }
        walk(XmlNode.parse(xml, XmlNode.PROJECT_NODES))
        return out
    }

    /** Scene XML with every media node's URI replaced through [resolve]
     *  (null keeps the original), at any nesting depth. Used to stamp
     *  collabSha / local URIs. */
    fun withMediaUris(xml: String, resolve: (XmlNode) -> XmlNode?): String {
        val root = XmlNode.parse(xml, XmlNode.PROJECT_NODES)
        var changed = false
        fun walk(node: XmlNode): XmlNode {
            if (node.name == "media") {
                val replaced = resolve(node)
                return if (replaced == null || replaced == node) node else {
                    changed = true
                    replaced
                }
            }
            if (node.children.isEmpty()) return node
            val children = node.children.map(::walk)
            return if (children == node.children) node else node.copy(children = children)
        }
        val next = walk(root)
        if (!changed) return xml
        return next.toXml()
    }

    fun sceneXml(scene: Scene): String = scene.node.toXml()

    // ---------- explicit ops (host applies, then broadcasts as a patch) ----------

    /** Project-setting root attributes every guest must follow: canvas
     *  size, export size, frame rate, background, duration and the
     *  ordering/retime flags. Present keys only, so older senders that
     *  omit them simply leave the guest's previous value in place. */
    val PROJECT_SETTING_KEYS = listOf(
        "title", "width", "height", "exportWidth", "exportHeight", "fps",
        "bgcolor", "totalTime", "precompose", "retime", "retimeIn",
        "retimeOut", "depthOrder", "depthSort",
    )

    /** Top-level scene facts every guest shows before/without the full XML. */
    fun sceneInfo(xml: String): Map<String, String> {
        val root = XmlNode.parse(xml, XmlNode.PROJECT_NODES)
        val out = LinkedHashMap<String, String>()
        for (key in PROJECT_SETTING_KEYS) root[key]?.let { out[key] = it }
        return out
    }

    fun layerList(xml: String): List<Triple<Long, String, String>> {
        val root = XmlNode.parse(xml, XmlNode.PROJECT_NODES)
        return root.children.filter { it.name in Scene.LAYER_TAGS }.map { node ->
            Triple(node["id"]?.toLongOrNull() ?: 0L, node["label"] ?: "", node.name)
        }
    }

    private fun withMediaNodes(root: XmlNode, mediaXmls: List<String>): XmlNode {
        if (mediaXmls.isEmpty()) return root
        val existing = root.children.filter { it.name == "media" }.mapNotNull { it["uri"] }.toSet()
        val additions = mediaXmls.mapNotNull { runCatching { XmlNode.parse(it, 10_000) }.getOrNull() }
            .filter { it.name == "media" && it["uri"] !in existing }
        if (additions.isEmpty()) return root
        val firstLayer = root.children.indexOfFirst { it.name in Scene.LAYER_TAGS }
        val at = if (firstLayer < 0) root.children.size else firstLayer
        val children = root.children.toMutableList()
        children.addAll(at, additions)
        return root.copy(children = children)
    }

    /** layer.add: insert [layerXml] above [aboveId] (or on top when null). */
    fun addLayer(xml: String, layerXml: String, aboveId: Long?, mediaXmls: List<String> = emptyList()): String {
        var root = withMediaNodes(XmlNode.parse(xml, XmlNode.PROJECT_NODES), mediaXmls)
        val layer = XmlNode.parse(layerXml, 500_000)
        val children = root.children.toMutableList()
        val index = children.indexOfFirst { it.name in Scene.LAYER_TAGS && it["id"]?.toLongOrNull() == aboveId }
        if (index < 0) children.add(layer) else children.add(index + 1, layer)
        root = root.copy(children = children)
        return root.toXml()
    }

    /** layer.set: replace the layer whose id matches the node's id. */
    fun setLayer(xml: String, nodeXml: String, mediaXmls: List<String> = emptyList()): String {
        var root = withMediaNodes(XmlNode.parse(xml, XmlNode.PROJECT_NODES), mediaXmls)
        val node = XmlNode.parse(nodeXml, 500_000)
        val id = node["id"]?.toLongOrNull() ?: return xml
        root = root.copy(children = root.children.map {
            if (it.name in Scene.LAYER_TAGS && it["id"]?.toLongOrNull() == id) node else it
        })
        return root.toXml()
    }

    /** layer.delete: remove the layer with [id]. */
    fun deleteLayer(xml: String, id: Long): String {
        val root = XmlNode.parse(xml, XmlNode.PROJECT_NODES)
        return root.copy(children = root.children.filterNot {
            it.name in Scene.LAYER_TAGS && it["id"]?.toLongOrNull() == id
        }).toXml()
    }

    /** scene.change: full replacement (welcome/resync path). */
    fun replaceScene(xml: String): String = XmlNode.parse(xml, XmlNode.PROJECT_NODES).toXml()
}
