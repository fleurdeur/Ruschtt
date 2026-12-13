package app.absentmotion.ui.home

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TikTokFileDataTest {

    @Test fun originalLaneParsesPlayAddrStructAndFlags() {
        val video = JSONObject(
            """
            {
              "definition": "1080p",
              "ratio": "1080p",
              "encodedType": "original",
              "videoQuality": "original",
              "codecType": "hevc",
              "bitrate": 13243495,
              "size": "21911363",
              "VQScore": "0",
              "volumeInfo": {},
              "width": 1080,
              "height": 1920,
              "bitrateInfo": [],
              "bitrateAudioInfo": [],
              "playAddrStruct": {
                "DataSize": "21911363",
                "FileHash": "24d52f10436849105fe7f6cfcdd524e9",
                "Height": 1920,
                "Width": 1080,
                "UrlKey": "v14025g50000dc9me2fog65rgg30rqdg_hevc_1080p_13243495",
                "UrlList": ["https://example/original.mp4"]
              }
            }
            """.trimIndent(),
        )
        val data = parseTikTokVideoData(video)
        assertTrue(data.isOriginal)
        assertEquals("original", data.lane)
        assertEquals("1080p", data.definition)
        assertEquals("hevc", data.codecType)
        assertEquals(13243495, data.bitrate)
        assertEquals(21911363L, data.size)
        assertEquals("https://example/original.mp4", data.primaryPlay)
        assertEquals("24d52f10436849105fe7f6cfcdd524e9", data.primaryHash)
        assertEquals(21911363L, data.primarySize)
        assertEquals(1080, data.primaryWidth)
        assertEquals(1920, data.primaryHeight)
        assertTrue(data.rungs.isEmpty())
        assertFalse(data.hasVolume)
    }

    @Test fun ladderParsesGearsVolumeAndAudioRungs() {
        val video = JSONObject(
            """
            {
              "definition": "540p",
              "encodedType": "normal",
              "codecType": "h264",
              "width": 1024,
              "height": 576,
              "duration": 343,
              "VQScore": 70.81,
              "volumeInfo": {"Loudness": -9.2, "Peak": 1},
              "bitrateInfo": [
                {"GearName": "lower_540_0", "CodecType": "h264", "Bitrate": 748894,
                 "PlayAddr": {"UrlList": ["https://example/540.mp4"], "Width": 1024, "Height": 576,
                              "FileHash": "bff377470e2f3447c39325113a1579a6", "DataSize": "32146307"}},
                {"GearName": "adapt_lower_720_1", "CodecType": "hevc", "Bitrate": 688423,
                 "PlayAddr": {"UrlList": ["https://example/720.mp4"], "Width": 1280, "Height": 720,
                              "DataSize": "19763839"}}
              ],
              "bitrateAudioInfo": [
                {"CodecType": "aac", "Bitrate": 33078},
                {"CodecType": "aac", "Bitrate": 64993}
              ]
            }
            """.trimIndent(),
        )
        val data = parseTikTokVideoData(video)
        assertFalse(data.isOriginal)
        assertEquals("ladder", data.lane)
        assertEquals(2, data.rungs.size)
        assertEquals("lower_540_0", data.rungs[0].gear)
        assertEquals(1024, data.rungs[0].width)
        assertEquals("bff377470e2f3447c39325113a1579a6", data.rungs[0].fileHash)
        assertEquals(32146307L, data.rungs[0].dataSize)
        // Actual averages come from DataSize*duration; declared Bitrate is a
        // cap (HEVC 720p declares 688k but really averages ~461k).
        assertTrue(data.rungs[0].actualBitrate in 749000..751000)
        assertTrue(data.rungs[1].actualBitrate in 460000..462000)
        assertTrue(data.rungs[1].effectiveBitrate < 500000)
        // Top rung = most pixels, even above the reported default dimensions.
        assertEquals("https://example/720.mp4", data.primaryPlay)
        assertEquals("adapt_lower_720_1", data.primaryGear)
        assertEquals(1280, data.primaryWidth)
        assertTrue(data.primaryActualBitrate in 460000..462000)
        assertEquals(2, data.audioRungs.size)
        assertEquals(33078, data.audioRungs[0].second)
        assertTrue(data.hasVolume)
        assertEquals(-9.2, data.volumeLoudness, 0.001)
        assertEquals("70.81", data.vqScore)
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(0, out.size)
        buf.position(4)
        buf.put(type.toByteArray(Charsets.US_ASCII))
        buf.position(8)
        buf.put(payload)
        return out
    }

    private fun ftyp(major: String): ByteArray {
        val payload = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN).apply {
            position(0); put(major.toByteArray(Charsets.US_ASCII))
            putInt(4, 512)
            position(8); put(major.toByteArray(Charsets.US_ASCII))
        }.array()
        return box("ftyp", payload)
    }

    @Test fun urlKeyEncodesCodecHeightAndBitrate() {
        val parts = parseTikUrlKey("v14025g50000dc9me2fog65rgg30rqdg_hevc_1080p_13243495")
        assertNotNull(parts)
        assertEquals("hevc", parts!!.first)
        assertEquals(1080, parts.second)
        assertEquals(13243495, parts.third)
        val video = JSONObject(
            """
            {"duration": 20, "bitrateInfo": [
              {"GearName": "x", "PlayAddr": {"UrlList": ["https://example/v.mp4"],
               "UrlKey": "v1c2_h264_1080p_22611057"}}
            ]}
            """.trimIndent(),
        )
        val rung = parseTikTokVideoData(video).rungs.single()
        assertEquals("h264", rung.codec)
        assertEquals(1080, rung.height)
        assertEquals(22611057, rung.bitrate)
    }

    @Test fun headScanReadsFaststartQtHevcLayout() {
        val moovPayload = "xxhvc1xxxxmp4a Lavf58.76.100".toByteArray(Charsets.US_ASCII)
        val bytes = ftyp("qt  ") + box("moov", moovPayload) + box("free", ByteArray(0)) + box("mdat", ByteArray(64))
        val traits = scanMp4HeadTraits(bytes)
        assertEquals("qt  ", traits.ftypMajor)
        assertEquals(512, traits.ftypMinor)
        assertTrue(traits.moovFirst)
        assertTrue(traits.hasFree)
        assertFalse(traits.fragmented)
        assertFalse(traits.hasBtrt)
        assertEquals("hvc1", traits.videoTag)
        assertTrue(traits.hasMp4a)
        assertEquals("Lavf58.76.100", traits.encoderTag)
    }

    @Test fun headScanDetectsFragmentedAndBtrt() {
        val moovPayload = "xxavc1xxbtrt".toByteArray(Charsets.US_ASCII)
        val bytes = ftyp("isom") + box("moov", moovPayload) + box("moof", ByteArray(16)) + box("mdat", ByteArray(32))
        val traits = scanMp4HeadTraits(bytes)
        assertEquals("isom", traits.ftypMajor)
        assertTrue(traits.fragmented)
        assertTrue(traits.hasBtrt)
        assertEquals("avc1", traits.videoTag)
    }

    @Test fun fingerprintRoundTripsAndSummarizes() {
        val fp = TikTokFingerprint(
            lane = "original", definition = "1080p", codec = "hevc", gear = "",
            width = 1080, height = 1920, fps = 59.9, kbps = 13243,
            gopSeconds = 0.5, moovFirst = true, fragmented = false,
            ftypMajor = "qt  ", hashVerified = true,
            encoderTag = "Lavf58.76.100", urlKey = "v_hevc_1080p_13243495", updatedAt = 123L,
        )
        val parsed = parseTikTokFingerprint(fp.toJson())
        assertNotNull(parsed)
        assertEquals("original", parsed!!.lane)
        assertEquals(1080, parsed.width)
        assertEquals(0.5, parsed.gopSeconds, 0.001)
        assertTrue(parsed.hashVerified)
        assertEquals("Lavf58.76.100", parsed.encoderTag)
        assertEquals("v_hevc_1080p_13243495", parsed.urlKey)
        val summary = parsed.summary()
        assertTrue(summary, summary.contains("original passthrough"))
        assertTrue(summary, summary.contains("GOP 0.5s"))
        assertTrue(summary, summary.contains("Lavf58.76.100"))
        assertTrue(summary, summary.contains("hash verified"))
    }

    @Test fun hevcPlatformShapedFilesSkipTranscode() {
        assertTrue(isHevcPassthroughShaped("video/hevc", 1080, 1920, 59.9, 0))
        // Resolution always follows the original: 4K HEVC passes through too.
        assertTrue(isHevcPassthroughShaped("video/hevc", 2160, 3840, 59.9, 0))
        assertTrue(isHevcPassthroughShaped("video/hevc", 1080, 1920, 120.0, 0))
        assertFalse(isHevcPassthroughShaped("video/hevc", 1080, 1920, 150.0, 0))
        assertFalse(isHevcPassthroughShaped("video/hevc", 1080, 1920, 59.9, 90))
        assertFalse(isHevcPassthroughShaped("video/avc", 1080, 1920, 59.9, 0))

        fun needs(
            mime: String, w: Int, h: Int, fps: Double, boost: Boolean = false,
            portraitLimit: Int = 7680, audioMime: String = "audio/mp4a-latm",
        ): Boolean {
            val pass = isHevcPassthroughShaped(mime, w, h, fps, 0)
            return tikTokNeedsTranscode(mime, w, h, fps, 0, boost, portraitLimit, null, null, audioMime, pass)
        }

        assertFalse(needs("video/hevc", 1080, 1920, 59.9))
        assertFalse(needs("video/hevc", 2160, 3840, 59.9))
        assertTrue(needs("video/hevc", 1080, 1920, 59.9, boost = true))
        assertFalse(needs("video/avc", 1080, 1920, 60.0))
        assertTrue(needs("video/avc", 1080, 1920, 60.0, boost = true))
        assertTrue(needs("video/avc", 720, 1280, 30.0, portraitLimit = 1920).not())
        assertTrue(needs("video/avc", 1080, 3840, 30.0, portraitLimit = 1920))
        assertTrue(needs("video/avc", 1080, 1920, 60.0, audioMime = "audio/opus"))
        assertFalse(needs("video/avc", 1080, 1920, 60.0, audioMime = ""))
    }

    @Test fun transcodeTargetKeepsOriginalResolution() {
        // Direct/private lane: native size, even a tall phone frame.
        assertEquals(1080 to 2400, tikTokTranscodeTargetSize(1080, 2400, 7680))
        assertEquals(3840 to 2160, tikTokTranscodeTargetSize(3840, 2160, 7680))
        // Draft lane cap only trims past the portrait limit, keeping aspect.
        assertEquals(864 to 1920, tikTokTranscodeTargetSize(1080, 2400, 1920))
        assertEquals(1080 to 1920, tikTokTranscodeTargetSize(1080, 1920, 1920))
        // 8K long-edge ceiling.
        assertEquals(7680 to 4050, tikTokTranscodeTargetSize(8192, 4320, 7680))
    }

    @Test fun serverProfileParsesWorkerJsonAndSeed() {
        val parsed = parseTikTokServerProfile(
            """
            {"version":1,"source":"community","samples":42,"updatedAt":123,
             "encoderTag":"Lavf58.76.100","ftypMajor":"isom","ftypCompat":["isom","iso2","avc1","mp41"],
             "moovFirst":true,"hasFree":true,"noBtrt":true,
             "originalLane":{"observed":true,"samples":7},
             "ladderTop":{"gear":"adapt_lower_720_1","codec":"hevc","width":1280,"height":720,"actualKbps":461},
             "audioKbps":65}
            """.trimIndent(),
        )
        assertNotNull(parsed)
        assertEquals("Lavf58.76.100", parsed!!.encoderTag)
        assertEquals("isom", parsed.ftypMajor)
        assertEquals(listOf("isom", "iso2", "avc1", "mp41"), parsed.ftypCompat)
        assertEquals(42, parsed.samples)
        assertEquals(7, parsed.originalSamples)
        assertEquals(1280, parsed.ladderWidth)
        assertEquals(461, parsed.ladderKbps)
        assertEquals("Lavf58.76.100", TikTokServerProfile.SEED.encoderTag)
        assertEquals("adapt_lower_720_1", TikTokServerProfile.SEED.ladderGear)
    }

    @Test fun reportJsonCarriesOnlyAnonymizedSpecs() {
        val data = TikTokFileData(
            encodedType = "normal", codecType = "hevc", definition = "540p",
            primaryGear = "adapt_lower_720_1", urlKey = "v_hevc_720p_688423",
        )
        val traits = TikFileTraits(
            ftypMajor = "isom", compatBrands = "isom iso2 avc1 mp41", moovFirst = false,
            fragmented = true, encoderTag = "Lavf58.76.100", audioBitrate = 65000,
        )
        val o = JSONObject(buildTikTokReportJson(data, traits, 1280, 720, 30.0, 461, 343.0, "upload"))
        assertEquals("ladder", o.optString("lane"))
        assertEquals("hevc", o.optString("codec"))
        assertEquals("adapt_lower_720_1", o.optString("gear"))
        assertEquals(461, o.optInt("kbps"))
        assertEquals(343.0, o.optDouble("durationSec"), 0.001)
        assertEquals("Lavf58.76.100", o.optString("encoderTag"))
        assertEquals(65, o.optInt("audioKbps"))
        assertEquals("upload", o.optString("source"))
        // No URLs or account data ever leave the device in a report.
        assertFalse(o.has("primaryPlay"))
        assertFalse(o.has("url"))
    }

    @Test fun bitrateKbpsOfUsesKbpsNotBps() {
        // Screenshot regression: a 1072x1072, 16s upload at 10,617,716 bps
        // displayed as "10617716 kbps" (bare bps passed as kbps).
        assertEquals(10617, bitrateKbpsOf(21_235_432L, 16_000L))
        assertEquals(460, bitrateKbpsOf(19_786_893L, 343_400L))
        assertEquals(0, bitrateKbpsOf(0L, 16_000L))
        assertEquals(0, bitrateKbpsOf(21_235_432L, 0L))
    }

    @Test fun aspectBucketsReduceByGcd() {
        assertEquals("9:16", tikTokAspectBucket(1080, 1920))
        assertEquals("1:1", tikTokAspectBucket(1072, 1072))
        assertEquals("16:9", tikTokAspectBucket(1024, 576))
        assertEquals("", tikTokAspectBucket(0, 1920))
    }

    @Test fun aspectAdvisoryWarnsOnlyForUnseenOriginalAspects() {
        // Measured passthroughs are all 9:16; the square screenshot upload
        // was laddered to lower_540_0 despite 16s duration + 10.6 Mbps.
        val square = tikTokAspectAdvisory(1072, 1072, listOf("9:16"), listOf("1:1"))
        assertTrue(square, square.contains("1:1"))
        assertTrue(square, square.contains("never been observed"))
        assertTrue(square, square.contains("laddered before"))
        // A 9:16 source matches the observed originals: no warning.
        assertEquals("", tikTokAspectAdvisory(1080, 1920, listOf("9:16"), listOf("16:9")))
        // No profile data yet: stay silent rather than guessing.
        assertEquals("", tikTokAspectAdvisory(1072, 1072, emptyList(), listOf("1:1")))
        // Seed profile carries the measured buckets.
        assertEquals(listOf("9:16"), TikTokServerProfile.SEED.originalAspects)
    }

    @Test fun serverProfileParsesAspectBuckets() {
        val parsed = parseTikTokServerProfile(
            """
            {"encoderTag":"Lavf58.76.100","ftypMajor":"isom",
             "originalAspects":["9:16"],"ladderAspects":["1:1","16:9"]}
            """.trimIndent(),
        )
        assertNotNull(parsed)
        assertEquals(listOf("9:16"), parsed!!.originalAspects)
        assertEquals(listOf("1:1", "16:9"), parsed.ladderAspects)
        // Object-form buckets (future worker format) parse too.
        val objForm = parseTikTokServerProfile(
            """
            {"encoderTag":"Lavf58.76.100","ftypMajor":"isom",
             "originalAspects":[{"aspect":"9:16","samples":3}]}
            """.trimIndent(),
        )
        assertEquals(listOf("9:16"), objForm!!.originalAspects)
    }

    @Test fun patchLayoutFollowsProfileConsensus() {
        // Default (moov-first + free): ftyp24 + moov1000 + free8 + hdr8.
        val fast = mp4PatchLayout(24, 1000, 5000L, 8, hasFree = true, moovFirst = true, oldMdatPayloadOffset = 40L)
        assertEquals(24L, fast.moovOffset)
        assertEquals(1040L, fast.mdatPayloadOffset)
        assertEquals(1000L, fast.delta)
        // Moov-last (the Zilem-delivered shape): ftyp24 + free8 + hdr8, moov after mdat.
        val last = mp4PatchLayout(24, 1000, 5000L, 8, hasFree = true, moovFirst = false, oldMdatPayloadOffset = 40L)
        assertEquals(40L, last.mdatPayloadOffset)
        assertEquals(5040L, last.moovOffset)
        assertEquals(0L, last.delta)
        // No free box, moov-first.
        val bare = mp4PatchLayout(24, 1000, 5000L, 8, hasFree = false, moovFirst = true, oldMdatPayloadOffset = 40L)
        assertEquals(1032L, bare.mdatPayloadOffset)
        assertEquals(992L, bare.delta)
    }

    private fun probe(
        mime: String = "video/avc",
        width: Int = 1080,
        height: Int = 1920,
        fps: Double = 30.0,
        profile: Int = android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
        keyGapSec: Double = 1.0,
        audioBitrateKbps: Int = 192,
    ) = TikProbeFull(
        durationMs = 60_000, width = width, height = height, fps = fps, mime = mime,
        audioMime = "audio/mp4a-latm", audioSampleRate = 48_000, audioChannels = 2,
        videoProfile = profile, colorStandard = 1, colorTransfer = 13, colorRange = 2,
        keyGapSec = keyGapSec, audioBitrateKbps = audioBitrateKbps,
    )

    private fun check(p: TikProbeFull, bytes: Long, moovFirst: Boolean = true, expectMoovFirst: Boolean = true, transcoded: Boolean = true) =
        tikTokSpecCheck(p, bytes, moovFirst, expectMoovFirst, 1920, transcoded)

    @Test fun specCheckPassesCompliantTranscode() {
        val results = check(probe(), bytes = 120_000_000L)
        assertEquals(emptyList<String>(), results.filter { it.hard && !it.ok }.map { it.name })
        assertTrue(results.all { it.ok || !it.hard })
    }

    @Test fun specCheckFailsStarvedBitrate() {
        val results = check(probe(), bytes = 15_000_000L)
        val density = results.single { it.name == "Bitrate density" }
        assertFalse(density.ok)
        assertTrue(density.hard)
    }

    @Test fun specCheckHevcPassthroughAndWrongCodec() {
        val hevc = check(probe(mime = "video/hevc"), bytes = 120_000_000L, transcoded = false)
        assertTrue(hevc.single { it.name == "Video codec" }.ok)
        val webm = check(probe(mime = "video/webm"), bytes = 120_000_000L)
        val codec = webm.single { it.name == "Video codec" }
        assertFalse(codec.ok)
        assertTrue(codec.hard)
    }

    @Test fun specCheckKeyframeGapAndContainer() {
        val gap = check(probe(keyGapSec = 4.0), bytes = 120_000_000L)
        val kg = gap.single { it.name == "Keyframe interval" }
        assertFalse(kg.ok)
        assertTrue(kg.hard)
        val container = check(probe(), bytes = 120_000_000L, moovFirst = false)
        val cont = container.single { it.name == "Container faststart" }
        assertFalse(cont.ok)
        assertTrue(cont.hard)
    }

    @Test fun scrapeScriptReadsOriginalLaneFields() {
        assertTrue(TIKTOK_SCRAPE_JS.contains("playAddrStruct"))
        assertTrue(TIKTOK_SCRAPE_JS.contains("encodedType"))
        assertTrue(TIKTOK_SCRAPE_JS.contains("FileHash"))
        assertTrue(TIKTOK_SCRAPE_JS.contains("volumeInfo"))
        assertTrue(TIKTOK_SCRAPE_JS.contains("bitrateAudioInfo"))
    }
}
