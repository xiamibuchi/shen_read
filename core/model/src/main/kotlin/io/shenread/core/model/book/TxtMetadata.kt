package io.shenread.core.model.book

/** Filename metadata only. Decoding and indexing belong to the streaming importer. */
object TxtMetadata {
    fun splitNameAuthor(rawName: String): Pair<String, String> {
        val bracket = Regex("""《([^》]+)》\s*(.*)""").find(rawName)
        if (bracket != null) {
            val name = bracket.groupValues[1].trim()
            val author = bracket.groupValues[2]
                .replace(AUTHOR_PREFIX, "")
                .trim()
            return name to author
        }

        val byAuthor = Regex("""^(.+?)[\s\-_]*作者[：:]\s*(.+)$""").find(rawName)
        if (byAuthor != null) {
            return byAuthor.groupValues[1].trim() to byAuthor.groupValues[2].trim()
        }

        return rawName.trim() to ""
    }

    private val AUTHOR_PREFIX = Regex("""^\s*(作者|著|by)[：:\s]*""", RegexOption.IGNORE_CASE)
}
