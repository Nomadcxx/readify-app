package io.github.nomadcxx.readify.web

import io.github.nomadcxx.readify.reader.BlockKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageLinkTest {
    @Test
    fun aLinkOpensOverHttps() {
        assertEquals("https://example.com/p/owls?a=1", pageLink(" https://example.com/p/owls?a=1\n"))
        assertEquals("https://example.com/", pageLink("http://example.com"))
        assertEquals("https://example.com:8080/", pageLink("http://example.com:8080"))
        assertEquals("https://example.substack.com/p/owls", pageLink("example.substack.com/p/owls"))
    }

    @Test
    fun textThatMentionsALinkIsStillText() {
        assertNull(pageLink("Owls are quiet, see https://example.com for more."))
        assertNull(pageLink("Owls are quiet."))
        assertNull(pageLink(""))
        assertNull(pageLink("javascript:alert(1)"))
        assertNull(pageLink("file:///data/secret"))
    }

    @Test
    fun sharedLinksMayHaveATitleOrShortQuote() {
        assertEquals("https://example.com/owls", sharedPageLink("How owls fly https://example.com/owls"))
        assertEquals("https://example.com/owls", sharedPageLink("“Silent wings”\n(https://example.com/owls)."))
        assertNull(sharedPageLink("A long passage. ".repeat(30) + "https://example.com/owls"))
        assertNull(sharedPageLink("Owls are quiet."))
    }

    private fun answer(signIn: String = "", kind: String = "p", preview: Boolean = false) =
        """{"url":"https://a.example/p","article":{"title":"T","site":"S","byline":"","lang":"en",
            "blocks":[{"kind":"$kind","runs":[{"text":"Owls","strong":true}]}]},"isPreview":$preview,"isParsed":true,"isSignIn":false,"signInUrl":"$signIn"}"""

    @Test
    fun readsWhatThePageScriptFound() {
        val capture = PageCapture.parse(answer())!!
        assertEquals(4, capture.chars)
        assertTrue(capture.canBeRead)
        assertEquals(BlockKind.PARAGRAPH, capture.article.blocks.single().kind)
        assertFalse(capture.copy(isSignIn = true).canBeRead)
        assertFalse(capture.copy(article = capture.article.copy(blocks = emptyList())).canBeRead)
    }

    @Test
    fun opensTheReaderAtOnceOnlyForAWholeArticle() {
        val short = PageCapture.parse(answer())!!
        val run = short.article.blocks.single().runs.single()
        val block = short.article.blocks.single().copy(runs = listOf(run.copy(text = "Owls. ".repeat(200))))
        val whole = short.copy(article = short.article.copy(blocks = listOf(block)))
        assertTrue(whole.isWholeArticle)
        assertFalse(short.isWholeArticle)
        assertFalse(whole.copy(isPreview = true).isWholeArticle)
        assertFalse(whole.copy(isSignIn = true).isWholeArticle)
        assertFalse(whole.copy(isParsed = false).isWholeArticle)
    }

    @Test
    fun refusesAnAnswerItDoesNotKnow() {
        assertNull(PageCapture.parse("null"))
        assertNull(PageCapture.parse(null))
        assertNull(PageCapture.parse("\"text\""))
        assertNull(PageCapture.parse(answer(kind = "script")))
    }

    @Test
    fun followsSignInOnlyToTheSiteItselfOrSubstack() {
        fun trusted(url: String) = PageCapture.parse(answer(signIn = url))!!.trustedSignInUrl("https://a.example/p")
        assertEquals("https://substack.com/sign-in", trusted("https://substack.com/sign-in"))
        assertEquals("https://a.example/login", trusted("https://a.example/login"))
        assertNull(trusted("https://substack.com.evil.example/sign-in"))
        assertNull(trusted("http://substack.com/sign-in"))
        assertNull(trusted("javascript:alert(1)"))
        assertNull(trusted(""))
    }
}
