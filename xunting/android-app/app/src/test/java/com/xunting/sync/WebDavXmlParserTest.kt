package com.xunting.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavXmlParserTest {

    @Test
    fun `parses openlist propfind xml with chinese paths, filters junk and applies natural sort`() {
        val sampleXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/%E7%99%BE%E5%BA%A6%E7%BD%91%E7%9B%98/StoryLevel/</D:href>
                <D:propstat><D:prop>
                  <D:displayname>StoryLevel</D:displayname>
                  <D:resourcetype><D:collection/></D:resourcetype>
                </D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/%E7%99%BE%E5%BA%A6%E7%BD%91%E7%9B%98/StoryLevel/__MACOSX/</D:href>
                <D:propstat><D:prop>
                  <D:displayname>__MACOSX</D:displayname>
                  <D:resourcetype><D:collection/></D:resourcetype>
                </D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/%E7%99%BE%E5%BA%A6%E7%BD%91%E7%9B%98/StoryLevel/Level%20C/</D:href>
                <D:propstat><D:prop>
                  <D:displayname>Level C</D:displayname>
                  <D:resourcetype><D:collection/></D:resourcetype>
                </D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/%E7%99%BE%E5%BA%A6%E7%BD%91%E7%9B%98/StoryLevel/Lesson%2010.mp3</D:href>
                <D:propstat><D:prop>
                  <D:displayname>Lesson 10.mp3</D:displayname>
                  <D:getcontentlength>125000</D:getcontentlength>
                  <D:resourcetype/>
                </D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/%E7%99%BE%E5%BA%A6%E7%BD%91%E7%9B%98/StoryLevel/Lesson%202.wma</D:href>
                <D:propstat><D:prop>
                  <D:displayname>Lesson 2.wma</D:displayname>
                  <D:getcontentlength>98000</D:getcontentlength>
                  <D:resourcetype/>
                </D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/%E7%99%BE%E5%BA%A6%E7%BD%91%E7%9B%98/StoryLevel/._01.mp3</D:href>
                <D:propstat><D:prop>
                  <D:displayname>._01.mp3</D:displayname>
                  <D:getcontentlength>50000</D:getcontentlength>
                  <D:resourcetype/>
                </D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/%E7%99%BE%E5%BA%A6%E7%BD%91%E7%9B%98/StoryLevel/tiny.mp3</D:href>
                <D:propstat><D:prop>
                  <D:displayname>tiny.mp3</D:displayname>
                  <D:getcontentlength>2048</D:getcontentlength>
                  <D:resourcetype/>
                </D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val entries = WebDavXmlParser.parsePropfindResponse(
            xmlBody = sampleXml,
            baseUrl = "http://127.0.0.1:5244/dav",
            requestedRemotePath = "/百度网盘/StoryLevel"
        )

        // 应保留 1 个有效子目录 + 2 个有效音频，且自然排序 Lesson 2 在 Lesson 10 前
        assertEquals(3, entries.size)
        assertEquals("Level C", entries[0].name)
        assertTrue(entries[0].isDirectory)
        assertEquals("/百度网盘/StoryLevel/Level C", entries[0].remotePath)

        assertEquals("Lesson 2.wma", entries[1].name)
        assertEquals("wma", entries[1].format)
        assertEquals("Lesson 10.mp3", entries[2].name)
    }

    @Test
    fun `encodes chinese and spaces properly and detects quark paths`() {
        val url = WebDavXmlParser.buildRequestUrl("http://127.0.0.1:5244/dav/", "/夸克网盘/英语/Lesson 1.mp3")
        assertTrue(url.startsWith("http://127.0.0.1:5244/dav/"))
        assertTrue(url.endsWith("/Lesson%201.mp3"))
        assertFalse(url.contains(" "))

        assertTrue(WebDavXmlParser.isQuarkPath("/夸克网盘/英语/01.mp3"))
        assertTrue(WebDavXmlParser.isQuarkPath("/Quark/Audio/01.mp3"))
        assertFalse(WebDavXmlParser.isQuarkPath("/百度网盘/英语/01.mp3"))
    }
}
