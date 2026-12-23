package io.github.nomadcxx.readify.web

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdFilterTest {
    private val ad = "https://ads.example/banner.js"
    private val filter = AdFilter { sequenceOf("# A comment", "", "ads.example") }

    @Test
    fun blocksOnlyListedServers() {
        filter.pageStarted("https://news.example/story")
        assertTrue(filter.blocks(ad))
        assertFalse(filter.blocks("https://news.example/photo.jpg"))
        assertFalse(filter.blocks("https://notads.example/a.js"))
        assertFalse(filter.blocks("data:text/plain,hello"))
    }

    @Test
    fun neverBlocksThePageItself() {
        filter.pageStarted("https://ads.example/about")
        assertFalse(filter.blocks(ad))
    }

    @Test
    fun leavesSubstackAndSignInPagesAlone() {
        for (page in listOf("https://substack.com/home", "https://owls.substack.com/p/a", "https://news.example/log-in?to=a")) {
            filter.pageStarted(page)
            assertFalse(page, filter.blocks(ad))
        }

        filter.pageStarted("https://www.owls.example/p/a")
        assertTrue(filter.blocks(ad))
        filter.blocks("https://substackcdn.com/bundle.js")
        assertFalse("a Substack at its own address", filter.blocks(ad))

        filter.pageStarted("https://news.example/story")
        assertTrue(filter.blocks(ad))
    }

    @Test
    fun theBundledListIsReadable() {
        val names = File("src/main/assets/adblock/hosts.txt").readLines().filterNot { it.startsWith("#") }
        assertTrue(names.size > 5_000)
        assertTrue(names.all { Regex("[a-z0-9._-]+").matches(it) })
        assertTrue("criteo.com" in names)
    }
}
