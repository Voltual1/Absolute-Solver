package com.a10miaomiao.bilimiao.comm.delegate.player

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.DisplayCutout
import android.view.WindowManager
import android.webkit.CookieManager
import android.widget.ImageView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.registerReceiver
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.source.ConcatenatingMediaSource
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.a10miaomiao.bilimiao.comm.BilimiaoCommApp
import com.a10miaomiao.bilimiao.comm.datastore.SettingConstants
import com.a10miaomiao.bilimiao.comm.datastore.SettingPreferences
import com.a10miaomiao.bilimiao.comm.delegate.helper.PicInPicHelper
import com.a10miaomiao.bilimiao.comm.delegate.helper.StatusBarHelper
import com.a10miaomiao.bilimiao.comm.delegate.player.entity.PlayerSourceIds
import com.a10miaomiao.bilimiao.comm.delegate.player.entity.PlayerSourceInfo
import com.a10miaomiao.bilimiao.comm.delegate.theme.ThemeDelegate
import com.a10miaomiao.bilimiao.comm.dialogx.showTop
import com.a10miaomiao.bilimiao.comm.entity.player.SubtitleJsonInfo
import com.a10miaomiao.bilimiao.comm.exception.AreaLimitException
import com.a10miaomiao.bilimiao.comm.exception.DabianException
import com.a10miaomiao.bilimiao.comm.network
import com.a10miaomiao.bilimiao.comm.network.MiaoHttp
import com.a10miaomiao.bilimiao.comm.network.MiaoHttp.Companion.json
import com.a10miaomiao.bilimiao.comm.player.BilimiaoPlayerManager
import com.a10miaomiao.bilimiao.comm.proxy.ProxyServerInfo
import com.a10miaomiao.bilimiao.comm.store.AppStore
import com.a10miaomiao.bilimiao.comm.store.PlayListStore
import com.a10miaomiao.bilimiao.comm.store.PlayerStore
import com.a10miaomiao.bilimiao.comm.store.UserLibraryStore
import com.a10miaomiao.bilimiao.comm.store.UserStore
import com.a10miaomiao.bilimiao.comm.utils.NumberUtil
import com.a10miaomiao.bilimiao.comm.utils.UrlUtil
import com.a10miaomiao.bilimiao.comm.utils.miaoLogger
import com.a10miaomiao.bilimiao.config.config
import com.a10miaomiao.bilimiao.service.PlaybackService
import com.a10miaomiao.bilimiao.store.WindowStore
import com.a10miaomiao.bilimiao.widget.player.DanmakuVideoPlayer
import com.a10miaomiao.bilimiao.widget.player.media3.ExoMediaSourceInterceptListener
import com.a10miaomiao.bilimiao.widget.player.media3.ExoSourceManager
import com.a10miaomiao.bilimiao.widget.scaffold.getScaffoldView
import com.google.common.util.concurrent.MoreExecutors
import com.kongzue.dialogx.dialogs.PopTip
import com.shuyu.gsyvideoplayer.utils.GSYVideoType
import com.shuyu.gsyvideoplayer.video.base.GSYVideoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.UnknownHostException

class PlayerDelegate2(
    private var activity: AppCompatActivity,
    private val userStore: UserStore,
    private val playerStore: PlayerStore,
    private val userLibraryStore: UserLibraryStore,
    private val windowStore: WindowStore,
    private val themeDelegate: ThemeDelegate,
    private val statusBarHelper: StatusBarHelper,
    private val appStore: AppStore,
    private val playListStore: PlayListStore,
) : BasePlayerDelegate, ExoMediaSourceInterceptListener {

    val DEFAULT_REFERER = "https://www.bilibili.com/"
    val DEFAULT_USER_AGENT = "Bilibili Freedoooooom/MarkII"

    val views by lazy { PlayerViews(activity) }
    val controller by lazy {
        PlayerController(
            activity = activity,
            delegate = this,
            scope = playerCoroutineScope,
            userStore = userStore,
            appStore = appStore,
            playerStore = playerStore,
            playListStore = playListStore,
            statusBarHelper = statusBarHelper,
        )
    }
    val errorMessageBoxController by lazy {
        ErrorMessageBoxController(activity, this)
    }
    val areaLimitBoxController by lazy {
        AreaLimitBoxController(activity, this)
    }
    val completionBoxController by lazy {
        CompletionBoxController(activity, this)
    }
    val loadingBoxController by lazy {
        LoadingBoxController(activity, this)
    }
    val scaffoldApp by lazy { activity.getScaffoldView() }

    var picInPicHelper: PicInPicHelper? = null
        private set

    var playerSourceInfo: PlayerSourceInfo? = null

    val MAX_QUALITY_NOT_LOGIN = 48
    val MAX_QUALITY_NOT_VIP = 80
    var quality = 64
    var fnval = 4048

    var speed = 1f
    private var lastPosition = 0L
    private val playerCoroutineScope = PlayerCoroutineScope()

    private var lastReportProgress = 0L
    private var lastBackPressedTime = 0L

    var playerSource: BasePlayerSource? = null
        private set(value) {
            field = value
            if (value != null) {
                playerStore.setPlayerSource(value)
            } else {
                playerStore.clearPlayerInfo()
            }
        }
    val playerSourceId get() = playerSource?.id ?: ""

    private val broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    if (isPlaying())
                        views.videoPlayer?.onVideoPause()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        playerCoroutineScope.onCreate()
        initPlayer()
        val intentFilter = IntentFilter().apply {
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(Intent.ACTION_MEDIA_BUTTON)
        }
        registerReceiver(
            activity,
            broadcastReceiver,
            intentFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        views.videoPlayer?.let { player ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                picInPicHelper = PicInPicHelper(activity, player)
            }
            player.subtitleLoader = this::loadSubtitleData
            player.subtitleSourceSelector = controller::getDefaultSubtitle
            player.isReleaseWhenLossAudio = true
        }
        controller.initController()

        themeDelegate.observeTheme(activity, Observer {
            val themeColor = it.toInt()
            views.videoPlayer?.updateThemeColor(activity, themeColor)
            areaLimitBoxController.updateThemeColor(themeColor)
            errorMessageBoxController.updateThemeColor(themeColor)
            completionBoxController.updateThemeColor(themeColor)
        })

        if (isPlaying()) {
            loadingBoxController.hideLoading()
            areaLimitBoxController.hide()
            errorMessageBoxController.hide()
            completionBoxController.hide()
        }
    }

    private fun startPlaybackService() {
        val instance = PlaybackService.instance
        if (instance == null) {
            val sessionToken = SessionToken(
                activity,
                ComponentName(activity, PlaybackService::class.java)
            )
            val mediaControllerFuture = MediaController.Builder(activity, sessionToken).buildAsync()
            mediaControllerFuture.addListener( {
                PlaybackService.instance?.setPlayerDelegate(this@PlayerDelegate2)
            }, MoreExecutors.directExecutor())
        } else {
            instance.setPlayerDelegate(this)
        }
    }

    override fun onResume() {
        startPlaybackService()
    }

    override fun onPause() {

    }

    override fun onStart() {
        val player = views.videoPlayer ?: return
        if (!controller.isBackgroundPlay && player.isInPlayingState) {
            player.onVideoResume()
        } else if (controller.isBackgroundPlay && isPlaying()) {
            player.onVideoResume(false)
        }
    }

    override fun onStop() {
        val player = views.videoPlayer ?: return
        if (!controller.isBackgroundPlay && player.isInPlayingState) {
            player.onVideoPause()
        }
    }

    override fun onDestroy() {
        playerCoroutineScope.onDestroy()
        activity.unregisterReceiver(broadcastReceiver)
    }

    override fun onBackPressed(): Boolean {
        if (views.videoPlayer?.isLock == true) {
            return true
        }
        if (scaffoldApp.fullScreenPlayer) {
            controller.onBackClick()
            return true
        }
        if (scaffoldApp.showPlayer) {
            val now = System.currentTimeMillis()
            if (now - lastBackPressedTime > 2000) {
                PopTip.show("再按一次退出播放")
                lastBackPressedTime = now
            } else {
                closePlayer()
                lastBackPressedTime = 0
            }
            return true
        }
        return false
    }

    @OptIn(markerClass = [UnstableApi::class])
    private fun initPlayer() {
        BilimiaoPlayerManager.initConfig()
        GSYVideoType.setRenderType(GSYVideoType.TEXTURE)
        ExoSourceManager.setExoMediaSourceInterceptListener(this)
    }

    @OptIn(markerClass = [UnstableApi::class])
    override fun getMediaSource(
        dataSource: String,
        preview: Boolean,
        cacheEnable: Boolean,
        isLooping: Boolean,
        cacheDir: File?
    ): MediaSource? {
        val dataSourceArr = dataSource.split("\n")
        val mediaMetadata = getMediaMetadata(dataSource)
        val header = playerSourceInfo?.header ?: emptyMap()
        val userAgent = header["User-Agent"] ?: DEFAULT_USER_AGENT
        return when (dataSourceArr[0]) {
            "[local-merging]" -> {
                val localSourceFactory = DefaultDataSource.Factory(activity)
                val videoMedia = MediaItem.Builder().apply {
                    setUri(dataSourceArr[1])
                    mediaMetadata?.let(::setMediaMetadata)
                }.build()
                val audioMedia = MediaItem.Builder().apply {
                    setUri(dataSourceArr[2])
                    mediaMetadata?.let(::setMediaMetadata)
                }.build()
                MergingMediaSource(
                    ProgressiveMediaSource.Factory(localSourceFactory)
                        .createMediaSource(videoMedia),
                    ProgressiveMediaSource.Factory(localSourceFactory)
                        .createMediaSource(audioMedia)
                )
            }

            "[merging]" -> {
                val dataSourceFactory = DefaultHttpDataSource.Factory()
                dataSourceFactory.setUserAgent(userAgent)
                dataSourceFactory.setDefaultRequestProperties(header)
                val videoMedia = MediaItem.Builder().apply {
                    setUri(dataSourceArr[1])
                    mediaMetadata?.let(::setMediaMetadata)
                }.build()
                val audioMedia = MediaItem.Builder().apply {
                    setUri(dataSourceArr[2])
                    mediaMetadata?.let(::setMediaMetadata)
                }.build()
                MergingMediaSource(
                    ProgressiveMediaSource.Factory(dataSourceFactory)
                        .createMediaSource(videoMedia),
                    ProgressiveMediaSource.Factory(dataSourceFactory)
                        .createMediaSource(audioMedia)
                )
            }

            "[concatenating]" -> {
                val dataSourceFactory = DefaultHttpDataSource.Factory()
                dataSourceFactory.setUserAgent(userAgent)
                dataSourceFactory.setDefaultRequestProperties(header)
                ConcatenatingMediaSource().apply {
                    for (i in 1 until dataSourceArr.size) {
                        val mediaItem = MediaItem.Builder().apply {
                            setUri(dataSourceArr[i])
                            mediaMetadata?.let(::setMediaMetadata)
                        }.build()
                        addMediaSource(
                            ProgressiveMediaSource.Factory(dataSourceFactory)
                                .createMediaSource(mediaItem)
                        )
                    }
                }
            }

            "[dash-mpd]" -> {
                val dataSourceFactory = DefaultHttpDataSource.Factory()
                dataSourceFactory.setUserAgent(userAgent)
                dataSourceFactory.setDefaultRequestProperties(header)
                val uri = Uri.parse(dataSourceArr[1])
                val dashStr = dataSourceArr[2]
                val dashManifest =
                    DashManifestParser().parse(uri, dashStr.toByteArray().inputStream())
                val mediaSource = DashMediaSource.Factory(dataSourceFactory)
                    .createMediaSource(dashManifest)
                mediaMetadata?.let {
                    mediaSource.updateMediaItem(
                        MediaItem.Builder()
                            .setMediaMetadata(it)
                            .build()
                    )
                }
                mediaSource
            }
            else -> {
                return null
            }
        }
    }

    override fun getMediaMetadata(dataSource: String): MediaMetadata? {
        return playerSource?.let {
            val artworkUri = Uri.parse(UrlUtil.autoHttps(it.coverUrl) + "@300w_300h_1c_")
            val metaData = MediaMetadata.Builder()
                .setTitle(it.title)
                .setArtworkUri(artworkUri)
                .setAlbumTitle(it.ownerName)
                .build()
            return metaData
        } ?: null
    }

    @UnstableApi
    override fun getHttpDataSourceFactory(
        userAgent: String,
        listener: TransferListener?,
        connectTimeoutMillis: Int,
        readTimeoutMillis: Int,
        mapHeadData: Map<String, String>,
        allowCrossProtocolRedirects: Boolean
    ): DataSource.Factory? {
        return null
    }

    internal fun historyReport(currentPosition: Long) {
        if (currentPosition > 0 && currentPosition - lastReportProgress < 5000) {
            return
        }
        lastReportProgress = currentPosition
        activity.lifecycleScope.launch(Dispatchers.IO) {
            playerSource?.historyReport(currentPosition / 1000)
        }
    }

    private fun setThumbImageView(coverUrl: String) {
        views.videoPlayer?.thumbImageView = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            network(coverUrl)
        }
    }

    fun changedSpeed(newSpeed: Float) {
        if (speed != newSpeed) {
            lastPosition = views.videoPlayer?.currentPositionWhenPlaying ?: 0L
            speed = newSpeed
            views.videoPlayer?.setSpeed(speed, true)
            PopTip.show("已切换到${speed}倍速").showTop()
            playerCoroutineScope.launch(Dispatchers.IO) {
                SettingPreferences.edit(activity) {
                    it[PlayerSpeed] = newSpeed
                }
            }
        }
    }

    fun changedQuality(newQuality: Int) {
        if (quality != newQuality) {
            lastPosition = views.videoPlayer?.currentPositionWhenPlaying ?: 0L
            quality = newQuality
            PopTip.show("正在切换清晰度").showTop()
            playerCoroutineScope.launch(Dispatchers.Main) {
                loadPlayerSource(
                    isChangedQuality = true
                )
                SettingPreferences.edit(activity) {
                    it[PlayerQuality] = newQuality
                }
            }
        }
    }

    suspend fun loadPlayerSource(
        isChangedQuality: Boolean = false
    ) {
        val source = playerSource ?: return
        val player = views.videoPlayer ?: return
        try {
            loadingBoxController.print("装载弹幕数据...")
            val danmukuParser = withContext(Dispatchers.IO) {
                source.getDanmakuParser()
            }
            loadingBoxController.println("成功")
            loadingBoxController.print("获取视频信息...")
            val sourceInfo = withContext(Dispatchers.IO) {
                source.getPlayerUrl(quality, fnval)
            }
            quality = sourceInfo.quality
            playerSourceInfo = sourceInfo
            loadingBoxController.print("成功")
            player.releaseDanmaku()
            player.danmakuParser = danmukuParser
            player.setUp(
                sourceInfo.url,
                false,
                null,
                sourceInfo.header,
                source.title
            )
            loadingBoxController.hideLoading()
            if (lastPosition > 0L) {
                player.seekOnStart = lastPosition
                lastPosition = 0L
            } else if (
                sourceInfo.lastPlayCid == source.id
                && !source.isLoop
                && sourceInfo.lastPlayTime > 0L
                && sourceInfo.lastPlayTime < sourceInfo.duration - 10000
            ) {
                player.seekOnStart = sourceInfo.lastPlayTime
                lastPosition = 0L
                val lastTimeStr = NumberUtil.converDuration(sourceInfo.lastPlayTime / 1000)
                controller.postPrepared(sourceInfo.lastPlayCid) {
                    PopTip.show("自动恢复:$lastTimeStr", "重新开始")
                        .showTop()
                        .showLong()
                        .setButton { dialog, v ->
                            views.videoPlayer?.startPlayLogic()
                            false
                        }
                }
            } else if (sourceInfo.lastPlayCid == source.id) {
                historyReport(0L)
            }
            lastReportProgress = 0L
            player.startPlayLogic()
            player.requestLayout()

            if (isChangedQuality) {
                if (sourceInfo.quality == quality) {
                    PopTip.show("已切换至【${sourceInfo.description}】").showTop()
                } else {
                    PopTip.show("清晰度切换失败").showTop()
                }
            } else {
                player.subtitleSourceList = withContext(Dispatchers.IO) {
                    source.getSubtitles().map {
                        DanmakuVideoPlayer.SubtitleSourceInfo(
                            id = it.id,
                            lan = it.lan,
                            lan_doc = it.lan_doc,
                            subtitle_url = it.subtitle_url,
                            ai_status = it.ai_status,
                        )
                    }
                }
            }
        } catch (e: DabianException) {
            errorMessageBoxController.show("少儿不宜，禁止观看", canRetry = false)
        } catch (e: AreaLimitException) {
            (playerSource as? BangumiPlayerSource)?.let {
                areaLimitBoxController.show(it)
            } ?: errorMessageBoxController.show("抱歉你所在的地区不可观看！")
        } catch (e: UnknownHostException) {
            errorMessageBoxController.show("无法连接到御坂网络")
        } catch (e: Exception) {
            e.printStackTrace()
            errorMessageBoxController.show(e.message ?: e.toString())
        }
    }


    private fun loadSubtitleData(subtitleUrl: String) {
        if (subtitleUrl.isBlank()) {
            return
        }
        playerCoroutineScope.launch(Dispatchers.IO) {
            try {
                val res = MiaoHttp.request {
                    url = UrlUtil.autoHttps(subtitleUrl)
                }.awaitCall().json<SubtitleJsonInfo>()
                views.videoPlayer?.subtitleBody = res.body.map {
                    DanmakuVideoPlayer.SubtitleItemInfo(
                        from = (it.from * 1000).toLong(),
                        to = (it.to * 1000).toLong(),
                        content = it.content,
                    )
                }
            } catch (e: Throwable) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    PopTip.show(e.message.toString()).showTop()
                }
            }
        }
    }

    fun reloadPlayer() {
        lastPosition = views.videoPlayer?.currentPositionWhenPlaying ?: 0L
        playerCoroutineScope.launch(Dispatchers.Main) {
            playerSource?.defaultPlayerSource?.let {
                it.lastPlayCid = ""
                it.lastPlayTime = 0L
            }
            loadPlayerSource()
        }
    }

    override fun openPlayer(source: BasePlayerSource) {
        loadingBoxController.showLoading(source.title, source.coverUrl)
        loadingBoxController.print("初始化播放器...")
        completionBoxController.hide()
        errorMessageBoxController.hide()
        areaLimitBoxController.hide()
        lastPosition = 0L
        if (playerSource != null) {
            views.videoPlayer?.release()
            playerCoroutineScope.onDestroy()
            playerSource = null
        }
        playerCoroutineScope.onCreate()
        playerSource = source
        scaffoldApp.showPlayer = true
        setThumbImageView(source.coverUrl)
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        loadingBoxController.println("成功")
        playerCoroutineScope.launch(Dispatchers.Main) {
            SettingPreferences.getData(activity) {
                fnval = it[PlayerFnval] ?: SettingConstants.PLAYER_FNVAL_DASH
                quality = it[PlayerQuality] ?: 64
                if (!userStore.isLogin() && quality > MAX_QUALITY_NOT_LOGIN) {
                    quality = MAX_QUALITY_NOT_LOGIN
                } else if (!userStore.isVip() && quality > MAX_QUALITY_NOT_VIP) {
                    quality = MAX_QUALITY_NOT_VIP
                }
                speed = it[PlayerSpeed] ?: 1f
            }
            loadPlayerSource()
            views.videoPlayer?.setSpeed(speed, true)
            if (speed != 1f) {
                PopTip.show("注意，当前为${speed}倍速").showTop()
            }
        }
        controller.checkIsPlayerDefaultFull()
        views.videoPlayer?.let { player ->
            if (source is VideoPlayerSource && source.pages.size > 1) {
                player.setExpandButtonText("分P")
                player.showExpandButton()
            } else if (source is BangumiPlayerSource && source.episodes.size > 1) {
                player.setExpandButtonText("剧集")
                player.showExpandButton()
            } else {
                player.hideExpandButton()
            }
        }
        if (source is VideoPlayerSource) {
            userLibraryStore.appendHistory(
                UserLibraryStore.HistoryInfo(
                    aid = source.aid.toLong(),
                    title = source.mainTitle,
                    cover = source.coverUrl,
                    viewAt = System.currentTimeMillis(),
                )
            )
        }
    }

    override fun closePlayer() {
        scaffoldApp.showPlayer = false
        playerCoroutineScope.onDestroy()
        playerSource = null
        playerSourceInfo = null

        views.videoPlayer?.release()
        views.videoPlayer?.hideExpandButton()
        lastPosition = 0L

        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun isPlaying(): Boolean {
        val player = views.videoPlayer ?: return false
        return player.currentState == GSYVideoPlayer.CURRENT_STATE_PLAYING ||
                player.currentState == GSYVideoPlayer.CURRENT_STATE_PREPAREING ||
                player.currentState == GSYVideoPlayer.CURRENT_STATE_PLAYING_BUFFERING_START
    }

    override fun isPause(): Boolean {
        val player = views.videoPlayer ?: return false
        return player.currentState == GSYVideoPlayer.CURRENT_STATE_PAUSE
    }

    override fun isOpened(): Boolean {
        return scaffoldApp.showPlayer
    }

    override fun setWindowInsets(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        displayCutoutTop: Int
    ) {
        val player = views.videoPlayer
        if (player != null) {
            player.setWindowInsets(left, top, right, bottom, displayCutoutTop)
            if (player.mode == DanmakuVideoPlayer.PlayerMode.FULL) {
                loadingBoxController.setWindowInsets(left, top, right, bottom)
            } else if (player.mode == DanmakuVideoPlayer.PlayerMode.SMALL_FLOAT) {
                loadingBoxController.setWindowInsets(0, 0, 0, 0)
            } else {
                loadingBoxController.setWindowInsets(left, 0, right, 0)
            }
        } else {
            loadingBoxController.setWindowInsets(left, 0, right, 0)
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration?
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            picInPicHelper?.onPictureInPictureModeChanged(isInPictureInPictureMode)
            val player = views.videoPlayer
            if (isInPictureInPictureMode) {
                player?.hideController()
                player?.isPicInPicMode = true
                scaffoldApp.fullScreenPlayer = true
            } else {
                scaffoldApp.fullScreenPlayer =
                    player?.mode == DanmakuVideoPlayer.PlayerMode.FULL
                player?.isPicInPicMode = false
            }
            playerCoroutineScope.launch {
                SettingPreferences.getData(activity) {
                    controller.initVideoSetting(it)
                    controller.initDanmakuContext(it)
                }
            }
        }
    }


    override fun onConfigurationChanged(newConfig: Configuration) {
        controller.updatePlayerMode(newConfig)
        if (scaffoldApp.orientation != newConfig.orientation) {
            controller.onChangedScreenOrientation(newConfig.orientation)
        }
    }

    override fun getSourceIds(): PlayerSourceIds {
        return playerSource?.getSourceIds() ?: PlayerSourceIds()
    }

    override fun currentPosition(): Long {
        return views.videoPlayer?.currentPosition ?: 0L
    }

    override fun sendDanmaku(
        type: Int,
        danmakuText: String,
        danmakuTextSize: Float,
        danmakuTextColor: Int,
        danmakuPosition: Long,
    ) {
        val dispDensity = activity.resources.displayMetrics.density
        val danmaku = controller.createDanmaku(type).apply {
            text = danmakuText
            textColor = danmakuTextColor
            textSize = danmakuTextSize * (dispDensity - 0.6f);
            time = danmakuPosition
            borderColor = 0xFFFFFFFF.toInt()
        }
        views.videoPlayer?.addDanmaku(danmaku)
        if (!isPlaying()) {
            views.videoPlayer?.onVideoResume()
        }
    }

    override fun setProxy(proxyServer: ProxyServerInfo, uposHost: String) {
        playerSource?.let {
            it.proxyServer = proxyServer
            it.uposHost = uposHost
            openPlayer(it)
        }
    }

    fun getVideoRatio(): Float? {
        return (playerSourceInfo ?: playerSource?.defaultPlayerSource)?.screenProportion
    }

    fun setHoldStatus(isHold: Boolean) {
        views.videoPlayer?.setHoldStatus(isHold)
        completionBoxController.setHoldStatus(isHold)
    }
}