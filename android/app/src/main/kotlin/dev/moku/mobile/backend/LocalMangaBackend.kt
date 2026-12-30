package dev.moku.mobile.backend

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource

/** A manga extension running on the phone. Titles and chapters are keyed by the source's own url. */
class LocalMangaBackend(
    private val source: Source,
    extensionId: String,
) : ContentBackend {

    override val originId: String = "local:manga:$extensionId"
    override val displayName: String = source.name
    override val contentType: MediaContentType = MediaContentType.MANGA

    override val capabilities = ContentBackendCapabilities(supportsOffline = true, supportsLatest = (source as? CatalogueSource)?.supportsLatest == true)

    override suspend fun popularMedia(page: Int): BackendPage<BackendMedia> {
        val result = source.getPopularManga(page)
        return BackendPage(result.mangas.map { it.cacheAndConvert() }, result.hasNextPage)
    }

    override suspend fun latestUpdates(page: Int): BackendPage<BackendMedia> {
        val result = source.getLatestUpdates(page)
        return BackendPage(result.mangas.map { it.cacheAndConvert() }, result.hasNextPage)
    }

    override suspend fun search(query: String, page: Int, filters: List<BackendFilter>): BackendPage<BackendMedia> {
        val sourceFilters = if (filters.isEmpty()) source.getFilterList() else filters.toSourceFilterList()
        val result = source.getSearchManga(page, query, sourceFilters)
        return BackendPage(result.mangas.map { it.cacheAndConvert() }, result.hasNextPage)
    }

    override suspend fun filterOptions(): List<BackendFilter> = source.getFilterList().list.map { it.toBackendFilter() }

    override suspend fun mediaDetails(mediaId: String): BackendMedia {
        val manga = SourceEntries.get<SManga>(originId, "media", mediaId) ?: SManga.create().apply { url = mediaId; title = "" }
        val update = source.getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false)
        return (if (update.manga === manga) manga else manga.mergeDetails(update.manga)).cacheAndConvert()
    }

    override suspend fun unitList(mediaId: String): List<BackendUnit> {
        val manga = SourceEntries.get<SManga>(originId, "media", mediaId) ?: SManga.create().apply { url = mediaId; title = "" }
        val update = source.getMangaUpdate(manga, emptyList(), fetchDetails = false, fetchChapters = true)
        return update.chapters.map { it.cacheAndConvert(mediaId) }
    }

    override suspend fun unitContent(mediaId: String, unitId: String): BackendUnitContent {
        val chapter = SourceEntries.get<SChapter>(originId, "unit", unitId) ?: SChapter.create().apply { url = unitId; name = "" }
        val pages = source.getPageList(chapter)
        return BackendUnitContent.Pages(pages.mapIndexed { index, page -> page.toBackendPageImage(index) })
    }

    private fun SManga.cacheAndConvert(): BackendMedia {
        (source as? HttpSource)?.let { CoverHeaders.remember(thumbnail_url, it.headers.toMap()) }
        SourceEntries.put(originId, "media", url, this)
        return BackendMedia(
            id = url,
            originId = originId,
            contentType = MediaContentType.MANGA,
            title = unsetAsNull { title }.orEmpty(),
            thumbnailUrl = thumbnail_url,
            description = description,
            status = status.toStatusString(),
            authors = author?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty(),
            artists = artist?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty(),
            genres = genre?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty(),
            // The extension knows nothing about the library.
            inLibrary = false,
        )
    }

    private fun SChapter.cacheAndConvert(mediaId: String): BackendUnit {
        SourceEntries.put(originId, "unit", url, this)
        return BackendUnit(
            id = url,
            mediaId = mediaId,
            contentType = MediaContentType.MANGA,
            title = name,
            number = chapter_number,
            scanlator = scanlator,
            uploadedAt = date_upload,
        )
    }

    private fun Int.toStatusString(): String = when (this) {
        SManga.ONGOING -> "ONGOING"
        SManga.COMPLETED -> "COMPLETED"
        SManga.LICENSED -> "LICENSED"
        SManga.PUBLISHING_FINISHED -> "PUBLISHING_FINISHED"
        SManga.CANCELLED -> "CANCELLED"
        SManga.ON_HIATUS -> "ON_HIATUS"
        else -> "UNKNOWN"
    }

    private fun okhttp3.Headers.toMap(): Map<String, String> = names().associateWith { get(it).orEmpty() }

    private fun Page.toBackendPageImage(index: Int): BackendPageImage {
        val http = source as? HttpSource
        val page = this
        return BackendPageImage(
            index = index,
            imageUrl = imageUrl ?: "$url#$index",
            headers = http?.headers?.toMap().orEmpty(),
            open = http?.let { s ->
                suspend {
                    if (page.imageUrl == null) page.imageUrl = s.getImageUrl(page)
                    s.getImage(page)
                }
            },
        )
    }

    private fun Filter<*>.toBackendFilter(): BackendFilter = when (this) {
        is Filter.Header -> BackendFilter.Header(name)
        is Filter.Separator -> BackendFilter.Separator(name)
        is Filter.Select<*> -> BackendFilter.Select(name, values.map { it.toString() }, state)
        is Filter.Text -> BackendFilter.Text(name, state)
        is Filter.CheckBox -> BackendFilter.CheckBox(name, state)
        is Filter.TriState -> BackendFilter.TriState(name, state)
        is Filter.Sort -> BackendFilter.Sort(name, values.toList(), state?.index, state?.ascending)
        is Filter.Group<*> -> BackendFilter.Group(name, state.filterIsInstance<Filter<*>>().map { it.toBackendFilter() })
    }

    private fun List<BackendFilter>.toSourceFilterList(): FilterList {
        // Sources keep references to their own filter objects, so these are set in place, not rebuilt.
        val live = source.getFilterList()
        forEachIndexed { index, backendFilter -> applyState(live.list.getOrNull(index), backendFilter) }
        return live
    }

    private fun applyState(target: Filter<*>?, backendFilter: BackendFilter) {
        when {
            target is Filter.Select<*> && backendFilter is BackendFilter.Select -> {
                @Suppress("UNCHECKED_CAST")
                (target as Filter.Select<Any>).state = backendFilter.state
            }
            target is Filter.Text && backendFilter is BackendFilter.Text -> target.state = backendFilter.state
            target is Filter.CheckBox && backendFilter is BackendFilter.CheckBox -> target.state = backendFilter.state
            target is Filter.TriState && backendFilter is BackendFilter.TriState -> target.state = backendFilter.state
            target is Filter.Sort && backendFilter is BackendFilter.Sort ->
                target.state = backendFilter.index?.let { Filter.Sort.Selection(it, backendFilter.ascending == true) }
            target is Filter.Group<*> && backendFilter is BackendFilter.Group -> {
                backendFilter.children.forEachIndexed { i, child ->
                    applyState(target.state.filterIsInstance<Filter<*>>().getOrNull(i), child)
                }
            }
            else -> {}
        }
    }
}
