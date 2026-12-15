package com.music.bitchord.data.innertube

import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.SearchResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

/** Who a card or search row is by, read off its byline for Hide AI-generated music. */
class BylineChannelsTest {

    private fun link(text: String, browseId: String, pageType: String) = """
        {
          "text": "$text",
          "navigationEndpoint": {
            "browseEndpoint": {
              "browseId": "$browseId",
              "browseEndpointContextSupportedConfigs": {
                "browseEndpointContextMusicConfig": { "pageType": "$pageType" }
              }
            }
          }
        }"""

    private val artist = link("Velvet Hours", "UC1", "MUSIC_PAGE_TYPE_ARTIST")
    private val guest = link("Real Band", "UC2", "MUSIC_PAGE_TYPE_ARTIST")
    private val curator = link("Some Curator", "UC9", "MUSIC_PAGE_TYPE_USER_CHANNEL")
    private val album = link("Night Album", "MPREb_1", "MUSIC_PAGE_TYPE_ALBUM")

    private fun card(title: String, runs: String, endpoint: String) = """
        {
          "musicTwoRowItemRenderer": {
            "title": { "runs": [ { "text": "$title" } ] },
            "subtitle": { "runs": [ $runs ] },
            "navigationEndpoint": $endpoint
          }
        }"""

    private fun browse(id: String) = """{ "browseEndpoint": { "browseId": "$id" } }"""

    @Test
    fun homeCardsCarryTheChannelsTheirBylineLinks() {
        val dot = """{ "text": " • " }"""
        val cards = listOf(
            card("Night Album", """{ "text": "Album" }, $dot, $artist, { "text": " & " }, $guest""", browse("MPREb_1")),
            card("Road songs", """{ "text": "Playlist" }, $dot, $curator, $dot, { "text": "1.2M views" }""", browse("VLPL1")),
            card("A song", """{ "text": "Song" }, $dot, $artist, $dot, $album""", """{ "watchEndpoint": { "videoId": "v1" } }"""),
            card("Unlinked", """{ "text": "Single" }, $dot, { "text": "Nobody Linked" }""", browse("MPREb_2")),
        )
        val response = Json.parseToJsonElement(
            """
            {
              "musicCarouselShelfRenderer": {
                "header": {
                  "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [ { "text": "New releases" } ] } }
                },
                "contents": [ ${cards.joinToString(",")} ]
              }
            }
            """.trimIndent(),
        )

        val items = InnertubeParser.parseHomeContinuation(response).single().items

        assertEquals(
            listOf(
                listOf(ArtistRef("Velvet Hours", "UC1"), ArtistRef("Real Band", "UC2")),
                listOf(ArtistRef("Some Curator", "UC9")),
                // The album a song card links to is not who it is by.
                listOf(ArtistRef("Velvet Hours", "UC1")),
                emptyList(),
            ),
            items.map { it.channels },
        )
    }

    @Test
    fun searchRowsCarryTheChannelsTheirBylineLinks() {
        val response = Json.parseToJsonElement(
            """
            {
              "contents": [
                {
                  "musicResponsiveListItemRenderer": {
                    "navigationEndpoint": {
                      "browseEndpoint": {
                        "browseId": "MPREb_1",
                        "browseEndpointContextSupportedConfigs": {
                          "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" }
                        }
                      }
                    },
                    "flexColumns": [
                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Night Album" } ] } } },
                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Album" }, { "text": " • " }, $artist, { "text": " • " }, { "text": "2026" } ] } } }
                    ]
                  }
                }
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val row = InnertubeParser.parseSearch(response).single() as SearchResult.Browse

        assertEquals("Album • Velvet Hours • 2026", row.item.subtitle)
        assertEquals(listOf(ArtistRef("Velvet Hours", "UC1")), row.item.channels)
    }
}
