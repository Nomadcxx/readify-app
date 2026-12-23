package io.github.nomadcxx.readify.reader

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Mirrors `src/android-reader/article.ts`: text and its role, never markup. */
@Serializable
data class Article(
    val title: String,
    val site: String,
    val byline: String,
    val lang: String,
    val blocks: List<ArticleBlock>,
)

@Serializable
data class ArticleBlock(val kind: BlockKind, val runs: List<TextRun>)

@Serializable
enum class BlockKind {
    @SerialName("p") PARAGRAPH,
    @SerialName("h2") HEADING,
    @SerialName("h3") SUBHEADING,
    @SerialName("ul") BULLET,
    @SerialName("ol") NUMBERED,
    @SerialName("quote") QUOTE,
    @SerialName("pre") CODE,
}

@Serializable
data class TextRun(val text: String, val strong: Boolean = false, val em: Boolean = false)
