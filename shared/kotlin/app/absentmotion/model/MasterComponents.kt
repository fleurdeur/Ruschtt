package app.absentmotion.model

/**
 * Alpha: master components. A group marked [MasterAttr] is the source; a group
 * marked [InstanceAttr] mirrors its nested scene. Instances stay ordinary
 * embedScene groups for the engine, importers and export - only the editor
 * keeps them in step, so a project without the editor still opens everywhere.
 */
internal const val MasterAttr = "master"
internal const val InstanceAttr = "masterOf"

/** On every layer copied into an instance: the master layer it came from. */
private const val SourceAttr = "masterNode"

internal val Layer.isMasterComponent: Boolean
    get() = kind == "embedScene" && node[MasterAttr] == "true" && nested != null

internal val Layer.masterComponentId: Long?
    get() = node[InstanceAttr]?.toLongOrNull()

internal val Layer.isMasterInstance: Boolean
    get() = kind == "embedScene" && masterComponentId != null && nested != null

/** Marks a group as the source of a component. */
fun Scene.makeMasterComponent(id: Long): Scene {
    val layer = layer(id) ?: return this
    if (layer.kind != "embedScene" || layer.nested == null || layer.isMasterComponent) return this
    return update(id) { it.copy(node = it.node.with(MasterAttr, "true").with(InstanceAttr, null)) }
}

/** Drops the source mark; existing instances keep their content but stop following. */
fun Scene.unmakeMasterComponent(id: Long): Scene {
    if (layer(id)?.isMasterComponent != true) return this
    var out = update(id) { it.copy(node = it.node.with(MasterAttr, null)) }
    for (instance in out.layers.filter { it.masterComponentId == id }) {
        out = out.update(instance.id) { it.copy(node = it.node.with(InstanceAttr, null)) }
    }
    return out
}

/** Adds a linked copy of a master group at the top level. */
fun Scene.addMasterInstance(masterId: Long): Scene {
    val master = layer(masterId)?.takeIf { it.isMasterComponent } ?: return this
    val node = master.node.with("id", "${Layer.newId()}").with(MasterAttr, null).with(InstanceAttr, "$masterId")
        .with("label", "${master.label} instance")
    val instance = Layer(node)
    val host = add(instance)
    return host.update(instance.id) { it.syncedTo(master, host) }
}

/** Keeps the content, drops the link. */
fun Scene.detachMasterInstance(id: Long): Scene =
    update(id) { it.copy(node = it.node.with(InstanceAttr, null)) }

/** Re-copies one master into all of its instances. */
fun Scene.syncMasterComponent(masterId: Long): Scene {
    var out = this
    if (out.layer(masterId)?.isMasterComponent != true) return this
    for (instance in out.layers.filter { it.masterComponentId == masterId }) {
        val master = out.layer(masterId) ?: break
        out = out.update(instance.id) { it.syncedTo(master, out) }
    }
    return out
}

/**
 * Re-copies every changed master into its instances. [before] is the scene
 * from before an edit: unchanged masters are skipped so an ordinary edit pays
 * nothing. Passing null syncs every master.
 */
fun Scene.syncMasterComponents(before: Scene? = null): Scene {
    val masters = layers.filter { it.isMasterComponent }
    if (masters.isEmpty()) return this
    val old = before?.layers?.associateBy { it.id }.orEmpty()
    var out = this
    for (master in masters) {
        if (before != null && old[master.id]?.node == master.node) continue
        out = out.syncMasterComponent(master.id)
    }
    return out
}

/**
 * Replaces this group's nested scene with the master's, keeping ids stable:
 * a copied layer reuses the id it had last time (matched by [SourceAttr]) so
 * selections, parents and value links inside the instance never churn.
 */
internal fun Layer.syncedTo(master: Layer, host: Scene): Layer {
    val source = master.node.child("scene") ?: return this
    val current = node.child("scene") ?: return this
    val oldIds = current.layerIds().toSet()
    val taken = host.node.layerIds().toMutableSet().also { it.removeAll(oldIds) }
    var maxId = taken.maxOrNull() ?: 9_999_999L
    val previous = HashMap<Long, Long>()
    fun collect(node: XmlNode) {
        if (node.name in Scene.LAYER_TAGS) {
            val from = node[SourceAttr]?.toLongOrNull()
            val id = node["id"]?.toLongOrNull()
            if (from != null && id != null) previous[from] = id
        }
        node.children.forEach(::collect)
    }
    collect(current)
    val stamped = source.stamped(previous, taken) { ++maxId }
    return copy(node = node.withChild("scene", stamped))
}

private fun XmlNode.stamped(previous: Map<Long, Long>, taken: MutableSet<Long>, next: () -> Long): XmlNode {
    val assigned = HashMap<Long, Long>()
    fun assign(node: XmlNode) {
        if (node.name in Scene.LAYER_TAGS) {
            val old = node["id"]?.toLongOrNull()
            if (old != null && old !in assigned) {
                assigned[old] = previous[old]?.takeIf { taken.add(it) } ?: generateSequence { next() }.first { taken.add(it) }
            }
        }
        node.children.forEach(::assign)
    }
    assign(this)
    fun stamp(node: XmlNode): XmlNode {
        if (node.name !in Scene.LAYER_TAGS) return node.copy(children = node.children.map(::stamp))
        val old = node["id"]?.toLongOrNull()
        var out = node
        assigned[old]?.let { out = out.with("id", "$it") }
        if (old != null) out = out.with(SourceAttr, "$old")
        out["parent"]?.toLongOrNull()?.let { parent -> assigned[parent]?.let { out = out.with("parent", "$it") } }
        out = out.withSiblingRefs { id -> assigned[id] }
        return out.copy(children = out.children.map(::stamp))
    }
    return stamp(this)
}
