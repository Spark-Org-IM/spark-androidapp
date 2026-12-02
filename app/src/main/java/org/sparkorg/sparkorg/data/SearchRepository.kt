package org.sparkorg.sparkorg.data

import android.content.Context

/**
 * Full-text search over locally aggregated site content.
 *
 * The v2 API does expose `/api/v2/{lang}/search.json`, but this app keeps a
 * local index so cached content stays searchable offline and every news body
 * is searched without a network round trip per keystroke. The index is built
 * from the v2 news/contact endpoints: the news list is fetched first, then
 * every news detail and contact detail is pulled and flattened into
 * [SearchDocument]s. The corpus is tiny (a few dozen documents), so a linear
 * scan per query is enough and keeps the code simple.
 *
 * [buildCachedIndex] serves a title-only index straight from the on-disk list
 * cache, so the search screen can render results without waiting on the
 * network; [buildIndex] then performs the full fetch to widen the bodies.
 *
 * Must run off the main thread: every method performs blocking HTTP requests.
 */
object SearchRepository {

    private const val TAG = "SearchRepository"

    /** A single searchable entry, already flattened to plain text. */
    data class SearchDocument(
        /** Stable identifier, currently the site slug. */
        val slug: String,
        /** What the entry is, so the UI can route to the right detail screen. */
        val kind: Kind,
        /** Title shown on the result row. */
        val title: String,
        /** Secondary line (date for news, role for contacts). */
        val subtitle: String,
        /** Every searchable field joined, used for matching and snippet building. */
        val body: String
    ) {
        enum class Kind { NEWS, CONTACT }
    }

    /** One match: the document plus the excerpt that explains the hit. */
    data class SearchResult(
        val document: SearchDocument,
        /** Context around the first match, or the head of the body when nothing matched there. */
        val snippet: String
    )

    /**
     * Builds a lightweight index from the cached lists only.
     *
     * This runs without touching the network, so the search screen can show
     * matches for already-known titles immediately. Bodies stay empty until
     * [buildIndex] fills them in from the freshly fetched details; callers
     * should keep this result available until the full index arrives.
     *
     * Returns an empty list when neither list is cached yet.
     */
    fun buildCachedIndex(context: Context): List<SearchDocument> {
        val documents = ArrayList<SearchDocument>()
        documents += cachedNewsDocuments(context)
        documents += cachedContactDocuments(context)
        AppLog.d(TAG, "Indexed ${documents.size} cached documents")
        return documents
    }

    /**
     * Builds the whole index from the API. Returns an empty list when every
     * request fails, so callers can distinguish "no content" from "no matches".
     */
    fun buildIndex(context: Context): List<SearchDocument> {
        val documents = ArrayList<SearchDocument>()
        documents += buildNewsDocuments(context)
        documents += buildContactDocuments(context)
        AppLog.d(TAG, "Indexed ${documents.size} documents")
        return documents
    }

    /**
     * Filters [documents] against [query].
     *
     * Matching is case-insensitive and whitespace/field tolerant: every
     * whitespace-separated term must appear somewhere in the document, so
     * "spark 会费" narrows results instead of widening them.
     */
    fun search(documents: List<SearchDocument>, query: String): List<SearchResult> {
        val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return emptyList()

        val results = ArrayList<SearchResult>()
        for (document in documents) {
            val haystack = (document.title + ' ' + document.subtitle + ' ' + document.body)
                .lowercase()
            if (terms.all { haystack.contains(it) }) {
                results.add(SearchResult(document, buildSnippet(document, terms.first())))
            }
        }
        return results
    }

    // ---------------------------------------------------------------- news

    /** Title-only news documents straight from the list cache, no network. */
    private fun cachedNewsDocuments(context: Context): List<SearchDocument> {
        val summaries = NewsRepository.loadNewsCached(context) ?: return emptyList()
        return summaries.map { summary ->
            SearchDocument(
                slug = summary.slug,
                kind = SearchDocument.Kind.NEWS,
                title = summary.title,
                subtitle = summary.date,
                body = summary.title + ' ' + summary.date
            )
        }
    }

    private fun buildNewsDocuments(context: Context): List<SearchDocument> {
        val summaries = NewsRepository.loadNews(context)
        val documents = ArrayList<SearchDocument>(summaries.size)

        for (summary in summaries) {
            // The list endpoint only carries title/date, so the body needs one
            // extra request per item. Failures degrade to a title-only entry
            // rather than dropping the document.
            val detail = NewsRepository.loadNewsDetail(context, summary.slug)

            val body = buildString {
                append(summary.title)
                append(' ').append(summary.date)
                detail?.desc?.let { append(' ').append(it.toPlainText()) }
                detail?.place?.desc?.let { append(' ').append(it) }
                detail?.date?.start?.let { append(' ').append(it) }
            }

            documents.add(
                SearchDocument(
                    slug = summary.slug,
                    kind = SearchDocument.Kind.NEWS,
                    title = summary.title,
                    subtitle = summary.date,
                    body = body
                )
            )
        }
        return documents
    }

    // ------------------------------------------------------------- contact

    /** Title-only contact documents straight from the list cache, no network. */
    private fun cachedContactDocuments(context: Context): List<SearchDocument> {
        val summaries = ContactRepository.loadContactsCached(context) ?: return emptyList()
        return summaries.map { summary ->
            SearchDocument(
                slug = summary.slug,
                kind = SearchDocument.Kind.CONTACT,
                title = summary.name,
                subtitle = summary.title,
                body = summary.name + ' ' + summary.title
            )
        }
    }

    private fun buildContactDocuments(context: Context): List<SearchDocument> {
        val summaries = ContactRepository.loadContacts(context)
        val documents = ArrayList<SearchDocument>(summaries.size)

        for (summary in summaries) {
            // Same trade-off as news: one request per item, tolerate failures.
            val detail = ContactRepository.loadContactDetail(context, summary.slug)

            val body = buildString {
                append(summary.name)
                append(' ').append(summary.title)
                detail?.allTel?.forEach { append(' ').append(it) }
                detail?.allEmail?.forEach { append(' ').append(it) }
                detail?.allLinks?.forEach { append(' ').append(it.name).append(' ').append(it.url) }
                detail?.pgpFingerprint?.let { append(' ').append(it) }
            }

            documents.add(
                SearchDocument(
                    slug = summary.slug,
                    kind = SearchDocument.Kind.CONTACT,
                    title = summary.name,
                    subtitle = summary.title,
                    body = body
                )
            )
        }
        return documents
    }

    // -------------------------------------------------------------- shared

    /** Returns a short excerpt centred on the first occurrence of [term]. */
    private fun buildSnippet(document: SearchDocument, term: String): String {
        val source = document.body.ifBlank { document.title }
        val index = source.lowercase().indexOf(term)
        if (index < 0) return source.take(SNIPPET_LENGTH).trim()

        val start = (index - SNIPPET_CONTEXT).coerceAtLeast(0)
        val end = (index + term.length + SNIPPET_CONTEXT).coerceAtMost(source.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < source.length) "…" else ""
        return prefix + source.substring(start, end).trim() + suffix
    }

    private const val SNIPPET_LENGTH = 120
    private const val SNIPPET_CONTEXT = 40
}

/** Strips the limited HTML subset the news body may contain. */
internal fun String.toPlainText(): String =
    replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
