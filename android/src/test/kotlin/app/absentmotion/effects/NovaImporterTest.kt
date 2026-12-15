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
}
