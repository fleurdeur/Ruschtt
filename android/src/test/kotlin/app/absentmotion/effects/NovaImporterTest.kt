package app.absentmotion.effects

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NovaImporterTest {

    private fun convert(xml: String): JSONObject = NovaImporter.convert(xml.toByteArray()).getOrThrow()

    @Test fun simpleEffectTranslatesToSchnittShader() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <effect id="nova.effect.aefill" name="Fill (AE)" name-en="Fill (AE)" desc-en="Paints one colour." category="color">
              <params>
                <texture id="inputImg" src="content" />
                <color id="color" label="Color" default="#FF0000" />
                <switch id="invert" label="Invert" default="false" />
                <slider id="opacity" label="Opacity" default="1.0" min="0.0" max="1.0" step="0.01" />
              </params>
              <shader><![CDATA[
                void main() {
                    vec2 px = floor(acScreenNorm * acResolution);
                    float a = texture(inputImg, (px + 0.5) / acResolution).a;
                    if (invert) a = 1.0 - a;
                    fragColor = vec4(color.rgb, a * clamp(opacity, 0.0, 1.0));
                }
              ]]></shader>
            </effect>
        """.trimIndent()
        val def = convert(xml)
        assertEquals("aefill", def.optString("id"))
        assertEquals("color", def.optString("category"))
        val sksl = def.optString("sksl")
        assertTrue(sksl.contains("half4 main(float2 coord)"))
        assertTrue(sksl.contains("image.eval"))
        assertTrue(sksl.contains("uniform float4 color;"))
        assertTrue(sksl.contains("uniform float invert;"))
        assertTrue(sksl, sksl.contains("invert > 0.5"))
        assertTrue(!sksl.contains("fragColor"))
        assertTrue(!sksl.contains("acScreenNorm"))
        val color = def.getJSONArray("params").let { arr -> (0 until arr.length()).map { arr.getJSONObject(it) }.first { it.optString("id") == "color" } }
        assertEquals("#ff0000ff", color.optString("default"))
    }

    @Test fun selectorWithChildChoicesConverts() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <effect id="nova.effect.aetest" name="Test" category="blur">
              <params>
                <texture id="inputImg" src="content" />
                <selector id="axis" style="dropdown" default="1" label="Direction">
                  <choice label="Horizontal" value="0" />
                  <choice label="Vertical" value="1" />
                </selector>
              </params>
              <shader><![CDATA[void main() { fragColor = texture(inputImg, acScreenNorm); }]]></shader>
            </effect>
        """.trimIndent()
        val def = convert(xml)
        val axis = def.getJSONArray("params").let { arr -> (0 until arr.length()).map { arr.getJSONObject(it) }.single() }
        assertEquals("choice", axis.optString("type"))
        assertEquals(2, axis.getJSONArray("options").length())
        assertEquals(1, axis.optInt("default"))
    }

    @Test fun multipassEffectBecomesStagedPasses() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <effect id="nova.effect.aedropshadow" name="Drop Shadow" category="blur">
              <params>
                <texture id="inputImg" src="content" />
                <texture id="dsA" src="buffer" margin="256" />
                <texture id="dsB" src="buffer" margin="256" />
                <slider id="softness" label="Softness" default="5.0" min="0.0" max="100.0" />
              </params>
              <passes>
                <pass target="dsA" skipIfZero="softness" />
                <pass target="dsB" skipIfZero="softness" />
                <pass target="dsA" skipIfZero="softness" />
                <pass />
              </passes>
              <shader><![CDATA[
                void main() {
                    if (acPass < 3) { fragColor = texture(inputImg, acScreenNorm); }
                    else { fragColor = texture(dsA, acScreenNorm); }
                }
              ]]></shader>
            </effect>
        """.trimIndent()
        val def = convert(xml)
        val passes = def.getJSONArray("passes")
        assertEquals(3, passes.length())
        assertEquals("dsA", passes.getJSONObject(0).optString("target"))
        assertEquals("softness", passes.getJSONObject(0).optString("when"))
        assertTrue(passes.getJSONObject(0).optString("sksl").contains("uniform shader dsA;") || passes.getJSONObject(1).optString("sksl").contains("dsB"))
        assertTrue(def.optString("sksl").contains("3"))
    }

    @Test fun stageEffectsWithShadersConvertAndNakedStagesAreRefused() {
        val withShader = """
            <?xml version="1.0" encoding="utf-8"?>
            <effect id="nova.effect.x" name="X" category="other" stage="screen">
              <params><texture id="inputImg" src="content" /></params>
              <shader><![CDATA[void main() { fragColor = texture(inputImg, acScreenNorm) * 1.1; }]]></shader>
            </effect>
        """.trimIndent()
        // A stage attribute alone does not block conversion when the effect
        // carries its own shader; only shader-less native stages refuse.
        assertTrue(NovaImporter.convert(withShader.toByteArray()).isSuccess)
        val naked = """
            <?xml version="1.0" encoding="utf-8"?>
            <effect id="nova.effect.y" name="Y" category="other" stage="screen">
              <params><texture id="inputImg" src="content" /></params>
            </effect>
        """.trimIndent()
        val nakedResult = NovaImporter.convert(naked.toByteArray())
        assertTrue(nakedResult.isFailure)
        assertTrue(nakedResult.exceptionOrNull()!!.message!!.contains("stage"))
    }

    @Test fun nativeStageHandlersGenerateRealShaders() {
        fun staged(id: String, stage: String, looks: String? = null, params: String): JSONObject {
            val looksAttr = looks?.let { " looks=\"$it\"" } ?: ""
            return convert("""
                <?xml version="1.0" encoding="utf-8"?>
                <effect id="$id" name="X" category="other" stage="$stage"$looksAttr>
                  <params><texture id="inputImg" src="content" />$params</params>
                  <shader><![CDATA[void main() { fragColor = texture(inputImg, acScreenNorm); }]]></shader>
                </effect>
            """.trimIndent())
        }
        // Magic Bullet Looks Exposure: gain 2^stops.
        val expo = staged("nova.effect.mblooks.exposure", "mblooks", "expo", """<slider id="stops" default="0" min="-5" max="5" />""")
        assertTrue(expo.optString("sksl").contains("pow(2.0, stops)"))
        assertTrue(expo.optString("sksl").contains("uniform float stops;"))
        // Alight Motion legacy Blink: alpha blinks on time*freq.
        val blink = staged("nova.effect.am-blink-legacy", "transform", null, """<spinner id="freq" default="2.0" min="0.1" max="16.0" />""")
        assertTrue(blink.optString("sksl").contains("fract(time * freq)"))
        assertTrue(blink.optString("sksl").contains("uniform float time;"))
        // Sapphire Warp Waves recipe.
        val waves = staged("nova.effect.swarpwaves", "warpbubble", null,
            """<slider id="amplitude" default="0.1" /><slider id="frequency" default="8" /><slider id="angle" default="-45" /><slider id="displaceAngle" default="-90" /><slider id="phaseStart" default="0" /><slider id="phaseSpeed" default="0" /><slider id="zDist" default="1" />""")
        assertTrue(waves.optString("sksl").contains("sin(frequency * dot(coord, dirv) * zDist - fase)"))
        // Sapphire Distort RGB gradient field.
        val rgb = staged("nova.effect.sdistortrgb", "distortrgb", null,
            """<slider id="amount" default="1" /><slider id="blurLens" default="96" /><slider id="rotateWarpDir" default="0" /><slider id="warpRed" default="0.5" /><slider id="warpGreen" default="0.75" /><slider id="warpBlue" default="1" /><slider id="amountRelX" default="1" /><slider id="amountRelY" default="1" /><selector id="wrapX" default="2"><choice label="No" /><choice label="Tile" /><choice label="Reflect" /></selector><selector id="wrapY" default="2"><choice label="No" /><choice label="Tile" /><choice label="Reflect" /></selector>""")
        assertTrue(rgb.optString("sksl").contains("gradField(coord, amount)"))
        assertTrue(rgb.optString("sksl").contains("warpRed"))
    }

    @Test fun nativeStagesWithoutHandlersAreRefusedHonestly() {
        fun refused(id: String, stage: String, looks: String? = null): String {
            val looksAttr = looks?.let { " looks=\"$it\"" } ?: ""
            val xml = """
                <?xml version="1.0" encoding="utf-8"?>
                <effect id="$id" name="X" category="other" stage="$stage"$looksAttr>
                  <params><texture id="inputImg" src="content" /><slider id="amount" default="1" /></params>
                  <shader><![CDATA[void main() { fragColor = texture(inputImg, acScreenNorm); }]]></shader>
                </effect>
            """.trimIndent()
            val result = NovaImporter.convert(xml.toByteArray())
            assertTrue(result.isFailure)
            return result.exceptionOrNull()!!.message!!
        }
        // 3D native stage, temporal stage, unimplemented look and bounds-only stage.
        assertTrue(refused("nova.effect.ae-card-dance", "carddance").contains("passthrough:native:carddance"))
        assertTrue(refused("nova.effect.rsmb", "rsmb").contains("passthrough:temporal:rsmb"))
        assertTrue(refused("nova.effect.mblooks.fourwaycolor", "mblooks", "4way").contains("passthrough:mblooks:4way"))
        assertTrue(refused("nova.effect.expandirbordas", "growbounds").contains("passthrough:bounds"))
    }
}
