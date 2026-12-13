package app.absentmotion.editor

import app.absentmotion.model.Pt
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class CameraRobustTest {
    private fun project(h: Homography, p: Pt): Pt {
        val den = h.h[6] * p.x + h.h[7] * p.y + 1.0
        return Pt(
            ((h.h[0] * p.x + h.h[1] * p.y + h.h[2]) / den).toFloat(),
            ((h.h[3] * p.x + h.h[4] * p.y + h.h[5]) / den).toFloat(),
        )
    }

    private fun error(h: Homography, from: List<Pt>, to: List<Pt>): Double =
        from.indices.map { i ->
            val q = project(h, from[i])
            hypot((q.x - to[i].x).toDouble(), (q.y - to[i].y).toDouble())
        }.average()

    @Test fun dropsOneSlippedPoint() {
        // Eight points under a mild perspective move; the last one slipped.
        val from = listOf(
            Pt(0.05f, 0.05f), Pt(0.45f, 0.08f), Pt(0.9f, 0.06f), Pt(0.08f, 0.5f),
            Pt(0.5f, 0.48f), Pt(0.92f, 0.52f), Pt(0.1f, 0.92f), Pt(0.88f, 0.9f),
        )
        val truth = Homography(doubleArrayOf(1.1, 0.08, 0.04, -0.05, 0.95, 0.03, 0.12, -0.06, 1.0))
        val to = from.mapIndexed { i, p ->
            val q = project(truth, p)
            if (i == from.lastIndex) Pt(q.x + 0.35f, q.y - 0.3f) else q
        }
        val plain = homography(from, to)
        val robust = homographyRobust(from, to)
        assertNotNull(plain)
        assertNotNull(robust)
        val cleanFrom = from.dropLast(1)
        val cleanTo = to.dropLast(1)
        assertTrue(
            "robust solve should fit the clean points better",
            error(robust!!, cleanFrom, cleanTo) < error(plain!!, cleanFrom, cleanTo),
        )
    }

    @Test fun keepsPlainSolveForFourPoints() {
        val from = listOf(Pt(0f, 0f), Pt(1f, 0f), Pt(1f, 1f), Pt(0f, 1f))
        val to = listOf(Pt(0.1f, 0.05f), Pt(1.05f, 0.02f), Pt(0.95f, 0.98f), Pt(0.02f, 1.02f))
        val robust = homographyRobust(from, to)
        assertNotNull(robust)
        assertTrue(error(robust!!, from, to) < 0.05)
    }
}
