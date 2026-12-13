package app.absentmotion.ui.home

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TikTokWebSummaryTest {
    @Test fun unwrapsEvaluateJavascriptString() {
        val summary = """{"width":1080,"height":1920,"duration":12.5,"cover":"https://example/cover.jpg","desc":"hello","author":"someone","streams":[{"bitrate":4500,"play":"https://example/v.mp4","w":1080,"h":1920}]}"""
        val parsed = parseWebSummary(JSONObject.quote(summary))
        assertNotNull(parsed)
        parsed!!
        assertEquals(1080, parsed.optInt("width"))
        assertEquals("someone", parsed.optString("author"))
        val streams = parsed.optJSONArray("streams")!!
        assertEquals(4500, streams.optJSONObject(0)!!.optInt("bitrate"))
        assertEquals("https://example/v.mp4", streams.optJSONObject(0)!!.optString("play"))
    }

    @Test fun emptyResultsStayNull() {
        assertNull(parseWebSummary(null))
        assertNull(parseWebSummary(""))
        assertNull(parseWebSummary("null"))
        assertNull(parseWebSummary("\"\""))
        assertNull(parseWebSummary("not json at all"))
    }

    @Test fun scrapeScriptReadsTheEmbeddedVideoData() {
        assertTrue(TIKTOK_SCRAPE_JS.contains("__UNIVERSAL_DATA_FOR_REHYDRATION__"))
        assertTrue(TIKTOK_SCRAPE_JS.contains("itemStruct"))
        assertTrue(TIKTOK_SCRAPE_JS.contains("bitrateInfo"))
        // Newer pages carry a single play address instead of bitrateInfo.
        assertTrue(TIKTOK_SCRAPE_JS.contains("playAddr"))
        // Original-lane items carry the direct PlayAddrStruct file instead.
        assertTrue(TIKTOK_SCRAPE_JS.contains("playAddrStruct"))
        assertTrue(TIKTOK_SCRAPE_JS.contains("encodedType"))
        assertTrue(TIKTOK_SCRAPE_JS.contains("DataSize"))
    }
}
