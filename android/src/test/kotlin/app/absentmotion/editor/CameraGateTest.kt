package app.absentmotion.editor

import app.absentmotion.model.Scene
import app.absentmotion.model.Pt
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraGateTest {
    private fun scene(): Scene = Scene(
        Scene.create("t", 1080, 1920, 30, 0).node.copy(children = listOf(
            XmlNode("camera", linkedMapOf("id" to "9", "startTime" to "0", "endTime" to "10000", "fov" to "60")),
        )),
    )

    private fun solve(steps: List<TrackStep>): Map<Int, CameraPose> {
        val s = scene()
        val camera = s.layer(9)!!
        return s.cameraTrack(camera, steps, 1000, 1000, toScene = { _, p -> p }, base = cameraBase(camera), baseZoom = 1000f)
    }

    private val from = listOf(Pt(0.1f, 0.1f), Pt(0.9f, 0.12f), Pt(0.88f, 0.9f), Pt(0.12f, 0.88f))

    private fun shift(dx: Float) = from.map { Pt(it.x + dx, it.y) }

    @Test fun aFrameWhereAPointLeftTheGroupWritesNoCameraMove() {
        val moved = shift(0.02f)
        val slipped = moved.toMutableList().also { it[3] = Pt(0.4f, 0.4f) }
        val poses = solve(listOf(TrackStep(0, from, 1f), TrackStep(1, moved, 1f), TrackStep(2, slipped, 0.75f), TrackStep(3, moved, 1f)))
        assertTrue("frame 2 has a point off the group", 2 !in poses)
        assertTrue("clean frames still solve", 1 in poses && 3 in poses)
    }

    @Test fun aNonPlanarSceneKeepsTheSimilarityPoseWithoutPerspective() {
        val warped = from.mapIndexed { i, p -> Pt(p.x + 0.02f * (i + 1), p.y + 0.03f * i) }
        val poses = solve(listOf(TrackStep(0, from, 1f), TrackStep(1, warped, 1f)))
        assertTrue("the frame is still tracked", 1 in poses)
        assertEquals("a loose fit falls back to a flat tilt", 0f, poses.getValue(1).tiltY, 0.001f)
    }

    @Test fun aLowConfidenceFrameIsLeftOut() {
        val moved = shift(0.02f)
        val poses = solve(listOf(TrackStep(0, from, 1f), TrackStep(1, moved, 0.5f), TrackStep(2, moved, 1f)))
        assertTrue(1 !in poses)
    }

    @Test fun pointsAreNormalisedAgainstTheFrameSize() {
        val s = scene()
        val camera = s.layer(9)!!
        val wide = s.cameraTrack(camera, listOf(TrackStep(0, from, 1f), TrackStep(1, shift(0.02f), 1f)), 3840, 2160, toScene = { _, p -> p }, base = cameraBase(camera), baseZoom = 1000f)
        val small = solve(listOf(TrackStep(0, from, 1f), TrackStep(1, shift(0.02f), 1f)))
        assertEquals(small.keys, wide.keys)
    }
}
