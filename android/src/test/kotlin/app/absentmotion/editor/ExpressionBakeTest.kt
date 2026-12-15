package app.absentmotion.editor

import app.absentmotion.model.Keyframe
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.model.keyframes
import org.junit.Assert.assertEquals
import org.junit.Test

class ExpressionBakeTest {
    private fun scene(location: String) = Scene.parse(
        """
        <scene width="100" height="100" fps="30" totalTime="1000">
          <shape id="1" startTime="0" endTime="1000">
            <transform><location value="$location"/></transform>
          </shape>
        </scene>
        """.trimIndent(),
    )

    private fun Scene.locationKeys() = layer(1)!!
        .element(PropRef.Location)!!.keyframes.map { it.v.split(',').map(String::toFloat) }

    @Test fun aConstantExpressionStaysWhereTheLayerWas() {
        val before = scene("40,60")
        val baked = before.bakeExpression(1, PropRef.Location, "value", current = floatArrayOf(40f, 60f))
        val keys = baked.locationKeys()
        assertEquals(40f, keys.first()[0])
        assertEquals(60f, keys.first()[1])
        assertEquals(40f, keys.last()[0])
        assertEquals(60f, keys.last()[1])
    }

    @Test fun aOnePartExpressionOnlyMovesItsOwnComponent() {
        val before = scene("40,60")
        val baked = before.bakeExpression(1, PropRef.Location, "value + 10", current = floatArrayOf(40f, 60f))
        val keys = baked.locationKeys()
        // Continuity: applying must not jump — the +10 is relative to the
        // value at the apply instant, so the baked result stays at 40.
        assertEquals(40f, keys.first()[0])
        assertEquals(60f, keys.first()[1])
        assertEquals(40f, keys.last()[0])
        assertEquals(60f, keys.last()[1])
    }

    @Test fun applyingAnAbsoluteExpressionDoesNotMoveTheLayer() {
        val before = scene("40,60")
        val baked = before.bakeExpression(1, PropRef.Location, "100, 200", current = floatArrayOf(40f, 60f), at = 0.5f)
        val keys = baked.locationKeys()
        assertEquals(40f, keys.first()[0], 0.01f)
        assertEquals(60f, keys.first()[1], 0.01f)
        assertEquals(40f, keys.last()[0], 0.01f)
        assertEquals(60f, keys.last()[1], 0.01f)
    }

    @Test fun theLastKeyframeMatchesTheFirstForACyclicExpression() {
        val baked = scene("0,0").bakeExpression(1, PropRef.Location, "sin(t * 6.2831855) * 20", current = floatArrayOf(0f, 0f))
        val keys = baked.locationKeys()
        assertEquals(keys.first()[0], keys.last()[0], 0.05f)
    }

    @Test fun withoutACurrentValueItStartsFromThePlayheadNotTheFirstKey() {
        val before = Scene.parse(
            """
            <scene width="100" height="100" fps="30" totalTime="1000">
              <shape id="1" startTime="0" endTime="1000">
                <transform><location><kf t="0" v="0,0"/><kf t="1" v="100,100"/></location></transform>
              </shape>
            </scene>
            """.trimIndent(),
        )
        val keys = before.bakeExpression(1, PropRef.Location, "value", at = 0.5f).locationKeys()
        assertEquals(50f, keys.first()[0], 0.01f)
        assertEquals(50f, keys.first()[1], 0.01f)
        assertEquals(50f, keys.last()[0], 0.01f)
        assertEquals(50f, keys.last()[1], 0.01f)
    }

    @Test fun anExistingElementKeepsItsComponentCount() {
        val keys = scene("40,60").bakeExpression(1, PropRef.Location, "1, 2, 3", current = floatArrayOf(40f, 60f)).locationKeys()
        assertEquals(2, keys.first().size)
        // Continuity shift: constants bake relative to the apply instant.
        assertEquals(40f, keys.first()[0])
        assertEquals(60f, keys.first()[1])
    }
}
