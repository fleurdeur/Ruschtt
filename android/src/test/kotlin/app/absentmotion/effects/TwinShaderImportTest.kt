package app.absentmotion.effects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Twin-format (GLSL ES 3.00) effect XML: slider/color/point/switch/selector
 * params plus a single-pass shader using texture()/fragColor and the
 * acProgress/acAspect built-ins. Import must produce a usable SKSL effect
 * instead of dropping the dialect-specific params or leaking GLSL through.
 */
class TwinShaderImportTest {
    private val xml = """<effect id="com.example.twinglow" name="Nome PT" name-en="Glow EN" desc="descricao" desc-en="Glow description">
  <params>
    <texture id="inputImg" src="content" />
    <slider id="forca" label="Forca" label-en="Strength" default="0.7" min="0" max="1" step="0.01" />
    <color id="tom" label="Cor" label-en="Color" default="#FFFFC24B" />
    <point id="centro" label="Centro" label-en="Center" defaultX="0.25" defaultY="0.75" />
    <switch id="animar" label="Animar" label-en="Animate" default="true" />
    <selector id="modo" label="Modo" label-en="Mode" default="1" options="Add|Screen|Multiply" />
  </params>
  <shader><![CDATA[
void main() {
    vec4 cor = texture(inputImg, acScreenNorm);
    float p = acProgress;
    float a = acAspect;
    cor.rgb *= (1.0 + forca * p) * a;
    fragColor = cor;
}
  ]]></shader>
</effect>"""

    @Test fun parsesParamsAndLabels() {
        val def = AmEffectImporter.parse(xml)
        assertNotNull(def)
        def!!
        assertEquals("Glow EN", def.name)
        val byId = def.params.associateBy { it.id }
        assertEquals("Strength", byId.getValue("forca").label)
        assertEquals(listOf(0.25f, 0.75f), byId.getValue("centro").default.split(',').map { it.toFloat() })
        assertTrue(byId.getValue("animar").default == "true")
        val modo = byId.getValue("modo")
        assertEquals(listOf("Add", "Screen", "Multiply"), modo.options)
        assertEquals(1f, modo.default.toFloat(), 1e-6f)
    }

    @Test fun shaderBecomesSkslWithoutLeakingGlsl() {
        val def = AmEffectImporter.parse(xml)
        assertNotNull(def)
        val sksl = def!!.sksl.orEmpty()
        assertTrue("shader should sample the layer content", sksl.contains("image.eval"))
        assertTrue(sksl.contains("return"))
        assertFalse(sksl.contains("fragColor"))
        assertFalse(sksl.contains("texture("))
        assertFalse(sksl.contains("acProgress"))
        assertTrue(sksl.contains("amTime"))
    }
}
