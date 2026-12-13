package app.absentmotion.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MasterComponentsTest {
    private val xml = """
        <scene width="640" height="360" fps="30" totalTime="1000">
          <embedScene id="1" label="Master" startTime="0" endTime="1000">
            <transform><location value="10,20,0"/></transform>
            <scene width="320" height="360" fps="30" totalTime="1000">
              <shape id="101" label="first" startTime="0" endTime="1000"><transform><location value="0,0,0"/></transform></shape>
              <audio id="102" parent="101" label="second" startTime="0" endTime="1000" src="tone"/>
            </scene>
          </embedScene>
          <shape id="2" label="outside" startTime="0" endTime="1000"/>
        </scene>
    """.trimIndent()

    private fun master() = Scene.parse(xml)

    private fun instanceOf(scene: Scene, masterId: Long = 1) = scene.layers.first { it.masterComponentId == masterId }

    @Test fun anInstanceCopiesTheMasterAndEveryIdStaysUnique() {
        val scene = master().makeMasterComponent(1).addMasterInstance(1)
        val instance = instanceOf(scene)
        assertEquals(2, instance.nested!!.layers.size)
        assertEquals(listOf("first", "second"), instance.nested!!.layers.map { it.label })
        val ids = scene.node.layerIds()
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(instance.id != 1L)
    }

    @Test fun syncingAMasterEditUpdatesTheInstanceAndKeepsUnchangedIds() {
        val start = master().makeMasterComponent(1).addMasterInstance(1)
        val before = instanceOf(start).nested!!.layers.map { it.id }
        val inner = start.layer(1)!!.nested!!.update(101) { it.copy(node = it.node.with("label", "changed")) }
        val edited = start.update(1) { it.copy(node = it.node.withChild("scene", inner.node)) }
        val synced = edited.syncMasterComponents(start)
        val after = instanceOf(synced).nested!!.layers
        assertEquals(listOf("changed", "second"), after.map { it.label })
        assertEquals(before, after.map { it.id })
        val ids = synced.node.layerIds()
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test fun aCopiedChildsParentPointsAtTheCopiedParent() {
        val scene = master().makeMasterComponent(1).addMasterInstance(1)
        val inner = instanceOf(scene).nested!!.layers
        assertEquals("${inner[0].id}", inner[1].node["parent"])
        assertNotEquals("101", inner[1].node["parent"])
    }

    @Test fun detachingKeepsTheContentAndDropsTheLink() {
        val scene = master().makeMasterComponent(1).addMasterInstance(1)
        val id = instanceOf(scene).id
        val detached = scene.detachMasterInstance(id)
        assertNull(detached.layer(id)!!.masterComponentId)
        assertEquals(2, detached.layer(id)!!.nested!!.layers.size)
    }

    @Test fun unmakingAMasterDetachesItsInstances() {
        val scene = master().makeMasterComponent(1).addMasterInstance(1)
        val id = instanceOf(scene).id
        val plain = scene.unmakeMasterComponent(1)
        assertTrue(plain.layer(1)!!.isMasterComponent.not())
        assertNull(plain.layer(id)!!.masterComponentId)
    }

    @Test fun anUnchangedMasterIsSkippedButAForcedSyncStillWorks() {
        val scene = master().makeMasterComponent(1).addMasterInstance(1)
        val same = scene.syncMasterComponents(scene)
        assertTrue(same.node === scene.node)
        val forced = scene.syncMasterComponent(1)
        assertEquals(2, instanceOf(forced).nested!!.layers.size)
    }
}
