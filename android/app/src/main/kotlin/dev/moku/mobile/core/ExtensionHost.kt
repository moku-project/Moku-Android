package dev.moku.mobile.core

import android.content.Context
import android.util.Log
import dev.moku.mobile.extension.ExtensionLoadException
import dev.moku.mobile.extension.ExtensionLoader
import dev.moku.mobile.extension.extensionPackage
import dev.moku.mobile.novel.LoadedNovelExtension
import dev.moku.mobile.novel.NovelItem
import dev.moku.mobile.novel.NovelPluginCache
import dev.moku.mobile.novel.NovelPluginLoader
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.stub.StreamObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import sandbox.v1.ExtensionServiceGrpc
import sandbox.v1.Sandbox
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "ExtensionHost"
private val RESOLUTION = Regex("""(\d{3,4})\s*[pP]""")

class ExtensionHost(private val context: Context) : ExtensionServiceGrpc.ExtensionServiceImplBase() {

    private class Hosted(val id: String, val packageName: String, val version: String, val source: Any) {
        val contentType: Sandbox.ContentType
            get() = when (source) {
                is AnimeSource -> Sandbox.ContentType.ANIME
                is LoadedNovelExtension -> Sandbox.ContentType.NOVEL
                else -> Sandbox.ContentType.MANGA
            }
    }

    private val network: NetworkHelper by injectLazy()

    private val loaded = ConcurrentHashMap<String, Hosted>()
    private val reloading = ConcurrentHashMap<String, Any>()

    // Sources need the full model a listing returned, not just its url, for later calls. Bounded, since every
    // browse adds to them: past the limit the least recently used go, and a later call works from the url alone.
    private val mangas = LruMap<SManga>(4_000)
    private val chapters = LruMap<SChapter>(20_000)
    private val animes = LruMap<SAnime>(4_000)
    private val episodes = LruMap<SEpisode>(20_000)

    private val codeDir: File
        get() = File(context.filesDir, "host-extensions").apply { mkdirs() }

    override fun loadExtensions(request: Sandbox.LoadExtensionsRequest, out: StreamObserver<Sandbox.ExtensionList>) {
        val list = Sandbox.ExtensionList.newBuilder()
        for (toLoad in request.extensionsList) {
            runCatching { load(File(toLoad.jarPath), toLoad.extensionId) }
                .onSuccess { hosted -> hosted.forEach { list.addExtensions(it.toProto()) } }
                .onFailure { Log.w(TAG, "loading ${toLoad.extensionId} failed", it) }
        }
        out.reply(list.build())
    }

    override fun listLoadedExtensions(request: Sandbox.Empty, out: StreamObserver<Sandbox.ExtensionList>) {
        out.reply(Sandbox.ExtensionList.newBuilder().addAllExtensions(loaded.values.map { it.toProto() }).build())
    }

    override fun unloadExtension(request: Sandbox.ExtensionRequest, out: StreamObserver<Sandbox.Empty>) {
        loaded.keys.removeAll { extensionPackage(it) == request.extensionId }
        copyOf(request.extensionId).apply { setWritable(true, false); delete(); ExtensionLoader.forget(this) }
        out.reply(Sandbox.Empty.getDefaultInstance())
    }

    override fun peekExtension(request: Sandbox.PeekExtensionRequest, out: StreamObserver<Sandbox.ExtensionMetadata>) = call(out) {
        val file = File(request.filePath)
        if (!file.exists()) throw StatusRuntimeException(Status.NOT_FOUND.withDescription("file not found: ${request.filePath}"))
        val hosted = if (file.extension == "js") {
            // A plugin's id is only known once its code has run.
            val plugin = runBlocking { NovelPluginLoader.load(context, file.nameWithoutExtension, file.readText()) }
            register(listOf(Hosted(plugin.id, plugin.id, plugin.version, plugin))).first()
        } else {
            val packageName = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)?.packageName
                ?: throw StatusRuntimeException(Status.INVALID_ARGUMENT.withDescription("not an extension APK: ${file.name}"))
            load(file, packageName).first()
        }
        Sandbox.ExtensionMetadata.newBuilder()
            .setPackageName(hosted.packageName)
            .setName(hosted.source.sourceName())
            .setContentType(hosted.contentType)
            .setLang(hosted.source.sourceLang())
            .build()
    }

    override fun search(request: Sandbox.SearchRequest, out: StreamObserver<Sandbox.SearchResponse>) = call(out) {
        when (val source = sourceOf(request.extensionId)) {
            is CatalogueSource -> runBlocking {
                val page = source.getSearchManga(request.page, request.query, source.getFilterList())
                mangaPage(request.extensionId, page.mangas, page.hasNextPage)
            }
            is AnimeCatalogueSource -> runBlocking {
                val page = source.getSearchAnime(request.page, request.query, source.getFilterList())
                animePage(request.extensionId, page.animes, page.hasNextPage)
            }
            is LoadedNovelExtension -> novelPage(runBlocking { source.searchNovels(request.query, request.page) })
            else -> throw unimplemented()
        }
    }

    override fun getPopularManga(request: Sandbox.BrowseRequest, out: StreamObserver<Sandbox.SearchResponse>) = call(out) {
        when (val source = sourceOf(request.extensionId)) {
            is CatalogueSource -> runBlocking {
                val page = source.getPopularManga(request.page)
                mangaPage(request.extensionId, page.mangas, page.hasNextPage)
            }
            is AnimeCatalogueSource -> runBlocking {
                val page = source.getPopularAnime(request.page)
                animePage(request.extensionId, page.animes, page.hasNextPage)
            }
            is LoadedNovelExtension -> novelPage(runBlocking { source.popularNovels(request.page) })
            else -> throw unimplemented()
        }
    }

    override fun getLatestUpdates(request: Sandbox.BrowseRequest, out: StreamObserver<Sandbox.SearchResponse>) = call(out) {
        when (val source = sourceOf(request.extensionId)) {
            is CatalogueSource -> runBlocking {
                val page = source.getLatestUpdates(request.page)
                mangaPage(request.extensionId, page.mangas, page.hasNextPage)
            }
            is AnimeCatalogueSource -> runBlocking {
                val page = source.getLatestUpdates(request.page)
                animePage(request.extensionId, page.animes, page.hasNextPage)
            }
            is LoadedNovelExtension -> novelPage(runBlocking { source.popularNovels(request.page, showLatest = true) })
            else -> throw unimplemented()
        }
    }

    override fun getFilterList(request: Sandbox.GetFilterListRequest, out: StreamObserver<Sandbox.GetFilterListResponse>) {
        out.reply(Sandbox.GetFilterListResponse.getDefaultInstance())
    }

    override fun getDetails(request: Sandbox.EntryRequest, out: StreamObserver<Sandbox.EntryDetails>) = call(out) {
        val key = entryKey(request.extensionId, request.sourceEntryId)
        when (val source = sourceOf(request.extensionId)) {
            is Source -> runBlocking {
                val stub = mangas[key] ?: SManga.create().apply { url = request.sourceEntryId; title = "" }
                stub.mergeDetailsFrom(source.getMangaUpdate(stub, emptyList(), fetchDetails = true, fetchChapters = false).manga)
                stub.url = request.sourceEntryId
                mangas[key] = stub
                stub.toDetails()
            }
            is AnimeSource -> runBlocking {
                val stub = animes[key] ?: SAnime.create().apply { url = request.sourceEntryId; title = "" }
                stub.mergeDetailsFrom(source.getAnimeEpisodeUpdate(stub, emptyList(), fetchDetails = true, fetchEpisodes = false).anime)
                stub.url = request.sourceEntryId
                animes[key] = stub
                stub.toDetails()
            }
            is LoadedNovelExtension -> {
                val novel = runBlocking { source.parseNovel(request.sourceEntryId) }
                Sandbox.EntryDetails.newBuilder()
                    .setSourceEntryId(novel.path)
                    .setTitle(novel.name)
                    .setDescription(novel.summary ?: "")
                    .setCoverUrl(novel.cover ?: "")
                    .addAllAuthors(listOfNotNull(novel.author).filter { it.isNotBlank() })
                    .addAllGenres(splitGenres(novel.genres))
                    .setStatus(novel.status ?: "")
                    .build()
            }
            else -> throw unimplemented()
        }
    }

    override fun getChapters(request: Sandbox.EntryRequest, out: StreamObserver<Sandbox.ChapterList>) = call(out) {
        val novel = sourceOf(request.extensionId) as? LoadedNovelExtension
        if (novel != null) {
            val chapters = runBlocking { novel.parseNovel(request.sourceEntryId) }.chapters
            return@call Sandbox.ChapterList.newBuilder().addAllChapters(
                chapters.map {
                    Sandbox.ChapterSummary.newBuilder()
                        .setSourceChapterId(it.path)
                        .setName(it.name)
                        .setNumber(it.chapterNumber ?: 0.0)
                        .build()
                },
            ).build()
        }
        val source = sourceOf(request.extensionId) as? Source ?: throw unimplemented()
        val key = entryKey(request.extensionId, request.sourceEntryId)
        val stub = mangas[key] ?: SManga.create().apply { url = request.sourceEntryId; title = "" }
        val list = runBlocking { source.getMangaUpdate(stub, emptyList(), fetchDetails = false, fetchChapters = true).chapters }
        val builder = Sandbox.ChapterList.newBuilder()
        for (chapter in list) {
            chapters[entryKey(key, chapter.url)] = chapter
            builder.addChapters(
                Sandbox.ChapterSummary.newBuilder()
                    .setSourceChapterId(chapter.url)
                    .setName(chapter.name)
                    // Widening the Float directly turns 19.1f into 19.100000381469727.
                    .setNumber(chapter.chapter_number.toString().toDouble())
                    .setUploadTimestamp(chapter.date_upload),
            )
        }
        builder.build()
    }

    override fun getPages(request: Sandbox.ChapterRequest, out: StreamObserver<Sandbox.PageList>) = call(out) {
        val source = sourceOf(request.extensionId) as? HttpSource ?: throw unimplemented()
        val key = entryKey(entryKey(request.extensionId, request.sourceEntryId), request.sourceChapterId)
        val chapter = chapters[key] ?: SChapter.create().apply { url = request.sourceChapterId; name = "" }
        val urls = runBlocking {
            val slots = Semaphore(3)
            source.getPageList(chapter).map { page ->
                async(Dispatchers.IO) {
                    if (page.imageUrl == null) page.imageUrl = slots.withPermit { source.getImageUrl(page) }
                    source.resolveImageUrl(page)
                }
            }.awaitAll()
        }
        Sandbox.PageList.newBuilder().addAllPageUrls(urls).build()
    }

    override fun getEpisodes(request: Sandbox.EntryRequest, out: StreamObserver<Sandbox.EpisodeList>) = call(out) {
        val source = sourceOf(request.extensionId) as? AnimeSource ?: throw unimplemented()
        val key = entryKey(request.extensionId, request.sourceEntryId)
        val stub = animes[key] ?: SAnime.create().apply { url = request.sourceEntryId; title = "" }
        val list = runBlocking { source.getAnimeEpisodeUpdate(stub, emptyList(), fetchDetails = false, fetchEpisodes = true).episodes }
        val builder = Sandbox.EpisodeList.newBuilder()
        for (episode in list) {
            episodes[entryKey(key, episode.url)] = episode
            builder.addEpisodes(
                Sandbox.EpisodeSummary.newBuilder()
                    .setSourceEpisodeId(episode.url)
                    .setName(episode.name)
                    .setNumber(episode.episode_number.toString().toDouble())
                    .setUploadTimestamp(episode.date_upload),
            )
        }
        builder.build()
    }

    override fun getSeasons(request: Sandbox.EntryRequest, out: StreamObserver<Sandbox.SeasonList>) = call(out) {
        val source = sourceOf(request.extensionId) as? AnimeSource ?: throw unimplemented()
        // Only asked of a title whose details had seasons; the cached model saying so may be gone.
        val stub = (animes[entryKey(request.extensionId, request.sourceEntryId)] ?: SAnime.create().apply { url = request.sourceEntryId; title = "" })
            .apply { fetch_type = FetchType.Seasons }
        val builder = Sandbox.SeasonList.newBuilder()
        for (season in runBlocking { source.getAnimeSeasonUpdate(stub, emptyList(), fetchDetails = false, fetchSeasons = true).seasons }) {
            animes[entryKey(request.extensionId, season.url)] = season
            builder.addSeasons(season.toDetails())
        }
        builder.build()
    }

    override fun getVideoStream(request: Sandbox.EpisodeRequest, out: StreamObserver<Sandbox.StreamInfo>) = call(out) {
        val source = sourceOf(request.extensionId) as? AnimeHttpSource ?: throw unimplemented()
        val key = entryKey(entryKey(request.extensionId, request.sourceEntryId), request.sourceEpisodeId)
        val episode = episodes[key] ?: SEpisode.create().apply { url = request.sourceEpisodeId; name = "" }
        val videos = runBlocking { AnimeVideoLoader.loadVideos(source, episode) }
        val preferred = videos.firstOrNull { it.preferred }
            ?: videos.firstOrNull { "localhost" in it.videoUrl || "127.0.0.1" in it.videoUrl }
            ?: videos.firstOrNull()
            ?: throw StatusRuntimeException(Status.NOT_FOUND.withDescription("no videos for episode ${request.sourceEpisodeId}"))
        streamInfo(preferred, videos)
    }

    private fun streamInfo(preferred: Video, all: List<Video>): Sandbox.StreamInfo {
        val info = Sandbox.StreamInfo.newBuilder()
            .setStreamUrl(preferred.videoUrl)
            .setQuality(preferred.videoTitle)
            .addAllSubtitles(subtitles(preferred))
            .putAllHeaders(headers(preferred))
        for (video in all) {
            info.addSources(
                Sandbox.VideoSource.newBuilder()
                    .setUrl(video.videoUrl)
                    .setLabel(video.videoTitle)
                    .setResolution(video.resolution ?: RESOLUTION.find(video.videoTitle)?.groupValues?.get(1)?.toIntOrNull() ?: 0)
                    .setPreferred(video === preferred || video.preferred)
                    .addAllSubtitles(subtitles(video))
                    .putAllHeaders(headers(video)),
            )
        }
        for (track in preferred.audioTracks) {
            info.addAudioTracks(Sandbox.AudioTrack.newBuilder().setUrl(track.url).setLang(track.lang))
        }
        for (ts in preferred.timestamps) {
            info.addTimestamps(
                Sandbox.SkipTimestamp.newBuilder()
                    .setStartMs((ts.start * 1000).toLong())
                    .setEndMs((ts.end * 1000).toLong())
                    .setName(ts.name)
                    .setType(ts.type.name.uppercase()),
            )
        }
        return info.build()
    }

    private fun subtitles(video: Video): List<Sandbox.SubtitleTrack> =
        video.subtitleTracks.map { Sandbox.SubtitleTrack.newBuilder().setUrl(it.url).setLang(it.lang).build() }

    private fun headers(video: Video): Map<String, String> =
        video.headers?.let { h -> h.names().associateWith { h[it] ?: "" } } ?: emptyMap()

    override fun getImageBytes(request: Sandbox.ImageRequest, out: StreamObserver<Sandbox.ImageData>) = call(out) {
        val (client, headers) = when (val source = sourceOf(request.extensionId)) {
            is HttpSource -> source.client to source.headers
            is AnimeHttpSource -> source.client to source.headers
            is LoadedNovelExtension -> network.client to okhttp3.Headers.headersOf("Referer", source.site)
            else -> throw unimplemented()
        }
        client.newCall(GET(request.imageUrl, headers)).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw StatusRuntimeException(Status.UNAVAILABLE.withDescription("image HTTP ${resp.code}"))
            }
            Sandbox.ImageData.newBuilder()
                .setData(com.google.protobuf.ByteString.copyFrom(resp.body.bytes()))
                .setContentType(resp.header("Content-Type") ?: "image/jpeg")
                .build()
        }
    }

    override fun getChapterText(request: Sandbox.ChapterRequest, out: StreamObserver<Sandbox.TextContent>) = call(out) {
        val novel = sourceOf(request.extensionId) as? LoadedNovelExtension ?: throw unimplemented()
        val html = runBlocking { novel.parseChapter(request.sourceChapterId) }
        Sandbox.TextContent.newBuilder().setContent(html).setFormat("html").build()
    }

    override fun getSourcePreferences(request: Sandbox.GetSourcePreferencesRequest, out: StreamObserver<Sandbox.GetSourcePreferencesResponse>) {
        out.reply(Sandbox.GetSourcePreferencesResponse.getDefaultInstance())
    }

    override fun setSourcePreference(request: Sandbox.SetSourcePreferenceRequest, out: StreamObserver<Sandbox.Empty>) {
        out.onError(unimplemented())
    }

    // Every language of the extension, under the ids Tsunagu gives them.
    private fun load(file: File, packageName: String): List<Hosted> {
        if (file.extension == "js") {
            val plugin = runBlocking { NovelPluginLoader.load(context, packageName, file.readText()) }
            return register(listOf(Hosted(packageName, packageName, plugin.version, plugin)))
        }

        // Android only loads code from files the app can't write, so each APK gets a read-only copy.
        val copy = copyOf(packageName)
        if (file != copy) {
            if (copy.exists()) {
                copy.setWritable(true, false)
                copy.delete()
            }
            file.copyTo(copy)
            copy.setWritable(false, false)
        }

        val hosted = try {
            val ext = ExtensionLoader.loadManga(context, copy)
            ext.languages.map { (id, source) -> Hosted(id, ext.packageName, ext.versionName, source) }
        } catch (e: ExtensionLoadException) {
            val ext = runCatching { ExtensionLoader.loadAnime(context, copy) }.getOrElse { throw e }
            ext.languages.map { (id, source) -> Hosted(id, ext.packageName, ext.versionName, source) }
        }
        return register(hosted)
    }

    // The languages of one extension share its class loader, so a new copy replaces all of them.
    private fun register(hosted: List<Hosted>): List<Hosted> = synchronized(loaded) {
        val packageName = hosted.first().packageName
        loaded.keys.removeAll { extensionPackage(it) == packageName }
        hosted.forEach { loaded[it.id] = it }
        hosted
    }

    private fun copyOf(packageName: String) = File(codeDir, "$packageName.apk")

    // The core loads an uploaded extension once; after a restart it comes back from the host's copy.
    private fun reload(extensionId: String): Hosted? {
        val packageName = extensionPackage(extensionId)
        synchronized(reloading.computeIfAbsent(packageName) { Any() }) {
            if (loaded.keys.none { extensionPackage(it) == packageName }) {
                listOf(copyOf(packageName), NovelPluginCache.file(context, packageName)).firstOrNull { it.exists() }?.let { file ->
                    runCatching { load(file, packageName) }.onFailure { Log.w(TAG, "reloading $packageName failed", it) }
                }
            }
            return loaded[extensionId]
        }
    }

    private fun sourceOf(extensionId: String): Any =
        (loaded[extensionId] ?: reload(extensionId))?.source
            ?: throw StatusRuntimeException(Status.NOT_FOUND.withDescription("extension not found: $extensionId"))

    private fun mangaPage(extensionId: String, list: List<SManga>, hasNext: Boolean): Sandbox.SearchResponse {
        val builder = Sandbox.SearchResponse.newBuilder().setHasNextPage(hasNext)
        for (manga in list) {
            mangas[entryKey(extensionId, manga.url)] = manga
            builder.addResults(
                Sandbox.EntrySummary.newBuilder()
                    .setSourceEntryId(manga.url)
                    .setTitle(manga.title)
                    .setCoverUrl(manga.thumbnail_url ?: "")
                    .addAllGenres(splitGenres(manga.genre)),
            )
        }
        return builder.build()
    }

    private fun novelPage(list: List<NovelItem>): Sandbox.SearchResponse =
        Sandbox.SearchResponse.newBuilder()
            .setHasNextPage(list.isNotEmpty())
            .addAllResults(
                list.map {
                    Sandbox.EntrySummary.newBuilder().setSourceEntryId(it.path).setTitle(it.name).setCoverUrl(it.cover ?: "").build()
                },
            )
            .build()

    private fun animePage(extensionId: String, list: List<SAnime>, hasNext: Boolean): Sandbox.SearchResponse {
        val builder = Sandbox.SearchResponse.newBuilder().setHasNextPage(hasNext)
        for (anime in list) {
            animes[entryKey(extensionId, anime.url)] = anime
            builder.addResults(
                Sandbox.EntrySummary.newBuilder()
                    .setSourceEntryId(anime.url)
                    .setTitle(anime.title)
                    .setCoverUrl(anime.thumbnail_url ?: "")
                    .addAllGenres(splitGenres(anime.genre)),
            )
        }
        return builder.build()
    }

    // Sources often leave fields like the title unset on a details fetch; keep what the stub already had.
    private fun SManga.mergeDetailsFrom(from: SManga) {
        orNull { from.title }?.takeIf { it.isNotBlank() }?.let { title = it }
        from.artist?.let { artist = it }
        from.author?.let { author = it }
        from.description?.let { description = it }
        from.genre?.let { genre = it }
        if (from.status != SManga.UNKNOWN) status = from.status
        from.thumbnail_url?.let { thumbnail_url = it }
        orNull { from.memo }?.takeIf { it.isNotEmpty() }?.let { memo = it }
        initialized = true
    }

    private fun SAnime.mergeDetailsFrom(from: SAnime) {
        orNull { from.title }?.takeIf { it.isNotBlank() }?.let { title = it }
        from.artist?.let { artist = it }
        from.author?.let { author = it }
        from.description?.let { description = it }
        from.genre?.let { genre = it }
        if (from.status != 0) status = from.status
        from.thumbnail_url?.let { thumbnail_url = it }
        fetch_type = from.fetch_type
        season_number = from.season_number
        from.memo?.takeIf { it.isNotEmpty() }?.let { memo = it }
        initialized = true
    }

    private fun <T> orNull(get: () -> T): T? = try { get() } catch (_: UninitializedPropertyAccessException) { null }

    private fun SManga.toDetails(): Sandbox.EntryDetails =
        Sandbox.EntryDetails.newBuilder()
            .setSourceEntryId(url)
            .setTitle(title)
            .setDescription(description ?: "")
            .setCoverUrl(thumbnail_url ?: "")
            .addAllAuthors(listOfNotNull(author).filter { it.isNotBlank() })
            .addAllArtists(listOfNotNull(artist).filter { it.isNotBlank() })
            .addAllGenres(splitGenres(genre))
            .setStatus(statusName(status))
            .build()

    private fun SAnime.toDetails(): Sandbox.EntryDetails =
        Sandbox.EntryDetails.newBuilder()
            .setSourceEntryId(url)
            .setTitle(title)
            .setDescription(description ?: "")
            .setCoverUrl(thumbnail_url ?: "")
            .addAllAuthors(listOfNotNull(author).filter { it.isNotBlank() })
            .addAllGenres(splitGenres(genre))
            .setStatus(statusName(status))
            .setHasSeasons(fetch_type == FetchType.Seasons)
            .build()

    private fun Hosted.toProto(): Sandbox.Extension =
        Sandbox.Extension.newBuilder()
            .setId(id)
            .setName(packageName)
            .setVersion(version)
            .setContentType(contentType)
            .setLang(source.sourceLang())
            .setSupportsLatest(
                when (source) {
                    is CatalogueSource -> source.supportsLatest
                    is AnimeCatalogueSource -> source.supportsLatest
                    else -> false
                },
            )
            .setSourceId(
                when (source) {
                    is Source -> source.id
                    is AnimeSource -> source.id
                    else -> 0L
                },
            )
            .build()

    private fun Any.sourceName(): String = when (this) {
        is Source -> name
        is AnimeSource -> name
        is LoadedNovelExtension -> name
        else -> ""
    }

    private fun Any.sourceLang(): String = when (this) {
        is CatalogueSource -> lang
        is AnimeCatalogueSource -> lang
        is LoadedNovelExtension -> lang
        else -> "all"
    }
    private fun statusName(status: Int): String = when (status) {
        SManga.ONGOING -> "Ongoing"
        SManga.COMPLETED -> "Completed"
        SManga.LICENSED -> "Licensed"
        SManga.PUBLISHING_FINISHED -> "Publishing Finished"
        SManga.CANCELLED -> "Cancelled"
        SManga.ON_HIATUS -> "On Hiatus"
        else -> ""
    }

    private fun splitGenres(genre: String?): List<String> =
        genre.orEmpty().split(Regex("[,;/|]")).map { it.trim() }.filter { it.isNotEmpty() }

    private fun entryKey(scope: String, id: String) = "$scope\u0000$id"

    private fun unimplemented() = StatusRuntimeException(Status.UNIMPLEMENTED)

    private fun <T> call(out: StreamObserver<T>, block: () -> T) {
        val result = try {
            block()
        } catch (e: StatusRuntimeException) {
            out.onError(e)
            return
        } catch (e: Throwable) {
            Log.w(TAG, "extension call failed", e)
            out.onError(StatusRuntimeException(Status.INTERNAL.withDescription(e.message ?: e.javaClass.simpleName).withCause(e)))
            return
        }
        out.reply(result)
    }

    private fun <T> StreamObserver<T>.reply(value: T) {
        onNext(value)
        onCompleted()
    }
}

/** A thread-safe map that drops its least recently used entry past [max] entries. */
internal class LruMap<V>(private val max: Int) {
    private val map = object : LinkedHashMap<String, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?) = size > max
    }

    @Synchronized operator fun get(key: String): V? = map[key]

    @Synchronized operator fun set(key: String, value: V) {
        map[key] = value
    }

    @Synchronized fun size(): Int = map.size
}
