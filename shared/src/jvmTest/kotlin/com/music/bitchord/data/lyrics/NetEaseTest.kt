package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * NetEase, tested against the answers music.163.com gave on Dec 13 2026,
 * trimmed to a few songs or lines each and to the fields that are read. The
 * shapes are its own, not what anyone documented, so a renamed field should
 * fail here rather than in the player.
 */
class NetEaseTest {

    private fun songs(json: String): List<NetEase.Song> =
        lyricsJson.decodeFromString<NetEase.SearchResponse>(json).result!!.songs!!

    // ---- Search -------------------------------------------------------------

    /** `GET https://music.163.com/api/search/get?s=golden%20hour%20JVKE&type=1&limit=10` */
    private val goldenHourSearch = """
        {"result":{"songs":[
        {"id":1958557540,"name":"golden hour","artists":[{"name":"JVKE","alias":[]}],"duration":209259,"alias":[]},
        {"id":2009517742,"name":"golden hour (Carta Remix)","artists":[{"name":"JVKE","alias":[]},{"name":"CARTA","alias":[]}],"duration":169523,"alias":[]},
        {"id":2001714088,"name":"golden hour (DEKKO Remix)","artists":[{"name":"JVKE","alias":[]},{"name":"DEKKO","alias":[]}],"duration":209021,"alias":[]},
        {"id":2027152634,"name":"golden hour (Orchestral Version)","artists":[{"name":"JVKE","alias":[]}],"duration":211223,"alias":[]}
        ],"hasMore":true},"code":200}
    """.trimIndent()

    /**
     * `GET https://music.163.com/api/search/get?s=晴天 周杰伦&type=1&limit=10`.
     * Jay Chou's own recording isn't among the hits at all, only covers.
     */
    private val sunnyDaySearch = """
        {"result":{"songs":[
        {"id":2668397359,"name":"晴天 (原唱 周杰伦)","artists":[{"name":"RyaVocal","alias":[]}],"duration":270738,"alias":[]},
        {"id":3440441479,"name":"晴天","artists":[{"name":"Jay","alias":[]}],"duration":112373,"alias":[]},
        {"id":3465688742,"name":"晴天","artists":[{"name":"Lucky小爱","alias":[]}],"duration":278961,"alias":[]},
        {"id":3387884162,"name":"晴天","artists":[{"name":"DJ阿哲","alias":[]}],"duration":289044,"alias":["DJ版"]}
        ],"hasMore":true},"code":200}
    """.trimIndent()

    /** `GET https://music.163.com/api/search/get?s=Kesariya%20Arijit%20Singh&type=1&limit=10` */
    private val kesariyaSearch = """
        {"result":{"songs":[
        {"id":2047898683,"name":"Kesariya","artists":[{"name":"Pritam","alias":[]},{"name":"Arijit Singh","alias":[]},{"name":"Amitabh Bhattacharya","alias":[]}],"duration":268213,"alias":[]},
        {"id":2149967612,"name":"Kesariya (From \"Brahmastra\")","artists":[{"name":"Pritam","alias":[]},{"name":"Arijit Singh","alias":[]},{"name":"Amitabh Bhattacharya","alias":[]}],"duration":268213,"alias":[]},
        {"id":2013749453,"name":"Kesariya (Lost Frequencies Remix)","artists":[{"name":"Pritam","alias":[]},{"name":"Arijit Singh","alias":[]},{"name":"Lost Frequencies","alias":[]}],"duration":257230,"alias":[]}
        ],"hasMore":true},"code":200}
    """.trimIndent()

    /** `GET https://music.163.com/api/search/get?s=アイドル YOASOBI&type=1&limit=10` */
    private val idolSearch = """
        {"result":{"songs":[
        {"id":2034742057,"name":"アイドル","artists":[{"name":"YOASOBI","alias":[]}],"duration":213233,"alias":["TV动画《我推的孩子》片头曲"],"transNames":["偶像"]},
        {"id":1472480890,"name":"群青","artists":[{"name":"YOASOBI","alias":[]}],"duration":248444,"alias":[]}
        ],"hasMore":true},"code":200}
    """.trimIndent()

    @Test
    fun `picks the song itself, not a remix of the same length`() {
        assertEquals(1958557540L, NetEase.pick(songs(goldenHourSearch), "golden hour", "JVKE", 209_000L))
    }

    @Test
    fun `picks the remix when the remix is what is playing`() {
        assertEquals(
            2001714088L,
            NetEase.pick(songs(goldenHourSearch), "golden hour (DEKKO Remix)", "JVKE", 209_000L),
        )
    }

    @Test
    fun `a cover is not the song`() {
        assertNull(NetEase.pick(songs(sunnyDaySearch), "晴天", "周杰倫", 270_000L))
    }

    @Test
    fun `a title under another spelling of the artist counts only at the same length`() {
        // Written for this test: the hit the search above didn't return.
        val original = """
            {"result":{"songs":[{"id":186016,"name":"晴天","artists":[{"name":"周杰伦","alias":[]}],"duration":269000,"alias":[]}]},"code":200}
        """.trimIndent()
        assertEquals(186016L, NetEase.pick(songs(original), "晴天", "周杰倫", 270_000L))
        assertNull(NetEase.pick(songs(original), "晴天", "周杰倫", 272_000L))
        // With no length to go on, nothing but the artist can rule out a cover.
        assertNull(NetEase.pick(songs(original), "晴天", "周杰倫", 0L))
        assertEquals(186016L, NetEase.pick(songs(original), "晴天", "周杰伦", 0L))
    }

    @Test
    fun `one of the credited artists is enough`() {
        val songs = songs(kesariyaSearch)
        assertEquals(2047898683L, NetEase.pick(songs, "Kesariya", "Pritam, Arijit Singh & Amitabh Bhattacharya", 268_000L))
        assertEquals(2047898683L, NetEase.pick(songs, "Kesariya", "Arijit Singh", 268_000L))
        assertEquals(2149967612L, NetEase.pick(songs, "Kesariya (From \"Brahmastra\")", "Arijit Singh", 268_000L))
    }

    @Test
    fun `the artist alone never matches`() {
        val songs = songs(idolSearch)
        assertEquals(2034742057L, NetEase.pick(songs, "アイドル", "YOASOBI", 213_000L))
        assertNull(NetEase.pick(songs, "アイドル", "YOASOBI", 248_000L))
    }

    // ---- Lyrics -------------------------------------------------------------

    /** `GET https://music.163.com/api/song/lyric?id=1958557540&lv=1&yv=1`, both copies cut short. */
    private val goldenHourLyrics = """
        {"lrc":{"version":7,"lyric":"[00:00.000] 作曲 : ZVC/Jake Lawson\n[00:01.000] 编曲 : Zach Sekaran/Rykeyz Williamson\n[00:02.000] 制作人 : Zach Sekaran/Chris Gehringer\n[00:03.000] 作词 : JVKE\n[00:15.435]It was just two lovers\n[00:16.936]Sittin' in the car, listening to Blonde, fallin' for each other\n"},
        "yrc":{"version":2,"lyric":"[0,1000](0,1000,0) 作曲 : ZVC/Jake Lawson\n[1000,1000](1000,1000,0) 编曲 : Zach Sekaran/Rykeyz Williamson\n[2000,1000](2000,1000,0) 制作人 : Zach Sekaran/Chris Gehringer\n[3000,1000](3000,1000,0) 作词 : JVKE\n[15772,880](15772,169,0)It (15941,153,0)was (16094,128,0)just (16222,152,0)two (16375,277,0)lovers\n[17260,3840](17260,450,0)Sittin' (17710,150,0)in (17860,90,0)the (17950,360,0)car(18310,0,0), (18310,480,0)listening (18790,90,0)to (18880,390,0)Blonde(19270,0,0), (19270,300,0)fallin' (19570,210,0)for (19780,180,0)each (19960,420,0)other(20380,720,0) \n"},
        "code":200}
    """.trimIndent()

    /** `GET https://music.163.com/api/song/lyric?id=2668397359&lv=1&yv=1`: an uploaded file, the title in among its credits. */
    private val sunnyDayLyrics = """
        {"lrc":{"version":4,"lyric":"[00:00.000] 作词 : Chieh-lun Chou\n[00:00.000] 作曲 : Chieh-lun Chou\n[00:00.000]晴天 - 周杰伦 (Jay Chou)\n[00:02.250]词：周杰伦\n[00:04.500]曲：周杰伦\n[00:06.750]编曲：周杰伦\n[00:09.000]制作人：周杰伦\n[00:11.250]合声：周杰伦\n[00:13.500]合声编写：周杰伦\n[00:15.750]吉他：蔡科俊Again\n[00:18.000]贝斯：陈任佑\n[00:20.250]鼓：陈柏州\n[00:22.510]录音助理：刘勇志\n[00:24.760]录音工程：杨瑞代（Alfa Studio）\n[00:27.010]混音工程：杨大纬（杨大纬录音工作室）\n[00:29.260]故事的小黄花\n[00:32.710]从出生那年就飘着\n[04:22.860]但故事的最后你好像还是说了拜\n"},
        "code":200}
    """.trimIndent()

    @Test
    fun `takes the word-timed copy, without its credits`() {
        val lines = NetEase.parse(goldenHourLyrics)!!.filterNot { it.isGap }
        assertEquals(
            listOf("It was just two lovers", "Sittin' in the car, listening to Blonde, fallin' for each other"),
            lines.map { it.text },
        )
        assertEquals(listOf("It", "was", "just", "two", "lovers"), lines.first().words.map { it.text })
        assertEquals(15_772L, lines.first().timeMs)
        assertEquals(16_652L, lines.first().sungUntilMs)
    }

    @Test
    fun `falls back to the line-timed copy`() {
        val lineTimed = goldenHourLyrics.substringBefore("\n\"yrc\"") + "\n\"code\":200}"
        val lines = NetEase.parse(lineTimed)!!.filterNot { it.isGap }
        assertEquals(
            listOf("It was just two lovers", "Sittin' in the car, listening to Blonde, fallin' for each other"),
            lines.map { it.text },
        )
        assertEquals(15_435L, lines.first().timeMs)
        assertTrue(lines.none { it.isWordSynced })
    }

    @Test
    fun `cuts credits with the title in among them`() {
        val lines = NetEase.parse(sunnyDayLyrics)!!.filterNot { it.isGap }
        assertEquals(listOf("故事的小黄花", "从出生那年就飘着", "但故事的最后你好像还是说了拜"), lines.map { it.text })
    }

    @Test
    fun `a sung line with a colon further in stays`() {
        val raw = listOf("[00:00.000] 作词 : A", "[00:01.000] 作曲 : B") +
            (1..8).map { "[00:${10 + it}.000]line $it" } +
            listOf("[00:20.000]she said: stay", "[00:22.000]last line")
        assertEquals(raw.drop(2), NetEase.stripCredits(raw.joinToString("\n")).lines())
    }

    @Test
    fun `credits at the end go, the song before them stays`() {
        val raw = "[00:10.000]only line\n[00:20.000]OP : Label\n[00:21.000]SP : Label"
        assertEquals("[00:10.000]only line", NetEase.stripCredits(raw))
    }

    @Test
    fun `an instrumental, an unfiled song or a stray answer is no lyrics`() {
        assertNull(NetEase.parse("""{"nolyric":true,"code":200}"""))
        assertNull(NetEase.parse("""{"uncollected":true,"code":200}"""))
        assertNull(NetEase.parse("""{"lrc":{"version":1,"lyric":"[00:00.00] 纯音乐，请欣赏\n"},"code":200}"""))
        assertNull(NetEase.parse("""{"code":200}"""))
        assertNull(NetEase.parse("<html>busy</html>"))
    }
}
