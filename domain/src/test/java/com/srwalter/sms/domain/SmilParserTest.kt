package com.srwalter.sms.domain

import com.srwalter.sms.model.Attachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmilParserTest {

    @Test
    fun parsesStandardMmsSmil() {
        val xml = """
            <smil>
              <head>
                <layout>
                  <root-layout width="100%" height="100%"/>
                  <region id="Image" height="80%"/>
                  <region id="Text" top="80%" height="20%"/>
                </layout>
              </head>
              <body>
                <par dur="5000ms">
                  <img src="image.jpg" region="Image"/>
                  <text src="text_0.txt" region="Text"/>
                </par>
              </body>
            </smil>
        """.trimIndent()
        val doc = SmilParser.parse(xml)
        assertNotNull(doc)
        assertEquals(1, doc!!.pars.size)
        assertEquals(5000L, doc.pars[0].durationMs)
        assertEquals(2, doc.pars[0].refs.size)
        assertEquals(SmilMediaKind.IMAGE, doc.pars[0].refs[0].kind)
        assertEquals("image.jpg", doc.pars[0].refs[0].src)
        assertEquals(SmilMediaKind.TEXT, doc.pars[0].refs[1].kind)
    }

    @Test
    fun parsesCidSourcesAndMultiplePars() {
        val xml = """
            <smil><body>
              <par dur="3s">
                <img src="cid:part1@mms"/>
              </par>
              <par>
                <text src="cid:&lt;text_0.txt&gt;"/>
                <audio src="ring.amr"/>
              </par>
            </body></smil>
        """.trimIndent()
        val doc = SmilParser.parse(xml)!!
        assertEquals(2, doc.pars.size)
        assertEquals(3000L, doc.pars[0].durationMs)
        assertEquals("cid:part1@mms", doc.pars[0].refs[0].src)
        assertEquals(SmilMediaKind.AUDIO, doc.pars[1].refs[1].kind)
    }

    @Test
    fun emptyOrInvalidReturnsNull() {
        assertNull(SmilParser.parse(""))
        assertNull(SmilParser.parse("<smil><body></body></smil>"))
        assertNull(SmilParser.parse("not smil at all"))
    }

    @Test
    fun presentationMatchesPrefixedFileNames() {
        val xml = """
            <smil><body><par>
              <img src="photo.jpg"/>
              <text src="cid:body.txt"/>
            </par></body></smil>
        """.trimIndent()
        val atts = listOf(
            att(1, "application/smil", "0_smil.smil"),
            att(2, "image/jpeg", "1_photo.jpg"),
            att(3, "text/plain", "2_body.txt"),
            att(4, "image/png", "3_extra.png"),
        )
        val pres = SmilPresentationBuilder.build(xml, atts)!!
        assertEquals(1, pres.slides.size)
        assertEquals(2, pres.slides[0].elements.size)
        assertTrue(pres.slides[0].elements[0] is SmilResolvedElement.Image)
        assertTrue(pres.slides[0].elements[1] is SmilResolvedElement.TextPart)
        assertEquals(listOf(4L), pres.extras.map { it.id })
        assertTrue(1L in pres.smilAttachmentIds)
    }

    @Test
    fun normalizeSrcStripsCidAndPath() {
        assertEquals("foo.jpg", SmilPresentationBuilder.normalizeSrc("cid:foo.jpg"))
        assertEquals("bar", SmilPresentationBuilder.normalizeSrc("cid:<bar>"))
        assertEquals("x.png", SmilPresentationBuilder.normalizeSrc("/path/to/x.png"))
    }

    private fun att(id: Long, type: String, name: String) = Attachment(
        id = id,
        messageId = 1,
        partIndex = id.toInt(),
        contentType = type,
        fileName = name,
        localPath = "/tmp/$name",
        sizeBytes = 10,
    )
}
