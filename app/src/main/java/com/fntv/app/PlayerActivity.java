package com.fntv.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Display;
import android.view.Window;
import android.view.WindowManager;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import android.content.pm.ActivityInfo;
import com.fntv.app.api.FnApiManager;
import com.fntv.app.api.model.*;
import com.google.android.exoplayer2.*;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.source.DefaultMediaSourceFactory;

import com.google.android.exoplayer2.extractor.DefaultExtractorsFactory;
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector;
import com.google.android.exoplayer2.ui.PlayerView;
import com.google.android.exoplayer2.ui.CaptionStyleCompat;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class PlayerActivity extends AppCompatActivity {

    private PlayerView playerView;
    private SimpleExoPlayer player;
    private TextView tvBuffering, tvTime, tvBufferState, infoText;
    private SeekBar seekBar;
    private Button btnPlayPause, btnRewind, btnForward, btnSpeed, btnRatio, btnInfo, btnCloseInfo, btnEpisodeList, btnNextEp, btnBack, btnDanmu, btnHdrToggle, btnQuality;
    private ImageView btnLock;
    private TextView tvTitle, tvDanmuStatus, tvDanmuMatch, tvSpeedHint, infoTextAudio, infoTextExtra;
    private Button btnCloudMode, btnBrightness, btnSkip;
    private boolean introSkipped = false, outroSkipped = false;
    private float speedBeforeLongPress = 1.0f;
    private DanmuView danmuView;
    private View controller, infoPanel, topBar;
    private boolean isLocked = false;
    private DanmuManager danmuManager;
    private QualitySelectHelper qualityHelper;
    private SubtitleMergeOverlay subtitleMerge;
    private SubtitleStyleManager subtitleStyleManager;
    private DefaultTrackSelector trackSelector;
    private float fontScale = 1f;
    private GridLayout settingsPanel;
    private Button activeTab;
    private final java.util.List<Button> tabButtons = new java.util.ArrayList<>();
    private final java.util.Map<Integer, Integer> originalVisibility = new java.util.HashMap<>();
    private final java.util.Map<Integer, Integer> naturalVisibility = new java.util.HashMap<>();
    private final java.util.Map<Integer, View> panelViews = new java.util.HashMap<>();
    private View panelDanmuBtn, panelLockBtn;
    private boolean filteringPanel;

    private Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable infoRefreshR = new Runnable() {
        @Override public void run() {
            if (infoVis) {
                updateInfo();
                handler.postDelayed(this, 1000);
            }
        }
    };
    private String itemGuid, baseUrl, itemTitle, itemTV, itemPoster, itemCategory, parentGuid, itemType;
    private long itemDuration;
    private FnApiManager apiManager;
    private String mediaGuid, videoGuid, audioGuid, subtitleGuid, resolution;
    private boolean seeked = false, ctrlVis = false, infoVis = false;
    private long seekTs = 0;
    private float[] speeds = {1.0f, 1.25f, 1.5f, 2.0f, 0.5f, 0.75f};
    private int speedIdx = 0, ratioIdx = 0;
    private boolean isHwDecode = true;
    private EpisodeManager episodeManager;
    private int seasonNumber = 1;
    private CloudStreamManager cloudStreamManager;
    private boolean useHls = false;
    private int seekStep = 10000;
    private int bufferTimeMs = 30000;
    private int streamBitrate = 0; // bps 来自 stream API
    private Runnable seekCommitR;
    private long pendingSeekMs = -1;
    private String lastBufferLabel = "";
    private int lastBufferColor = 0;
    private String savedPlaybackUrl = null; // 当前播放地址（用于硬解失败后切软解重试）
    private String customQualityRes = "";   // 非原画时的分辨率
    private int customQualityBitrate = 0;   // 非原画时的码率
    private String customPlayLink = "";     // 非原画时的 play_link
    private static final String TAG = "Player";
    private int c(int res) {
        return androidx.core.content.ContextCompat.getColor(this, res);
    }

    private float dimen(int res) {
        return getResources().getDimension(res) * fontScale;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }


    private static final int[] RATIO_MODES = {0, 1, 2};
    private static final String[] RATIO_LABELS = {"适应", "拉伸", "缩放"};
    private String actualVideoDecoder = "";
    private String actualAudioDecoder = "";
    // 流 API 探测数据
    private String streamVCodec = "", streamVProfile = "", streamVPixFmt = "", streamVColor = "", streamVFps = "";
    private int streamVWidth = 0, streamVHeight = 0, streamVBitDepth = 0;
    private boolean streamVHdr = false;
    private long streamFileSize = 0;
    private int streamDuration = 0; // 秒
    private String streamContainer = "";
    private String streamResolution = "";
    private boolean hdrNotified = false; // HDR 已提示过一次
    private boolean firstReady = true;   // 首次进入 READY（用于控制初始 UI 显示）
    private java.util.List<StreamResponse.AudioStreamInfo> streamAudioTracks;
    private java.util.List<StreamResponse.SubtitleStreamInfo> streamSubtitleTracks;


    @Override
    protected void onCreate(Bundle savedInstanceState) {
        FntvApplication.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_player);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(Color.BLACK);
            getWindow().setNavigationBarColor(Color.BLACK);
        }

        apiManager = FnApiManager.getInstance();
        SharedPreferences prefs = getSharedPreferences("fntv_prefs", MODE_PRIVATE);
        fontScale = prefs.getFloat("font_scale", 1f);
        baseUrl = prefs.getString("host", "").replaceAll("/+$", "");
        isHwDecode = "hardware".equals(prefs.getString("decoder_mode", "hardware"));

        itemGuid = getIntent().getStringExtra("guid");
        seekTs = getIntent().getLongExtra("ts", 0) * 1000L;
        itemDuration = getIntent().getLongExtra("duration", 0);
        itemTitle = getIntent().getStringExtra("title");
        itemTV = getIntent().getStringExtra("tv_title");
        itemPoster = getIntent().getStringExtra("poster");
        itemCategory = getIntent().getStringExtra("category");
        parentGuid = getIntent().getStringExtra("parent_guid");
        itemType = getIntent().getStringExtra("item_type");

        playerView = findViewById(R.id.playerView);
        tvBuffering = findViewById(R.id.tvBuffering);
        tvTime = findViewById(R.id.tvTime);
        tvTime.setTypeface(Typeface.MONOSPACE);
        tvBufferState = findViewById(R.id.tvBufferState);
        seekBar = findViewById(R.id.seekBar);
        btnPlayPause = findViewById(R.id.btnPlayPause);
        btnRewind = findViewById(R.id.btnRewind);
        btnForward = findViewById(R.id.btnForward);
        btnSpeed = findViewById(R.id.btnSpeed);
        btnRatio = findViewById(R.id.btnRatio);
        btnInfo = findViewById(R.id.btnInfo);
        btnQuality = findViewById(R.id.btnQuality);
        btnCloseInfo = findViewById(R.id.btnCloseInfo);
        btnEpisodeList = findViewById(R.id.btnEpisodeList);
        btnNextEp = findViewById(R.id.btnNextEp);
        btnBack = findViewById(R.id.btnBack);
        btnDanmu = findViewById(R.id.btnDanmu);
        danmuView = findViewById(R.id.danmuView);
        btnLock = (ImageView) findViewById(R.id.btnLock);
        tvTitle = findViewById(R.id.tvTitle);
        tvDanmuStatus = findViewById(R.id.tvDanmuStatus);
        btnCloudMode = findViewById(R.id.btnCloudMode);
        tvDanmuMatch = findViewById(R.id.tvDanmuMatch);
        tvSpeedHint = findViewById(R.id.tvSpeedHint);
        topBar = findViewById(R.id.topBar);
        controller = findViewById(R.id.controller);
        controller.setOnTouchListener((v, e) -> true);
        topBar.setOnTouchListener((v, e) -> true);
        infoPanel = findViewById(R.id.infoPanel);
        infoText = findViewById(R.id.infoText);
        infoTextAudio = findViewById(R.id.infoTextAudio);
        infoTextExtra = findViewById(R.id.infoTextExtra);

        SharedPreferences sp = getSharedPreferences("fntv_prefs", MODE_PRIVATE);
        seekStep = sp.getInt("seek_step", 10) * 1000;
        bufferTimeMs = sp.getInt("buffer_time", 30) * 1000;

        initPlayer();

        danmuManager = new DanmuManager(this, new DanmuManager.DataProvider() {
            @Override public Player getPlayer() { return player; }
            @Override public long getItemDuration() { return itemDuration; }
            @Override public String getItemTV() { return itemTV; }
            @Override public String getItemTitle() { return itemTitle; }
            @Override public String getItemGuid() { return itemGuid; }
            @Override public String getParentGuid() { return parentGuid; }
        }, danmuView, tvDanmuStatus, tvDanmuMatch, btnDanmu, prefs);
        danmuManager.initFromPrefs();

        // 字幕合并覆层
        FrameLayout playerRoot = (FrameLayout) playerView.getParent();
        subtitleMerge = new SubtitleMergeOverlay(playerRoot);
        if (playerView.getSubtitleView() != null) {
            playerView.getSubtitleView().setVisibility(View.GONE);
            subtitleMerge.setSubtitleView(playerView.getSubtitleView());
        }
        subtitleStyleManager = new SubtitleStyleManager(this);
        subtitleStyleManager.attach(subtitleMerge, playerView.getSubtitleView());

        findViewById(android.R.id.content).setOnTouchListener(new View.OnTouchListener() {
            private boolean longPressing = false;
            private android.os.Handler longPressHandler = new android.os.Handler(Looper.getMainLooper());
            @Override public boolean onTouch(View v, android.view.MotionEvent event) {
                if (isLocked) {
                    if (event.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                        showCtrl(true);
                    }
                    return true;
                }
                switch (event.getAction()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        longPressing = false;
                        longPressHandler.postDelayed(() -> {
                            longPressing = true;
                            if (player != null) {
                                speedBeforeLongPress = player.getPlaybackParameters().speed;
                                player.setPlaybackSpeed(2.0f);
                                danmuView.setPlaybackSpeed(2.0f);
                                showCtrl(false);
                                if (tvSpeedHint != null) {
                                    tvSpeedHint.setVisibility(View.VISIBLE);
                                }
                            }
                        }, 500);
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        longPressHandler.removeCallbacksAndMessages(null);
                        if (longPressing) {
                            longPressing = false;
                            if (player != null) {
                                player.setPlaybackSpeed(speedBeforeLongPress);
                                danmuView.setPlaybackSpeed(speedBeforeLongPress);
                            }
                            if (tvSpeedHint != null) {
                                tvSpeedHint.setVisibility(View.GONE);
                            }
                            return true;
                        } else {
                            if (ctrlVis) {
                                showCtrl(false);
                            } else {
                                showCtrl(true);
                            }
                        }
                        return true;
                }
                return false;
            }
        });

        episodeManager = new EpisodeManager(new EpisodeManager.Callback() {
            @Override public String getBaseUrl() { return baseUrl; }
            @Override public String getParentGuid() { return parentGuid; }
            @Override public String getItemGuid() { return itemGuid; }
            @Override public int getEpisodeNumber() { return getIntent().getIntExtra("episode_number", 0); }
            @Override public FnApiManager getApiManager() { return apiManager; }
            @Override public Context getContext() { return PlayerActivity.this; }
            @Override public void onSwitchEpisode(String guid, String title) {
                introSkipped = false;
                outroSkipped = false;
                itemGuid = guid;
                itemTitle = title;
                mediaGuid = null;
                seeked = false;
                seekTs = 0;
                episodeManager.reset();
                loadPlayInfo();
            }
        }, btnEpisodeList, btnNextEp);

        btnPlayPause.setOnClickListener(v -> togglePlay());
        btnRewind.setOnClickListener(v -> seekRel(-seekStep));
        btnForward.setOnClickListener(v -> seekRel(seekStep));
        btnRewind.setText("-" + (seekStep / 1000) + "秒");
        btnForward.setText("+" + (seekStep / 1000) + "秒");
        btnSpeed.setOnClickListener(v -> cycleSpeed());
        btnRatio.setOnClickListener(v -> cycleRatio());
        btnInfo.setOnClickListener(v -> toggleInfo());
        qualityHelper = new QualitySelectHelper(this, apiManager, getSharedPreferences("fntv_prefs", MODE_PRIVATE),
                new QualitySelectHelper.QualityCallback() {
                    @Override public void onQualityChanged(int level) {
                        customQualityRes = "";
                        customQualityBitrate = 0;
                        customPlayLink = "";
                        if (cloudStreamManager != null) {
                            getSharedPreferences("fntv_prefs", MODE_PRIVATE)
                                    .edit().putInt("stream_quality_level", level).apply();
                            cloudStreamManager.reloadPlayback();
                        }
                    }
                    @Override public void onPlayLinkChanged(String playLink, String res, int bps) {
                        customQualityRes = res;
                        customQualityBitrate = bps;
                        customPlayLink = playLink;
                        // 记录切换前的播放位置（秒）
                        final long seekPosMs = player != null ? Math.max(0, player.getCurrentPosition()) : 0;
                        String fullUrl = baseUrl + playLink;
                        Log.d(TAG, "画质切换新链接: " + fullUrl + " res=" + res + " bitrate=" + bps + " seek=" + seekPosMs);
                        if (player != null) {
                            savedPlaybackUrl = fullUrl;
                            useHls = fullUrl.contains(".m3u8");
                            com.google.android.exoplayer2.upstream.DataSource.Factory f = () -> new OkHttpExoDataSource(apiManager.getStreamClient());
                            if (useHls) {
                                player.setMediaSource(new com.google.android.exoplayer2.source.hls.HlsMediaSource.Factory(f).createMediaSource(MediaItem.fromUri(fullUrl)));
                            } else {
                                player.setMediaSource(new com.google.android.exoplayer2.source.ProgressiveMediaSource.Factory(f, new DefaultExtractorsFactory()).createMediaSource(MediaItem.fromUri(fullUrl)));
                            }
                            player.prepare();
                            player.setPlayWhenReady(true);
                            // 等播放器就绪后 seek 到切换前位置 + 更新信息面板
                            player.addListener(new Player.Listener() {
                                @Override public void onPlaybackStateChanged(int s) {
                                    if (s == Player.STATE_READY) {
                                        if (seekPosMs > 0) player.seekTo(seekPosMs);
                                        updateInfo();
                                        player.removeListener(this);
                                    }
                                }
                                @Override public void onCues(java.util.List<com.google.android.exoplayer2.text.Cue> cues) {
                                    if (subtitleMerge != null) subtitleMerge.onNewCues(cues);
                                }
                            });
                        }
                    }
                    @Override public String getMediaGuid() { return mediaGuid; }
                    @Override public String getAccount() {
                        return getSharedPreferences("fntv_prefs", MODE_PRIVATE).getString("user", "video");
                    }
                    @Override public long getPlaybackPosition() {
                        return player != null ? player.getCurrentPosition() / 1000 : 0;
                    }
                });
        if (btnQuality != null) {
            btnQuality.setOnClickListener(v -> qualityHelper.showQualityDialog());
            // 初始检查：如果右上角直链按钮已显示，隐藏画质按钮
            if (btnCloudMode.getVisibility() == View.VISIBLE) {
                btnQuality.setVisibility(View.GONE);
            }
        }
        btnBack.setOnClickListener(v -> { restoreOrientation(); finish(); });
        btnDanmu.setOnClickListener(v -> danmuManager.showSettings());
        btnLock.setOnClickListener(v -> {
            isLocked = !isLocked;
            btnLock.setImageResource(isLocked ? R.drawable.ic_lock : R.drawable.ic_unlock);
            if (isLocked) {
                topBar.setVisibility(View.INVISIBLE);
                controller.setVisibility(View.INVISIBLE);
                btnLock.setVisibility(View.INVISIBLE);
            } else {
                showCtrl(true);
                // 解锁后焦点还给视频区域
                playerView.requestFocus();
            }
        });
        btnCloseInfo.setOnClickListener(v -> toggleInfo());
        btnBrightness = findViewById(R.id.btnBrightness);
        if (btnBrightness != null) {
            btnBrightness.setOnClickListener(v -> showBrightnessDialog());
        }
        btnSkip = findViewById(R.id.btnSkip);
        if (btnSkip != null) {
            btnSkip.setOnClickListener(v -> showIntroOutroDialog());
        }
        // 应用保存的亮度和 HDR 设置
        int savedBright = getSharedPreferences("fntv_prefs", MODE_PRIVATE).getInt("video_brightness", 100);
        if (savedBright != 100) applyBrightness(savedBright);
        applyHdrMode();
        // 文件夹顺序播放：注入外部播放列表（launch 方经 pendingExternal 传入）
        Log.d(TAG, "externalInject: pending="
                + (EpisodeManager.pendingExternal != null ? EpisodeManager.pendingExternal.size() : 0)
                + " cat=" + itemCategory + " type=" + itemType + " parent=" + parentGuid + " guid=" + itemGuid);
        if (EpisodeManager.pendingExternal != null && !EpisodeManager.pendingExternal.isEmpty()) {
            episodeManager.setExternalPlaylist(EpisodeManager.pendingExternal, itemGuid);
        } else if ("Video".equals(itemType) && parentGuid != null && !parentGuid.isEmpty()) {
            // 其他入口（继续观看/搜索等）播文件夹视频：按 parent_guid 回填同目录播放列表
            java.util.Map<String, Object> req = new java.util.HashMap<>();
            req.put("parent_guid", parentGuid);
            req.put("page_size", 10000);
            apiManager.getApi().getItemListRaw(req)
                    .enqueue(new retrofit2.Callback<ApiResponse<ItemListResponse>>() {
                        @Override
                        public void onResponse(retrofit2.Call<ApiResponse<ItemListResponse>> call,
                                               retrofit2.Response<ApiResponse<ItemListResponse>> resp) {
                            if (resp.isSuccessful() && resp.body() != null && resp.body().data != null
                                    && resp.body().data.list != null && !resp.body().data.list.isEmpty()
                                    && episodeManager != null) {
                                // 服务端 item/list 顺序不定（实测按名倒序），统一改为按名升序
                                java.util.List<PlayListItem> list = resp.body().data.list;
                                java.util.Collections.sort(list, (a, b) -> {
                                    String ta = a.title == null ? "" : a.title;
                                    String tb = b.title == null ? "" : b.title;
                                    return ta.compareToIgnoreCase(tb);
                                });
                                episodeManager.setExternalPlaylist(list, itemGuid);
                            }
                        }

                        @Override
                        public void onFailure(retrofit2.Call<ApiResponse<ItemListResponse>> call, Throwable t) {
                        }
                    });
        }
        btnEpisodeList.setOnClickListener(v -> episodeManager.showPicker());
        btnNextEp.setOnClickListener(v -> episodeManager.playNext());

        cloudStreamManager = new CloudStreamManager(new CloudStreamManager.Callback() {
            @Override public String getBaseUrl() { return baseUrl; }
            @Override public String getMediaGuid() { return mediaGuid; }
            @Override public FnApiManager getApiManager() { return apiManager; }
            @Override public Context getContext() { return PlayerActivity.this; }
            @Override public SharedPreferences getPrefs() { return getSharedPreferences("fntv_prefs", MODE_PRIVATE); }
            @Override public void onStreamInfoParsed(CloudStreamManager.StreamInfo info) {
                streamBitrate = info.bitrate;
                streamVCodec = info.vCodec;
                streamVProfile = info.vProfile;
                streamVWidth = info.width;
                streamVHeight = info.height;
                streamVBitDepth = info.bitDepth;
                streamVHdr = info.vHdr;
                streamVPixFmt = info.vPixFmt;
                streamVColor = info.vColor;
                streamVFps = info.vFps;
                streamDuration = info.duration;
                streamFileSize = info.fileSize;
                streamContainer = info.container;
                streamResolution = info.resolution != null ? info.resolution : "";
                streamAudioTracks = info.audioTracks;
                streamSubtitleTracks = info.subtitleTracks;
                if (streamVCodec.isEmpty() || streamContainer.isEmpty()) {
                    probeWithMediaExtractor();
                }
            }
            @Override public void onStreamDataFailed() { startPlayback(); }
            @Override public void startPlayback() { PlayerActivity.this.startPlayback(); }
            @Override public void onTrackChanged() {
                final Format oldFmt = player != null ? player.getAudioFormat() : null;
                final int[] tries = {6};
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (player == null) return;
                        Format newFmt = player.getAudioFormat();
                        if (newFmt != null && newFmt != oldFmt) {
                            updateInfo();
                        } else if (tries[0] > 0) {
                            tries[0]--;
                            handler.postDelayed(this, 500);
                        }
                    }
                });
            }
            @Override public void reloadPlayback() {
                mediaGuid = null;
                seeked = false;
                seekTs = 0;
                cloudStreamManager.resetForQualitySwitch();
                loadPlayInfo();
            }
            @Override public void probeWithMediaExtractor() { PlayerActivity.this.probeWithMediaExtractor(); }
            @Override public void onCloudBtnVisibilityChanged(boolean vis) {
                if (tvDanmuMatch != null) {
                    ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) tvDanmuMatch.getLayoutParams();
                    if (lp != null) {
                        lp.rightMargin = vis ? (int) (100 * getResources().getDisplayMetrics().density) : 20;
                        tvDanmuMatch.setLayoutParams(lp);
                    }
                }
                // 直链/STRM 按钮显示时，隐藏画质按钮
                if (vis && btnQuality != null) btnQuality.setVisibility(View.GONE);
            }
            @Override public void runOnUiThread(Runnable r) { PlayerActivity.this.runOnUiThread(r); }
        }, btnCloudMode, getSharedPreferences("fntv_prefs", MODE_PRIVATE));
        cloudStreamManager.initFromPrefs();
        cloudStreamManager.setPlayer(player);

        // 顶部栏焦点链
        btnCloudMode.setNextFocusLeftId(btnBack.getId());
        btnCloudMode.setNextFocusDownId(btnLock.getId());
        btnBack.setNextFocusRightId(btnCloudMode.getId());
        btnBack.setNextFocusDownId(btnDanmu.getId());
        btnDanmu.setNextFocusUpId(btnBack.getId());
        btnLock.setNextFocusUpId(btnCloudMode.getId());

        // 音轨/字幕选择按钮
        Button btnAudioTrack = findViewById(R.id.btnAudioTrack);
        Button btnSubtitleTrack = findViewById(R.id.btnSubtitleTrack);
        btnHdrToggle = findViewById(R.id.btnHdrToggle);
        if (btnAudioTrack != null) {
            btnAudioTrack.setOnClickListener(v -> cloudStreamManager.showAudioTrackDialog(PlayerActivity.this));
        }
        if (btnSubtitleTrack != null) {
            btnSubtitleTrack.setOnClickListener(v -> cloudStreamManager.showSubtitleTrackDialog(PlayerActivity.this));
        }
        View btnSubtitleStyle = findViewById(R.id.btnSubtitleStyle);
        if (btnSubtitleStyle != null) {
            btnSubtitleStyle.setOnClickListener(v -> {
                showCtrl(true);
                if (subtitleStyleManager != null) subtitleStyleManager.showSettings();
            });
        }

        // ===== MainFrame 极简控制：顶部圆形操作 + 底部文字抽屉入口 =====
        final View btnRow = findViewById(R.id.controllerBtnRow);
        TextView tvMoreEntry = findViewById(R.id.tvMoreEntry);
        if (tvMoreEntry != null) {
            tvMoreEntry.setClickable(true);
            Runnable openDrawer = () -> {
                if (btnRow != null && btnRow.getVisibility() != View.VISIBLE) {
                    btnRow.setVisibility(View.VISIBLE);
                    btnRow.post(() -> {
                        View first = btnRow.findViewById(R.id.btnPlayPause);
                        if (first != null) first.requestFocus();
                    });
                }
            };
            tvMoreEntry.setOnClickListener(v -> openDrawer.run());
            tvMoreEntry.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) openDrawer.run();
            });
        }
        View topPrev = findViewById(R.id.btnTopPrev);
        View topNext = findViewById(R.id.btnTopNext);
        View topSubtitle = findViewById(R.id.btnTopSubtitle);
        View topMore = findViewById(R.id.btnTopMore);
        if (topPrev != null) topPrev.setOnClickListener(v -> {
            if (btnEpisodeList.getVisibility() == View.VISIBLE) btnEpisodeList.performClick();
            else Toast.makeText(this, "当前影片无选集", Toast.LENGTH_SHORT).show();
        });
        if (topNext != null) topNext.setOnClickListener(v -> {
            if (btnNextEp.getVisibility() == View.VISIBLE) btnNextEp.performClick();
            else Toast.makeText(this, "没有下一集", Toast.LENGTH_SHORT).show();
        });
        if (topSubtitle != null) topSubtitle.setOnClickListener(v -> {
            View style = findViewById(R.id.btnSubtitleStyle);
            if (style != null) style.performClick();
            else cloudStreamManager.showSubtitleTrackDialog(PlayerActivity.this);
        });
        if (topMore != null) topMore.setOnClickListener(v -> btnInfo.performClick());
        // 顶部操作横向焦点链
        if (topPrev != null && topNext != null) topPrev.setNextFocusRightId(topNext.getId());
        if (topNext != null && topSubtitle != null) topNext.setNextFocusRightId(topSubtitle.getId());
        if (topSubtitle != null && topMore != null) topSubtitle.setNextFocusRightId(topMore.getId());
        if (topMore != null && topSubtitle != null) topMore.setNextFocusLeftId(topSubtitle.getId());
        if (btnHdrToggle != null) {
            btnHdrToggle.setOnClickListener(v -> toggleHdr());
            updateHdrButtonText();
        }

        setupFocusAutoHide();

        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser && player != null) {
                    // 立即更新 UI（时间显示）
                    tvTime.setText(FormatUtils.fmt(p) + " / " + FormatUtils.fmt(player.getDuration()));
                    if (tvSeekOverlay.getVisibility() == View.VISIBLE) {
                        tvSeekOverlay.setText(FormatUtils.fmt(p) + " / " + FormatUtils.fmt(player.getDuration()));
                    }
                    // 防抖：停止操作 1s 后才真正 seek，避免按住时大量请求
                    if (seekCommitR != null) handler.removeCallbacks(seekCommitR);
                    pendingSeekMs = p;
                    seekCommitR = () -> {
                        if (player != null) {
                            player.seekTo(p);
                            if (danmuManager != null) danmuManager.onSeekTo(p);
                        }
                        pendingSeekMs = -1;
                    };
                    handler.postDelayed(seekCommitR, 1000);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {
                // 触摸松开时立即执行最后的 seek
                pendingSeekMs = -1;
                if (seekCommitR != null) handler.removeCallbacks(seekCommitR);
                if (player != null && sb.getProgress() >= 0) {
                    player.seekTo(sb.getProgress());
                    if (danmuManager != null) danmuManager.onSeekTo(sb.getProgress());
                }
            }
        });

        showCtrl(true);
        loadPlayInfo();
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        hideSystemUi();

        // 控制栏隐藏时的进度时间浮层
        tvSeekOverlay = new TextView(this);
        tvSeekOverlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((FrameLayout.LayoutParams) tvSeekOverlay.getLayoutParams()).gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        tvSeekOverlay.setPadding(32, 16, 32, 16);
        tvSeekOverlay.setTextColor(c(R.color.text_white));
        tvSeekOverlay.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        tvSeekOverlay.setBackgroundColor(c(R.color.bg_scrim));
        tvSeekOverlay.setVisibility(View.GONE);
        ((FrameLayout) findViewById(android.R.id.content)).addView(tvSeekOverlay);

        // 初始焦点给视频区域，始终由 playerView 持有焦点
        playerView.setFocusable(true);
        playerView.requestFocus();
        rebuildPlayerControls();
    }

    /**
     * 字幕轨默认策略：自动优先中文；用户手动关闭/选轨后记住选择，重建播放器也不覆盖。
     */
    private DefaultTrackSelector createTrackSelector() {
        DefaultTrackSelector selector = new DefaultTrackSelector(this);
        String mode = getSharedPreferences("fntv_prefs", MODE_PRIVATE)
                .getString("subtitle_track_mode", "auto");
        DefaultTrackSelector.Parameters.Builder b = selector.buildUponParameters();
        if ("off".equals(mode)) {
            b.setRendererDisabled(C.TRACK_TYPE_TEXT, true);
        } else if ("auto".equals(mode)) {
            b.setPreferredTextLanguages("zh", "chi", "zho"); // 不链式赋值：返回父类 Builder
        } else if (mode != null && mode.startsWith("lang:")) {
            b.setPreferredTextLanguage(mode.substring(5));
        }
        // manual：保留用户显式选择的轨道，不施加语言偏好
        selector.setParameters(b.build());
        return selector;
    }

    private void initPlayer() {
        // 强制最高刷新率（Android 11+）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Window win = getWindow();
            if (win != null) {
                WindowManager.LayoutParams lp = win.getAttributes();
                Display.Mode[] modes = getWindowManager().getDefaultDisplay().getSupportedModes();
                float maxRefresh = 60f;
                for (Display.Mode m : modes) {
                    if (m.getRefreshRate() > maxRefresh) maxRefresh = m.getRefreshRate();
                }
                lp.preferredDisplayModeId = 0;
                for (Display.Mode m : modes) {
                    if (m.getRefreshRate() == maxRefresh) {
                        lp.preferredDisplayModeId = m.getModeId();
                        break;
                    }
                }
                win.setAttributes(lp);
            }
        }
        DefaultRenderersFactory rf = new DefaultRenderersFactory(this);
        if ("software".equals(getSharedPreferences("fntv_prefs", MODE_PRIVATE).getString("decoder_mode", "hardware"))) {
            rf.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);
        } else {
            rf.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
        }
        trackSelector = createTrackSelector();
        player = new SimpleExoPlayer.Builder(this, rf)
                .setTrackSelector(trackSelector)
                .setLoadControl(createLoadControl())
                .build();
        playerView.setPlayer(player);
        playerView.setUseController(false);
        playerView.setShutterBackgroundColor(Color.TRANSPARENT);
        playerView.setKeepScreenOn(true);
        // 字幕样式：白色文字，透明背景，黑色描边
        com.google.android.exoplayer2.ui.CaptionStyleCompat captionStyle =
                new com.google.android.exoplayer2.ui.CaptionStyleCompat(
                        c(R.color.text_white),          // 前景色
                        Color.TRANSPARENT,              // 背景色（透明）
                        Color.TRANSPARENT,              // 窗口色（透明）
                        com.google.android.exoplayer2.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                        Color.BLACK,                    // 描边色
                        null                            // 字体
                );
        if (playerView.getSubtitleView() != null) {
            playerView.getSubtitleView().setStyle(captionStyle);
        }

        player.addAnalyticsListener(new com.google.android.exoplayer2.analytics.AnalyticsListener() {
            @Override
            public void onVideoDecoderInitialized(EventTime eventTime, String decoderName,
                                                  long initializedTimestampMs) {
                actualVideoDecoder = decoderName;
                Log.d(TAG, "视频解码器: " + decoderName);
            }

            @Override
            public void onAudioDecoderInitialized(EventTime eventTime, String decoderName,
                                                  long initializedTimestampMs) {
                actualAudioDecoder = decoderName;
                Log.d(TAG, "音频解码器: " + decoderName);
            }
        });

        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int s) {
                tvBuffering.setVisibility(s == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
                if (s == Player.STATE_READY) {
                    if (!seeked && seekTs > 0) { player.seekTo(seekTs); seeked = true; }
                    startSave(); updateTime();
                    if (firstReady) { saveProgress(); showCtrl(true); firstReady = false; }
                    btnPlayPause.setText(player.isPlaying() ? "暂停" : "播放");
                    if (danmuManager != null) danmuManager.onPlayerReady();
                    // HDR 检测（延时等格式就绪）
                    checkHdr();
                    // 打印音轨信息
                    com.google.android.exoplayer2.Format af2 = player.getAudioFormat();
                    if (af2 != null) {
                        Log.d(TAG, "音轨: codec=" + af2.codecs + " mime=" + af2.sampleMimeType
                                + " 采样率=" + af2.sampleRate + "Hz"
                                + " 声道=" + af2.channelCount
                                + " 码率=" + af2.bitrate);
                    } else {
                        Log.d(TAG, "音轨: 无音频信息");
                    }
                    // 片头跳过（只开始触发一次，片尾在 updateTime 实时监测）
                    if (!introSkipped && (parentGuid != null || (itemTV != null && !itemTV.isEmpty()))) {
                        SharedPreferences sp = getSharedPreferences("fntv_prefs", MODE_PRIVATE);
                        String skipId = parentGuid != null && !parentGuid.isEmpty() ? parentGuid : itemTV;
                        int introSec = sp.getInt("skip_" + skipId + "_intro", 0);
                        if (introSec > 0) {
                            int pos = (int)(player.getCurrentPosition() / 1000);
                            if (pos < introSec) { player.seekTo(introSec * 1000L); danmuManager.showDanmuStatus("跳过片头 " + introSec + "秒"); }
                            introSkipped = true;
                        }
                    }
                } else if (s == Player.STATE_ENDED) {
                    Log.d(TAG, "STATE_ENDED hasNext=" + (episodeManager != null && episodeManager.hasNext()));
                    if (episodeManager != null && episodeManager.hasNext()) {
                        episodeManager.playNext();
                    }
                } else {
                    stopSave();
                    if (danmuManager != null) danmuManager.onPlayerPause();
                }
            }
            int retryCount = 0;
            boolean errorDialogShown = false;
            private boolean swDecoderTried = false;
            @Override public void onPlayerError(PlaybackException e) {
                // 打印完整错误链
                StringBuilder sb2 = new StringBuilder("播放错误: " + e.getMessage());
                Throwable tc = e;
                while (tc != null) {
                    sb2.append("\n  ").append(tc.getClass().getSimpleName()).append(": ").append(tc.getMessage());
                    tc = tc.getCause();
                }
                Log.e(TAG, sb2.toString());
                // 视频/音频解码器崩溃 → 自动切软解重试
                if (!swDecoderTried && e.getMessage() != null
                        && (e.getMessage().contains("MediaCodecVideoRenderer")
                            || e.getMessage().contains("MediaCodecAudioRenderer"))) {
                    swDecoderTried = true;
                    Log.d(TAG, "硬解失败，切换到软解重试");
                    getSharedPreferences("fntv_prefs", MODE_PRIVATE)
                            .edit().putString("decoder_mode", "software").apply();
                    isHwDecode = false;
                    handler.post(() -> recreatePlayerWithSwDecoder());
                    return;
                }
                // 按响应码切换
                int code = OkHttpExoDataSource.lastResponseCode;
                if (code == 200 && !useHls && cloudStreamManager.hasDirectUrl()) {
                    useHls = true;
                    Log.d(TAG, "响应200，切换到HLS");
                    switchMediaSource(true);
                    return;
                } else if (code == 206 && useHls && cloudStreamManager.hasDirectUrl()) {
                    useHls = false;
                    Log.d(TAG, "响应206，切换到渐进式");
                    switchMediaSource(false);
                    return;
                } else if (cloudStreamManager.hasDirectUrl() && useHls) {
                    // 非200/206时按渐进式重试
                    useHls = false;
                    Log.d(TAG, "非200/206响应码(" + code + ")，切换到渐进式");
                    switchMediaSource(false);
                    return;
                }
                if (retryCount < 5 && player != null) {
                    retryCount++;
                    handler.postDelayed(() -> {
                        if (player != null) {
                            player.prepare();
                            player.setPlayWhenReady(true);
                        }
                    }, 2000 * retryCount);
                } else if (!errorDialogShown) {
                    // 重试耗尽：给用户可见反馈，不再静默黑屏
                    errorDialogShown = true;
                    showPlayErrorDialog(e, () -> {
                        retryCount = 0;
                        errorDialogShown = false;
                        if (player != null) {
                            player.prepare();
                            player.setPlayWhenReady(true);
                        }
                    });
                }
            }
            @Override public void onCues(java.util.List<com.google.android.exoplayer2.text.Cue> cues) {
                if (subtitleMerge != null) {
                    subtitleMerge.onNewCues(cues);
                }
                if (cues != null && TAG.equals("Player")) {
                    Log.d(TAG, "字幕Cues数量: " + cues.size());
                    for (int i = 0; i < cues.size(); i++) {
                        com.google.android.exoplayer2.text.Cue c = cues.get(i);
                        Log.d(TAG, "  Cue[" + i + "] text=" + c.text
                                + " position=" + c.position
                                + " line=" + c.line);
                    }
                }
            }
        });


    }

    private void loadPlayInfo() {
        hdrNotified = false;
        Map<String, String> b = new HashMap<>(); b.put("item_guid", itemGuid);
        Log.d(TAG, "play/info 请求: " + new com.google.gson.Gson().toJson(b));
        apiManager.getApi().getPlayInfo(b).enqueue(new retrofit2.Callback<ApiResponse<PlayInfoResponse>>() {
            @Override public void onResponse(retrofit2.Call<ApiResponse<PlayInfoResponse>> call,
                                             retrofit2.Response<ApiResponse<PlayInfoResponse>> r) {
                if (r.isSuccessful() && r.body() != null && r.body().code == 0 && r.body().data != null) {
                    PlayInfoResponse info = r.body().data;
                    mediaGuid = info.mediaGuid; videoGuid = info.videoGuid; audioGuid = info.audioGuid;
                    if (info.guid != null && !info.guid.isEmpty()) itemGuid = info.guid;
                    if (info.parentGuid != null && !info.parentGuid.isEmpty()) parentGuid = info.parentGuid;
                    Log.d(TAG, "play/info 返回: type=" + info.getClass().getSimpleName()
                            + " guid=" + info.guid
                            + " mediaGuid=" + info.mediaGuid
                            + " audioGuid='" + info.audioGuid + "'"
                            + " videoGuid=" + info.videoGuid
                            + " subtitleGuid=" + info.subtitleGuid
                            + " raw=" + new com.google.gson.Gson().toJson(info));
                    // 从 intent 的 parent_guid 兜底（详情页传递的）
                    if (parentGuid == null || parentGuid.isEmpty()) {
                        parentGuid = getIntent().getStringExtra("parent_guid");
                    }
                    subtitleGuid = info.subtitleGuid != null ? info.subtitleGuid : "_no_display_";
                    if (info.item != null && info.item.tvTitle != null) itemTV = info.item.tvTitle;
                    if (info.item != null) itemTitle = info.item.title;
                    if (info.item != null && info.item.seasonNumber > 0) seasonNumber = info.item.seasonNumber;
                    if (info.item != null) getIntent().putExtra("episode_number", info.item.episodeNumber);
                    int epNum = info.item != null ? info.item.episodeNumber : 0;
                    String matchName = itemTV != null && !itemTV.isEmpty() ? itemTV : itemTitle;
                    if (matchName != null && !matchName.isEmpty() && epNum > 0) {
                        matchName = matchName + " S" + String.format("%02d", seasonNumber) + "E" + String.format("%02d", epNum);
                    }
                    if (danmuManager != null) danmuManager.loadDanmu(matchName, itemGuid);
                    if (info.item != null && info.item.mediaStream != null
                            && info.item.mediaStream.resolutions != null
                            && !info.item.mediaStream.resolutions.isEmpty())
                        resolution = info.item.mediaStream.resolutions.get(0);

                    // 直播频道：直接从 live_channels 取第一个流地址播放
                    if (info.liveChannels != null && !info.liveChannels.isEmpty()) {
                        String liveUrl = info.liveChannels.get(0).path;
                        Log.d(TAG, "直播频道播放地址: " + liveUrl);
                        playLiveStream(liveUrl);
                        tvTitle.setText(itemTitle != null ? itemTitle : "直播");
                        return;
                    }

                    // 获取直链信息，获取完后开始播放
                    cloudStreamManager.fetchDirectLink(itemGuid, mediaGuid);
                } else {
                    // HTTP 非 2xx 或业务码非 0：与网络失败同等对待，不能只留转圈
                    String msg = r.body() != null ? r.body().msg : null;
                    Log.e(TAG, "play/info 响应异常: HTTP " + r.code() + " msg=" + msg);
                    showPlayErrorDialog("获取播放信息失败（HTTP " + r.code()
                            + (msg != null && !msg.isEmpty() ? "：" + msg : "") + "），请退出播放后重试。",
                            PlayerActivity.this::loadPlayInfo);
                }
            }
            @Override
            public void onFailure(retrofit2.Call<ApiResponse<PlayInfoResponse>> call, Throwable t) {
                Log.e(TAG, "play/info 网络失败: " + t.getMessage(), t);
                showFetchErrorDialog("获取播放信息", t);
            }
        });
    }

    /** 开始播放（加载到 ExoPlayer） */
    private void startPlayback() {
        if (mediaGuid == null || mediaGuid.isEmpty()) {
            // stream 取数失败会降级到此（回落 NAS 代理地址），但 mediaGuid 为空时代理地址也拼不出来，
            // 静默 return 会让用户对着永久转圈，必须给出口
            Log.e(TAG, "startPlayback 中止：mediaGuid 为空");
            showFetchErrorDialog("获取播放地址", null);
            return;
        }
        OkHttpExoDataSource.resetLoadedBytes();
        CloudStreamManager.PlaybackConfig cfg = cloudStreamManager.getPlaybackConfig(baseUrl, mediaGuid);
        OkHttpExoDataSource.setChunkedMode(cfg.chunkedModeSize);
        useHls = cfg.hls;
        savedPlaybackUrl = cfg.url;
        com.google.android.exoplayer2.upstream.DataSource.Factory f = () -> new OkHttpExoDataSource(apiManager.getStreamClient());
        if (useHls) {
            player.setMediaSource(new com.google.android.exoplayer2.source.hls.HlsMediaSource.Factory(f).createMediaSource(MediaItem.fromUri(cfg.url)));
            Log.d(TAG, "播放器: HLS");
        } else {
            player.setMediaSource(new com.google.android.exoplayer2.source.ProgressiveMediaSource.Factory(f, new DefaultExtractorsFactory()).createMediaSource(MediaItem.fromUri(cfg.url)));
            Log.d(TAG, "播放器: 渐进式");
        }
        player.prepare(); player.setPlayWhenReady(true);
        Log.d(TAG, "startPlayback: parentGuid=" + parentGuid + " episodeLoaded=" + (episodeManager != null && episodeManager.isLoaded()) + " loadingEp=" + (episodeManager != null && episodeManager.isLoading()));
        if (parentGuid != null && !parentGuid.isEmpty() && episodeManager != null && !episodeManager.isLoaded() && !episodeManager.isLoading())
            episodeManager.loadList(parentGuid);
    }

    /** 下载 ASS 字幕 → 合并双语 Dialogue → 保存到缓存 */
    /** 直播频道播放（直接用 live_channels 返回的地址） */
    private void playLiveStream(String url) {
        if (player == null) return;
        OkHttpExoDataSource.resetLoadedBytes();
        savedPlaybackUrl = url;
        useHls = url.contains(".m3u8");
        com.google.android.exoplayer2.upstream.DataSource.Factory f = () -> new OkHttpExoDataSource(apiManager.getStreamClient());
        if (useHls) {
            player.setMediaSource(new com.google.android.exoplayer2.source.hls.HlsMediaSource.Factory(f).createMediaSource(MediaItem.fromUri(url)));
            Log.d(TAG, "直播: HLS");
        } else {
            player.setMediaSource(new com.google.android.exoplayer2.source.ProgressiveMediaSource.Factory(f, new DefaultExtractorsFactory()).createMediaSource(MediaItem.fromUri(url)));
            Log.d(TAG, "直播: 渐进式");
        }
        player.prepare();
        player.setPlayWhenReady(true);
    }

    /** 硬解失败后切到软解，重新创建播放器 */
    private void recreatePlayerWithSwDecoder() {
        if (player != null) {
            player.stop();
            player.release();
            player = null;
        }
        // 重新创建播放器（只允许 Google 软件解码器）
        DefaultRenderersFactory rf2 = new DefaultRenderersFactory(this) {
            @Override
            protected void buildVideoRenderers(Context context, int extensionRendererMode,
                                                com.google.android.exoplayer2.mediacodec.MediaCodecSelector mediaCodecSelector,
                                                boolean enableDecoderFallback, android.os.Handler eventHandler,
                                                com.google.android.exoplayer2.video.VideoRendererEventListener eventListener,
                                                long allowedVideoJoiningTimeMs, java.util.ArrayList<Renderer> out) {
                // 只保留 omx.google. 开头的软件解码器
                com.google.android.exoplayer2.mediacodec.MediaCodecSelector googleOnly = new com.google.android.exoplayer2.mediacodec.MediaCodecSelector() {
                    @Override
                    public java.util.List<com.google.android.exoplayer2.mediacodec.MediaCodecInfo> getDecoderInfos(
                            String mimeType, boolean requiresSecureDecoder, boolean requiresTunnelingDecoder)
                            throws com.google.android.exoplayer2.mediacodec.MediaCodecUtil.DecoderQueryException {
                        java.util.List<com.google.android.exoplayer2.mediacodec.MediaCodecInfo> all = com.google.android.exoplayer2.mediacodec.MediaCodecSelector.DEFAULT
                                .getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
                        java.util.List<com.google.android.exoplayer2.mediacodec.MediaCodecInfo> google = new java.util.ArrayList<>();
                        for (com.google.android.exoplayer2.mediacodec.MediaCodecInfo info : all) {
                            // omx.google.* = 旧版 Google 软解, c2.android.* = 新版 Google 软解
                            if (info.name.startsWith("omx.google.") || info.name.startsWith("c2.android.")) {
                                google.add(info);
                            }
                        }
                        return !google.isEmpty() ? google : all;
                    }
                };
                super.buildVideoRenderers(context, extensionRendererMode, googleOnly, enableDecoderFallback,
                        eventHandler, eventListener, allowedVideoJoiningTimeMs, out);
            }
        };
        rf2.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);
        trackSelector = createTrackSelector();
        player = new SimpleExoPlayer.Builder(this, rf2)
                .setTrackSelector(trackSelector)
                .setLoadControl(createLoadControl())
                .build();
        playerView.setPlayer(player);
        playerView.setUseController(false);
        playerView.setKeepScreenOn(true);
        if (subtitleStyleManager != null) {
            subtitleStyleManager.attach(subtitleMerge, playerView.getSubtitleView());
        }
        // 重新挂载事件监听（错误处理等）
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int s) {
                tvBuffering.setVisibility(s == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
                if (s == Player.STATE_READY) {
                    if (!seeked && seekTs > 0) { player.seekTo(seekTs); seeked = true; }
                    if (firstReady) { showCtrl(true); firstReady = false; }
                    btnPlayPause.setText(player.isPlaying() ? "暂停" : "播放");
                } else if (s == Player.STATE_ENDED) {
                    if (episodeManager != null && episodeManager.hasNext()) episodeManager.playNext();
                }
            }
            int retryCount = 0;
            boolean errorDialogShown = false;
            private boolean swDecoderTried = false;
            @Override public void onCues(java.util.List<com.google.android.exoplayer2.text.Cue> cues) {
                if (subtitleMerge != null) subtitleMerge.onNewCues(cues);
            }
            @Override public void onPlayerError(PlaybackException e) {
                StringBuilder sb2 = new StringBuilder("播放错误(软解): " + e.getMessage());
                Throwable tc = e;
                while (tc != null) {
                    sb2.append("\n  ").append(tc.getClass().getSimpleName()).append(": ").append(tc.getMessage());
                    tc = tc.getCause();
                }
                Log.e(TAG, sb2.toString());
                // 软解也失败：同样需要用户可见反馈
                if (!errorDialogShown) {
                    errorDialogShown = true;
                    showPlayErrorDialog(e, () -> {
                        errorDialogShown = false;
                        if (player != null) {
                            player.prepare();
                            player.setPlayWhenReady(true);
                        }
                    });
                }
            }
        });
        // 重放（直播和普通视频都用 savedPlaybackUrl）
        if (savedPlaybackUrl != null) {
            useHls = savedPlaybackUrl.contains(".m3u8");
            com.google.android.exoplayer2.upstream.DataSource.Factory f = () -> new OkHttpExoDataSource(apiManager.getStreamClient());
            if (useHls) {
                player.setMediaSource(new com.google.android.exoplayer2.source.hls.HlsMediaSource.Factory(f).createMediaSource(MediaItem.fromUri(savedPlaybackUrl)));
            } else {
                player.setMediaSource(new com.google.android.exoplayer2.source.ProgressiveMediaSource.Factory(f, new DefaultExtractorsFactory()).createMediaSource(MediaItem.fromUri(savedPlaybackUrl)));
            }
            player.prepare();
            player.setPlayWhenReady(true);
            Log.d(TAG, "已切 Google 软解重试: " + savedPlaybackUrl);
        }
    }

    // ========== 剧集移至 EpisodeManager ==========

    // ========== 控制 ==========

    private void togglePlay() {
        if (player == null) return;
        if (player.isPlaying()) {
            player.pause();
            btnPlayPause.setText("播放");
            if (danmuManager != null) danmuManager.onPlayerPause();
        } else {
            player.play();
            btnPlayPause.setText("暂停");
            updateTime();
            if (danmuManager != null) danmuManager.onPlayerReady();
        }
    }

    private void seekRel(int ms) {
        if (player == null) return;
        long p = Math.max(0, Math.min(player.getDuration(), player.getCurrentPosition() + ms));
        player.seekTo(p);
        if (danmuManager != null) danmuManager.onSeekTo(p);
    }

    private DefaultLoadControl createLoadControl() {
        return new DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                        bufferTimeMs,   // MIN_BUFFER_MS
                        bufferTimeMs,   // MAX_BUFFER_MS
                        2500,           // BUFFER_FOR_PLAYBACK_MS
                        5000            // BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                )
                .build();
    }

    private void cycleSpeed() {
        speedIdx = (speedIdx + 1) % speeds.length;
        float s = speeds[speedIdx];
        btnSpeed.setText((s == (int)s ? String.valueOf((int)s) : String.valueOf(s)) + "x");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) player.setPlaybackSpeed(s);
        if (danmuManager != null) danmuView.setPlaybackSpeed(s);
    }

    private void cycleRatio() {
        ratioIdx = (ratioIdx + 1) % RATIO_MODES.length;
        btnRatio.setText(RATIO_LABELS[ratioIdx]);
        if (playerView != null) {
            playerView.setResizeMode(RATIO_MODES[ratioIdx]);
            // 拉伸/缩放时把字幕上移，避免被裁切（文字与图片字幕统一由样式管理器处理）
            if (subtitleStyleManager != null) {
                subtitleStyleManager.setRatioLift(RATIO_MODES[ratioIdx] == 0 ? 0 : 55);
            }
        }
    }

    private void checkHdr() {
        handler.postDelayed(() -> {
            if (player == null) return;
            Log.d(TAG, "HDR检查: isHdr=" + isHdrVideo()
                    + " streamVHdr=" + streamVHdr
                    + " color=" + streamVColor);
            // 统一用 applyHdrMode 处理开/关（切剧集、重缓冲时也会正确切换 colorMode）
            applyHdrMode();
            updateHdrButtonText();
        }, 1500);
    }

    private boolean deviceSupportsHdr() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Display.HdrCapabilities caps = getWindowManager()
                    .getDefaultDisplay().getHdrCapabilities();
            if (caps != null) {
                for (int type : caps.getSupportedHdrTypes()) {
                    if (type == Display.HdrCapabilities.HDR_TYPE_HDR10
                            || type == Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) {
                        return true;
                    }
                }
            }
        }
        return false;
    }


    private void showIntroOutroDialog() {
        SharedPreferences p = getSharedPreferences("fntv_prefs", MODE_PRIVATE);
        String skipId = parentGuid != null && !parentGuid.isEmpty() ? parentGuid : itemTV;
        String key = "skip_" + skipId;
        int defIntro = p.getInt(key + "_intro", 0);
        int defOutro = p.getInt(key + "_outro", 0);

        final android.app.Dialog dialog = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        dialog.setContentView(R.layout.dialog_skip);
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(c(R.color.panel_scrim)));

        // 标题
        TextView tvTitle = dialog.findViewById(R.id.tv_skip_title);
        if (tvTitle != null) tvTitle.setText((itemTV != null ? itemTV : "当前视频") + " - 跳过设置");

        // 片头滑条
        final TextView introLabel = dialog.findViewById(R.id.dm_label);
        final SeekBar introSb = dialog.findViewById(R.id.dm_seekbar);
        // 片尾滑条（第二个 include 的 ID 是 dm_outro，里面的子控件 ID 相同）
        final TextView outroLabel = ((ViewGroup)dialog.findViewById(R.id.dm_outro)).findViewById(R.id.dm_label);
        final SeekBar outroSb = ((ViewGroup)dialog.findViewById(R.id.dm_outro)).findViewById(R.id.dm_seekbar);

        if (introLabel != null) introLabel.setText("跳过片头: " + defIntro + "秒");
        if (outroLabel != null) outroLabel.setText("跳过片尾: " + defOutro + "秒");

        if (introSb != null) {
            introSb.setMax(600);
            introSb.setProgress(defIntro);
            introSb.setKeyProgressIncrement(1);
            introSb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int v, boolean u) {
                    if (introLabel != null) introLabel.setText("跳过片头: " + v + "秒");
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });
        }
        if (outroSb != null) {
            outroSb.setMax(600);
            outroSb.setProgress(defOutro);
            outroSb.setKeyProgressIncrement(1);
            outroSb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int v, boolean u) {
                    if (outroLabel != null) outroLabel.setText("跳过片尾: " + v + "秒");
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });
        }

        Button reset = dialog.findViewById(R.id.dm_reset);
        Button cancel = dialog.findViewById(R.id.dm_cancel);
        Button ok = dialog.findViewById(R.id.dm_ok);

        if (reset != null) reset.setOnClickListener(v -> { if (introSb != null) introSb.setProgress(0); if (outroSb != null) outroSb.setProgress(0); });
        if (cancel != null) cancel.setOnClickListener(v -> dialog.dismiss());
        if (ok != null) ok.setOnClickListener(v -> {
            if (introSb != null) p.edit().putInt(key + "_intro", introSb.getProgress()).apply();
            if (outroSb != null) p.edit().putInt(key + "_outro", outroSb.getProgress()).apply();
            dialog.dismiss();
        });
        dialog.show();
    }

    private void switchMediaSource(boolean toHls) {
        if (player == null || !cloudStreamManager.hasDirectUrl()) return;
        OkHttpExoDataSource.resetLoadedBytes();
        handler.post(() -> {
            String u = cloudStreamManager.getCloudDirectUrl();
            com.google.android.exoplayer2.upstream.DataSource.Factory f2 = () -> new OkHttpExoDataSource(apiManager.getStreamClient());
            com.google.android.exoplayer2.source.MediaSource ms = toHls
                    ? new com.google.android.exoplayer2.source.hls.HlsMediaSource.Factory(f2).createMediaSource(MediaItem.fromUri(u))
                    : new com.google.android.exoplayer2.source.ProgressiveMediaSource.Factory(f2, new DefaultExtractorsFactory()).createMediaSource(MediaItem.fromUri(u));
            player.stop();
            player.setMediaSource(ms);
            player.prepare();
            player.setPlayWhenReady(true);
        });
    }

    private void showBrightnessDialog() {
        SharedPreferences p = getSharedPreferences("fntv_prefs", MODE_PRIVATE);
        int brightness = p.getInt("video_brightness", 100);
        if (brightness > 100) brightness = 100;
        final android.app.Dialog dialog = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        dialog.setContentView(R.layout.dialog_brightness);
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(c(R.color.panel_scrim)));

        final TextView label = dialog.findViewById(R.id.dm_label);
        final SeekBar sb = dialog.findViewById(R.id.dm_seekbar);
        final Button cancel = dialog.findViewById(R.id.dm_cancel);
        final Button ok = dialog.findViewById(R.id.dm_ok);
        final Button reset = dialog.findViewById(R.id.dm_reset);

        if (label != null) label.setText("亮度: " + (brightness - 100) + "%");
        if (sb != null) {
            sb.setMax(200);
            sb.setProgress(brightness);
            sb.setKeyProgressIncrement(5);
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar seek, int val, boolean fromUser) {
                    int adj = val - 100;
                    if (label != null) label.setText("亮度: " + (adj > 0 ? "+" : "") + adj + "%");
                    if (fromUser) applyBrightness(val);
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });
        }
        if (reset != null) reset.setOnClickListener(v -> { if (sb != null) { sb.setProgress(100); applyBrightness(100); if (label != null) label.setText("亮度: 0%"); } });
        if (cancel != null) cancel.setOnClickListener(v -> dialog.dismiss());
        if (ok != null) ok.setOnClickListener(v -> {
            if (sb != null) p.edit().putInt("video_brightness", sb.getProgress()).apply();
            dialog.dismiss();
        });
        dialog.show();
    }

    /** 切换 HDR 开关 */
    private void toggleHdr() {
        SharedPreferences prefs = getSharedPreferences("fntv_prefs", MODE_PRIVATE);
        boolean wasEnabled = prefs.getBoolean("hdr_enabled", false);
        prefs.edit().putBoolean("hdr_enabled", !wasEnabled).apply();
        applyHdrMode();
        updateHdrButtonText();
    }

    /** 更新 HDR 按钮文字 */
    private void updateHdrButtonText() {
        if (btnHdrToggle == null) return;
        boolean enabled = getSharedPreferences("fntv_prefs", MODE_PRIVATE).getBoolean("hdr_enabled", false);
        boolean videoHdr = isHdrVideo();
        if (videoHdr) {
            btnHdrToggle.setText(enabled ? "HDR:开" : "HDR:关");
            btnHdrToggle.setTextColor(enabled ? c(R.color.text_accent) : c(R.color.danger_soft));
        } else {
            btnHdrToggle.setText("HDR");
            btnHdrToggle.setTextColor(c(R.color.neutral_gray));
        }
    }

    private void applyHdrMode() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        boolean enabled = getSharedPreferences("fntv_prefs", MODE_PRIVATE).getBoolean("hdr_enabled", false);
        boolean videoHdr = isHdrVideo();
        Log.d(TAG, "applyHdrMode: enabled=" + enabled + " videoHdr=" + videoHdr);
        if (enabled && videoHdr) {
            getWindow().setColorMode(ActivityInfo.COLOR_MODE_HDR);
            danmuManager.showDanmuStatus("HDR 已开启");
        } else {
            getWindow().setColorMode(0);
            if (videoHdr) danmuManager.showDanmuStatus("HDR 已关闭");
        }
    }

    private boolean isHdrVideo() {
        Format vf = player != null ? player.getVideoFormat() : null;
        if (vf != null && vf.colorInfo != null) {
            int cs = vf.colorInfo.colorSpace;
            int ct = vf.colorInfo.colorTransfer;
            if (cs >= 6 && (ct == 7 || ct == 16 || ct == 18)) return true;
        }
        // streamVHdr（杜比视界）→ 仅在设备支持 Dolby Vision 时算 HDR
        if (streamVHdr) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                android.view.Display.HdrCapabilities caps = getWindowManager()
                        .getDefaultDisplay().getHdrCapabilities();
                if (caps != null) {
                    for (int type : caps.getSupportedHdrTypes()) {
                        if (type == android.view.Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) return true;
                    }
                }
            }
            return false;
        }
        return !streamVColor.isEmpty() && (streamVColor.contains("bt2020") || streamVColor.contains("2020"));
    }

    /** 调节屏幕亮度（仅当前 Activity），val 0~200，100=系统默认 */
    private void applyBrightness(int val) {
        android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
        if (val == 100) {
            lp.screenBrightness = -1f; // 恢复系统默认
        } else {
            float f = val / 100f;
            f = Math.max(0.01f, Math.min(1.0f, f));
            lp.screenBrightness = f;
        }
        getWindow().setAttributes(lp);
    }

    private void toggleInfo() {
        infoVis = !infoVis;
        infoPanel.setVisibility(infoVis ? View.VISIBLE : View.GONE);
        if (infoVis) {
            // 信息面板打开时，禁止焦点跳到其他控件
            ((ViewGroup) controller).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            ((ViewGroup) topBar).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            // 信息面板内焦点全方向循环（防止方向键逃出面板）
            View btnAudioTrack = findViewById(R.id.btnAudioTrack);
            View btnSubtitleTrack = findViewById(R.id.btnSubtitleTrack);
            View btnSubtitleStyle = findViewById(R.id.btnSubtitleStyle);
            View btnHdr = findViewById(R.id.btnHdrToggle);
            int closeId = btnCloseInfo.getId();
            int audioId = btnAudioTrack != null ? btnAudioTrack.getId() : closeId;
            int subId = btnSubtitleTrack != null ? btnSubtitleTrack.getId() : audioId;
            int styleId = btnSubtitleStyle != null ? btnSubtitleStyle.getId() : subId;
            int hdrId = btnHdr != null ? btnHdr.getId() : styleId;

            if (btnAudioTrack != null) {
                btnAudioTrack.setNextFocusUpId(closeId);
                btnAudioTrack.setNextFocusLeftId(closeId);
                btnAudioTrack.setNextFocusRightId(subId);
            }
            if (btnSubtitleTrack != null) {
                btnSubtitleTrack.setNextFocusUpId(closeId);
                btnSubtitleTrack.setNextFocusLeftId(audioId);
                btnSubtitleTrack.setNextFocusRightId(styleId);
            }
            if (btnSubtitleStyle != null) {
                btnSubtitleStyle.setNextFocusUpId(closeId);
                btnSubtitleStyle.setNextFocusDownId(closeId);
                btnSubtitleStyle.setNextFocusLeftId(subId);
                btnSubtitleStyle.setNextFocusRightId(hdrId);
            }
            if (btnHdr != null) {
                btnHdr.setNextFocusUpId(closeId);
                btnHdr.setNextFocusLeftId(styleId);
                btnHdr.setNextFocusRightId(closeId);
                btnHdr.setNextFocusDownId(closeId);
            }
            btnCloseInfo.setNextFocusDownId(audioId);
            btnCloseInfo.setNextFocusLeftId(hdrId);
            btnCloseInfo.setNextFocusRightId(audioId);
            updateInfo();
            handler.removeCallbacks(infoRefreshR);
            handler.postDelayed(infoRefreshR, 1000);
            btnCloseInfo.post(() -> btnCloseInfo.requestFocus());
        } else {
            handler.removeCallbacks(infoRefreshR);
            // 关闭时恢复焦点导航
            ((ViewGroup) controller).setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            ((ViewGroup) topBar).setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            // 确保控制栏可见，否则焦点无法设置到按钮上；焦点回到暂停按钮
            showCtrl(true);
            btnPlayPause.postDelayed(() -> btnPlayPause.requestFocus(), 50);
        }
    }

    private void updateTitle() {
        int epNum = getIntent().getIntExtra("episode_number", 0);
        String epName = itemTitle != null ? itemTitle : "";
        StringBuilder sb = new StringBuilder();
        if (itemTV != null && !itemTV.isEmpty()) {
            sb.append(itemTV);
            if (epNum > 0) sb.append(" 第").append(epNum).append("集");
            if (epName != null && !epName.isEmpty() && !epName.equals(itemTV)) {
                sb.append(" ").append(epName);
            }
        } else {
            sb.append(epName);
        }
        tvTitle.setText(sb.toString().trim());
    }

    /** 底部 Dock + Tab 化二级面板：所有操作集中在底部 */
    private void rebuildPlayerControls() {
        LinearLayout ctrl = findViewById(R.id.controller);
        LinearLayout row = findViewById(R.id.controllerBtnRow);
        if (ctrl == null || row == null) return;
        row.setVisibility(View.VISIBLE);

        // 旧的居中/顶部按钮全部弃用
        View moreEntry = findViewById(R.id.tvMoreEntry);
        if (moreEntry != null) moreEntry.setVisibility(View.GONE);
        View topActions = findViewById(R.id.topActions);
        if (topActions != null) topActions.setVisibility(View.GONE);
        if (btnDanmu != null) btnDanmu.setVisibility(View.GONE);
        if (btnLock != null) btnLock.setVisibility(View.GONE);

        // 主控件
        View play = findViewById(R.id.btnPlayPause);
        View rew = findViewById(R.id.btnRewind);
        View fwd = findViewById(R.id.btnForward);
        int[] secondaryIds = {R.id.btnSpeed, R.id.btnRatio, R.id.btnEpisodeList,
                R.id.btnNextEp, R.id.btnSkip, R.id.btnInfo, R.id.btnQuality,
                R.id.btnBrightness, R.id.btnAudioTrack, R.id.btnSubtitleTrack,
                R.id.btnSubtitleStyle, R.id.btnHdrToggle};
        for (int id : secondaryIds) {
            View v = findViewById(id);
            if (v != null) panelViews.put(id, v);
        }
        row.removeAllViews();

        LinearLayout primary = new LinearLayout(this);
        primary.setOrientation(LinearLayout.HORIZONTAL);
        primary.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 3));
        primary.setGravity(Gravity.CENTER_VERTICAL);
        for (View v : new View[]{play, rew, fwd}) {
            if (v == null) continue;
            ViewGroup old = (ViewGroup) v.getParent();
            if (old != null) old.removeView(v);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
            lp.setMargins(dp(8), 0, dp(8), 0);
            v.setLayoutParams(lp);
            primary.addView(v);
        }
        row.addView(primary);

        // Tab 组
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 5));
        tabs.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        int[] tabIds = {R.id.tab_play, R.id.tab_subtitle, R.id.tab_video,
                R.id.tab_danmu, R.id.tab_more};
        String[] labels = {"播放设置", "字幕", "画面", "弹幕", "更多"};
        for (int i = 0; i < tabIds.length; i++) {
            Button tab = new Button(this);
            tab.setId(tabIds[i]);
            tab.setText(labels[i]);
            tab.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
            tab.setTextColor(c(R.color.text_on_scrim));
            tab.setBackgroundResource(R.drawable.bg_control_btn);
            tab.setFocusable(true);
            tab.setMinWidth(0); tab.setMinHeight(0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
            lp.setMargins(dp(4), 0, dp(4), 0);
            tab.setLayoutParams(lp);
            final int which = i;
            tab.setOnClickListener(v -> showSettingsPanel(tabIds[which], tab));
            tabs.addView(tab);
            tabButtons.add(tab);
        }
        row.addView(tabs);

        // 二级面板：复用原有按钮，不删除功能
        settingsPanel = new GridLayout(this);
        settingsPanel.setColumnCount(4);
        settingsPanel.setBackgroundResource(R.drawable.bg_settings_panel);
        settingsPanel.setPadding(dp(12), dp(12), dp(12), dp(12));
        settingsPanel.setVisibility(View.GONE);
        int rowIndex = ctrl.indexOfChild(row);
        settingsPanel.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ctrl.addView(settingsPanel, rowIndex);

        for (java.util.Map.Entry<Integer, View> entry : panelViews.entrySet()) {
            int id = entry.getKey();
            View v = entry.getValue();
            if (v == null) continue;
            originalVisibility.put(id, v.getVisibility());
            naturalVisibility.put(id, v.getVisibility());
            ViewGroup old = (ViewGroup) v.getParent();
            if (old != null) old.removeView(v);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = dp(200);
            lp.height = dp(48);
            lp.setMargins(dp(6), dp(6), dp(6), dp(6));
            v.setLayoutParams(lp);
            settingsPanel.addView(v);
        }
        // 选集/下一集上控制行：一键可达，不必先开面板；可见性仍由 EpisodeManager 管理
        {
            int ti = row.indexOfChild(tabs);
            for (int id : new int[]{R.id.btnEpisodeList, R.id.btnNextEp}) {
                View v = findViewById(id);
                if (v == null) continue;
                ViewGroup oldp = (ViewGroup) v.getParent();
                if (oldp != null) oldp.removeView(v);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
                rlp.setMargins(dp(4), 0, dp(4), 0);
                v.setLayoutParams(rlp);
                row.addView(v, ti);
                ti++;
            }
        }
        Button danmuBtn = new Button(this);
        danmuBtn.setId(R.id.btn_panel_danmu);
        danmuBtn.setText("弹幕设置");
        danmuBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        danmuBtn.setTextColor(c(R.color.text_on_scrim));
        danmuBtn.setBackgroundResource(R.drawable.bg_control_btn);
        danmuBtn.setFocusable(true);
        danmuBtn.setOnClickListener(v -> danmuManager.showSettings());
        GridLayout.LayoutParams danmuLp = new GridLayout.LayoutParams();
        danmuLp.width = dp(200);
        danmuLp.height = dp(48);
        danmuLp.setMargins(dp(6), dp(6), dp(6), dp(6));
        settingsPanel.addView(danmuBtn, danmuLp);
        panelDanmuBtn = danmuBtn;
        Button lockBtn = new Button(this);
        lockBtn.setId(R.id.btn_panel_lock);
        lockBtn.setText("锁定画面");
        lockBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        lockBtn.setTextColor(c(R.color.text_on_scrim));
        lockBtn.setBackgroundResource(R.drawable.bg_control_btn);
        lockBtn.setFocusable(true);
        lockBtn.setOnClickListener(v -> {
            isLocked = true;
            animatePanelOut();
            showCtrl(true);
        });
        GridLayout.LayoutParams lockLp = new GridLayout.LayoutParams();
        lockLp.width = dp(200);
        lockLp.height = dp(48);
        lockLp.setMargins(dp(6), dp(6), dp(6), dp(6));
        settingsPanel.addView(lockBtn, lockLp);
        panelLockBtn = lockBtn;
    }

    private void showSettingsPanel(int tabId, Button tab) {
        if (settingsPanel == null) return;
        showCtrl(true);
        activeTab = tab;
        for (Button b : tabButtons) {
            b.setTextColor(b == tab ? c(R.color.text_white) : c(R.color.text_on_scrim));
        }

        java.util.List<View> items = new java.util.ArrayList<>();
        if (tabId == R.id.tab_play) {
            addPanelItem(items, R.id.btnSpeed);
            addPanelItem(items, R.id.btnRatio);
            addPanelItem(items, R.id.btnSkip);
        } else if (tabId == R.id.tab_subtitle) {
            addPanelItem(items, R.id.btnSubtitleTrack);
            addPanelItem(items, R.id.btnSubtitleStyle);
            addPanelItem(items, R.id.btnAudioTrack);
        } else if (tabId == R.id.tab_video) {
            addPanelItem(items, R.id.btnHdrToggle);
            addPanelItem(items, R.id.btnBrightness);
            addPanelItem(items, R.id.btnQuality);
        } else if (tabId == R.id.tab_danmu) {
            if (panelDanmuBtn != null) items.add(panelDanmuBtn);
        } else if (tabId == R.id.tab_more) {
            addPanelItem(items, R.id.btnInfo);
            if (panelLockBtn != null) items.add(panelLockBtn);
        }

        settingsPanel.removeAllViews();
        for (int i = 0; i < items.size(); i++) {
            View v = items.get(i);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams(
                    GridLayout.spec(i / 4), GridLayout.spec(i % 4, 1f));
            lp.width = 0;
            lp.height = dp(48);
            lp.setMargins(dp(6), dp(6), dp(6), dp(6));
            settingsPanel.addView(v, lp);
        }
        boolean wasVisible = settingsPanel.getVisibility() == View.VISIBLE;
        settingsPanel.setVisibility(View.VISIBLE);
        settingsPanel.animate().cancel();
        if (!wasVisible) animatePanelIn();
        else { settingsPanel.setAlpha(1f); settingsPanel.setTranslationY(0f); }
        settingsPanel.post(() -> {
            if (items.size() > 0) items.get(0).requestFocus();
        });
    }

    private void animatePanelIn() {
        settingsPanel.setAlpha(0f);
        settingsPanel.setTranslationY(dp(16));
        settingsPanel.animate().alpha(1f).translationY(0f)
                .setDuration(220).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    private void animatePanelOut() {
        if (settingsPanel == null || settingsPanel.getVisibility() != View.VISIBLE) return;
        settingsPanel.animate().cancel();
        settingsPanel.animate().alpha(0f).translationY(dp(16))
                .setDuration(160).setInterpolator(new android.view.animation.AccelerateInterpolator())
                .withEndAction(() -> settingsPanel.setVisibility(View.GONE)).start();
    }

    private void addPanelItem(java.util.List<View> items, int id) {
        View v = panelViews.get(id);
        if (v != null && v.getVisibility() != View.GONE) items.add(v);
    }

    private void showCtrl(boolean show) {
        if (!show && settingsPanel != null && settingsPanel.getVisibility() == View.VISIBLE) {
            return; // 二级面板打开时不自动隐藏
        }
        if (show && isLocked) {
            btnLock.setVisibility(View.GONE);
            return;
        }
        ctrlVis = show;
        controller.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
        topBar.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
        btnLock.setVisibility(View.GONE);
        btnDanmu.setVisibility(View.GONE);
        if (show) {
            updateTitle();
            resetHideTimer();
        }
        else hideSystemUi();
    }
    private void resetHideTimer() {
        handler.removeCallbacks(hideC);
        handler.postDelayed(hideC, 5000);
    }
    private final Runnable hideC = () -> {
        // 焦点在控制器按钮上时推迟隐藏，infoPanel/顶栏/无焦点时正常隐藏
        if (controller.hasFocus() || btnDanmu.hasFocus() || btnLock.hasFocus()
                || btnCloudMode.hasFocus() || btnBrightness.hasFocus() || btnSkip.hasFocus()
                || btnInfo.hasFocus() || btnBack.hasFocus()
                || (btnHdrToggle != null && btnHdrToggle.hasFocus())
                || (btnQuality != null && btnQuality.hasFocus())) {
            resetHideTimer();
            return;
        }
        showCtrl(false);
    };

    private void setupFocusAutoHide() {
        View.OnFocusChangeListener l = (v, hasFocus) -> {
            if (hasFocus) resetHideTimer();
        };
        btnPlayPause.setOnFocusChangeListener(l);
        btnRewind.setOnFocusChangeListener(l);
        btnForward.setOnFocusChangeListener(l);
        btnSpeed.setOnFocusChangeListener(l);
        btnRatio.setOnFocusChangeListener(l);
        btnInfo.setOnFocusChangeListener(l);
        if (btnQuality != null) btnQuality.setOnFocusChangeListener(l);
        btnEpisodeList.setOnFocusChangeListener(l);
        btnNextEp.setOnFocusChangeListener(l);
        btnBack.setOnFocusChangeListener(l);
        btnDanmu.setOnFocusChangeListener(l);
        btnLock.setOnFocusChangeListener(l);
        btnCloudMode.setOnFocusChangeListener(l);
        if (btnBrightness != null) btnBrightness.setOnFocusChangeListener(l);
        if (btnSkip != null) btnSkip.setOnFocusChangeListener(l);
        View btnAudioTrack = findViewById(R.id.btnAudioTrack);
        View btnSubtitleTrack = findViewById(R.id.btnSubtitleTrack);
        View btnSubtitleStyle = findViewById(R.id.btnSubtitleStyle);
        if (btnAudioTrack != null) btnAudioTrack.setOnFocusChangeListener(l);
        if (btnSubtitleTrack != null) btnSubtitleTrack.setOnFocusChangeListener(l);
        if (btnSubtitleStyle != null) btnSubtitleStyle.setOnFocusChangeListener(l);
        if (btnHdrToggle != null) btnHdrToggle.setOnFocusChangeListener(l);
        btnCloseInfo.setOnFocusChangeListener(l);
        infoPanel.setOnFocusChangeListener(l);
    };

    private void updateTime() {
        if (player == null) return;
        long cur = player.getCurrentPosition(), dur = player.getDuration();
        seekBar.setMax((int) Math.max(dur, 1));
        seekBar.setKeyProgressIncrement(5000); // 方向键每次 5 秒
        // 防抖期间不覆盖 UI，避免抽搐（tvTime 和 seekBar 进度由 onProgressChanged 控制）
        if (pendingSeekMs < 0) {
            tvTime.setText(FormatUtils.fmt(cur) + " / " + FormatUtils.fmt(dur));
            seekBar.setProgress((int) cur);
        }
        // 已缓冲区间：更强对比度 + 时间行右侧读数，避免 30s 预载在长视频里被拇指完全遮住
        long buffered = player.getBufferedPosition();
        if (buffered == C.TIME_UNSET || buffered < cur) buffered = cur;
        if (dur > 0) buffered = Math.min(buffered, dur);
        seekBar.setSecondaryProgress((int) buffered);
        updateBufferState(cur, buffered, dur);
        if (danmuManager != null) danmuManager.setPlayTime(cur);
        // 实时监测片尾位置
        if (!outroSkipped && dur > 0) {
            SharedPreferences sp = getSharedPreferences("fntv_prefs", MODE_PRIVATE);
            String sid = parentGuid != null && !parentGuid.isEmpty() ? parentGuid : (itemTV != null ? itemTV : null);
            if (sid != null) {
                int outroSec = sp.getInt("skip_" + sid + "_outro", 0);
                if (outroSec > 0) Log.d(TAG, "片尾检测: cur=" + (cur/1000) + "s dur=" + (dur/1000) + "s 阈值=" + (dur/1000 - outroSec) + "s");
                if (outroSec > 0 && cur / 1000 > dur / 1000 - outroSec) {
                outroSkipped = true;
                danmuManager.showDanmuStatus("检测到片尾");
                if (episodeManager != null && episodeManager.hasNext())
                    handler.postDelayed(() -> episodeManager.playNext(), 1000);
                }
            }
        }
        handler.postDelayed(timeR, 200);
    }

    /** 缓冲状态唯一出口：正常显示余量，低余量/缓冲中转为警示色 */
    private void updateBufferState(long cur, long buffered, long dur) {
        if (tvBufferState == null) return;
        String label;
        int color;
        long lead = Math.max(0, buffered - cur);
        if (player.getPlaybackState() == Player.STATE_BUFFERING) {
            label = "缓冲中…";
            color = c(R.color.status_warn);
        } else if (dur <= 0) {
            label = "";
            color = c(R.color.text_on_scrim);
        } else if (lead < 5000) {
            label = "缓冲不足 " + lead / 1000 + "s";
            color = c(R.color.status_warn);
        } else {
            label = "已缓冲 " + (lead / 5000) * 5 + "s";
            color = c(R.color.text_on_scrim);
        }
        if (!label.equals(lastBufferLabel)) {
            tvBufferState.setText(label);
            tvBufferState.setVisibility(label.isEmpty() ? View.GONE : View.VISIBLE);
            lastBufferLabel = label;
        }
        if (color != lastBufferColor) {
            tvBufferState.setTextColor(color);
            lastBufferColor = color;
        }
    }

    private final Runnable timeR = () -> {
        if (player != null) {
            int state = player.getPlaybackState();
            if (player.isPlaying() || state == Player.STATE_BUFFERING || state == Player.STATE_READY) {
                updateTime();
            }
        }
    };

    private void probeWithMediaExtractor() {
        if (mediaGuid == null || baseUrl == null) return;
        final String url = baseUrl + "/v/api/v1/media/range/" + mediaGuid;
        new Thread(() -> {
            try {
                android.media.MediaExtractor ex = new android.media.MediaExtractor();
                try {
                    ex.setDataSource(url);
                    for (int i = 0; i < ex.getTrackCount(); i++) {
                        android.media.MediaFormat mf = ex.getTrackFormat(i);
                        String mime = mf.getString(android.media.MediaFormat.KEY_MIME);
                        if (mime == null) continue;
                        if (mime.startsWith("video/")) {
                            if (streamVWidth <= 0) streamVWidth = mf.containsKey(android.media.MediaFormat.KEY_WIDTH) ? mf.getInteger(android.media.MediaFormat.KEY_WIDTH) : 0;
                            if (streamVHeight <= 0) streamVHeight = mf.containsKey(android.media.MediaFormat.KEY_HEIGHT) ? mf.getInteger(android.media.MediaFormat.KEY_HEIGHT) : 0;
                            if (streamBitrate <= 0) streamBitrate = mf.containsKey(android.media.MediaFormat.KEY_BIT_RATE) ? mf.getInteger(android.media.MediaFormat.KEY_BIT_RATE) : 0;
                            if (streamVCodec.isEmpty()) streamVCodec = mime.replace("video/", "");
                        }
                    }
                } finally { ex.release(); }
            } catch (Exception e) {
                Log.w(TAG, "MediaExtractor 失败: " + e.getMessage());
            }
        }).start();
    }

    private void updateInfo() {
        if (player == null) return;
        Format vf = player.getVideoFormat();
        Format af = player.getAudioFormat();

        // 视频（左列）
        StringBuilder v = new StringBuilder();
        v.append("── 视频 ──\n");
        String codec = FormatUtils.fmtVideoCodec(streamVCodec.isEmpty() ? (vf != null ? vf.codecs : null) : streamVCodec);
        v.append("编码 ").append(codec).append("\n");
        // 优先用 ExoPlayer 实际解码的格式（切换画质后自动更新）
        int w = vf != null && vf.width > 0 ? vf.width : streamVWidth;
        int h = vf != null && vf.height > 0 ? vf.height : streamVHeight;
        if (w > 0 && h > 0) v.append("分辨率 ").append(w).append("×").append(h).append("\n");
        float fps = 0;
        if (!streamVFps.isEmpty()) { try { fps = Float.parseFloat(streamVFps.replaceAll("[^0-9.]", "")); } catch (Exception ignored) {} }
        if (fps <= 0 && vf != null) fps = vf.frameRate;
        if (fps > 0) v.append("帧率 ").append(String.format("%.3f fps", fps)).append("\n");
        if (vf != null && vf.bitrate > 0) v.append("码率 ").append(FormatUtils.formatBitrate(vf.bitrate)).append("\n");
        else if (streamBitrate > 0) v.append("码率 ").append(FormatUtils.formatBitrate(streamBitrate)).append("\n");
        if (streamVBitDepth > 0) v.append("色深 ").append(streamVBitDepth).append("bit\n");
        if (streamVHdr || (vf != null && vf.colorInfo != null)) v.append("HDR10\n");
        v.append("解码 ").append(actualVideoDecoder.isEmpty() ? (isHwDecode ? "硬解" : "软解") : actualVideoDecoder);
        infoText.setText(v.toString());

        // 音频（右列）
        StringBuilder a = new StringBuilder();
        a.append("── 音频 ──\n");
        if (af != null) {
            String ac = FormatUtils.fmtAudioCodec(af.codecs != null ? af.codecs : af.sampleMimeType);
            a.append("编码 ").append(ac).append("\n");
            int ch = af.channelCount;
            a.append("声道 ").append(ch > 0 ? (ch == 8 ? "7.1" : ch == 6 ? "5.1" : ch + "ch") : "?").append("\n");
            a.append("采样 ").append(af.sampleRate > 0 ? af.sampleRate + "Hz" : "?").append("\n");
            if (af.bitrate > 0) a.append("码率 ").append(af.bitrate/1000).append("kbps\n");
            a.append("解码 ").append(actualAudioDecoder.isEmpty() ? (isHwDecode ? "硬解" : "软解") : actualAudioDecoder);
            // 显示用户选择的音轨（如有）
            String selAudio = cloudStreamManager != null ? cloudStreamManager.getLastAudioTrackLabel() : "";
            if (!selAudio.isEmpty() && !selAudio.equals("默认")) {
                a.append("\n已选 ").append(selAudio);
            }
        } else {
            a.append("无音轨\n");
        }
        if (infoTextAudio != null) infoTextAudio.setText(a.toString());

        // 额外信息（字幕、音轨、时长）
        StringBuilder x = new StringBuilder();
        // 额外音轨
        if (streamAudioTracks != null && streamAudioTracks.size() > 1) {
            for (int i = 1; i < streamAudioTracks.size(); i++) {
                StreamResponse.AudioStreamInfo asi = streamAudioTracks.get(i);
                String an = FormatUtils.fmtAudioCodec(asi.codecName);
                String al = asi.language != null && !asi.language.isEmpty() ? asi.language : "";
                String ach = asi.channels > 0 ? (asi.channels == 8 ? "7.1" : asi.channels == 6 ? "5.1" : asi.channels + "ch") : "?";
                String ab = asi.bps > 0 ? " " + FormatUtils.formatBitrate(asi.bps) : "";
                x.append("音轨").append(i + 1).append(" ").append(an);
                if (!al.isEmpty()) x.append(" ").append(al);
                x.append(" ").append(ach).append(ab).append("  ");
            }
        }
        // 字幕
        if (streamSubtitleTracks != null && !streamSubtitleTracks.isEmpty()) {
            if (x.length() > 0) x.append("\n");
            x.append("字幕 ");
            for (int i = 0; i < streamSubtitleTracks.size(); i++) {
                StreamResponse.SubtitleStreamInfo sub = streamSubtitleTracks.get(i);
                if (i > 0) x.append("  ");
                String sf = sub.codecName != null ? sub.codecName.toUpperCase() : "?";
                String lang = sub.language != null && !sub.language.isEmpty() ? sub.language : "?";
                String def = sub.isDefault != 0 ? "[默认]" : "";
                x.append(sf).append(" ").append(lang).append(def);
            }
        }
        // 时长
        long durMs = player.getDuration();
        if (durMs > 0) {
            if (x.length() > 0) x.append("\n");
            x.append("时长 ").append(FormatUtils.fmtTime((int)(durMs/1000)));
        }
        // 已下载/缓存数据量 与 总数据量
        long loadedBytes = OkHttpExoDataSource.getLoadedBytes();
        long totalBytes = streamFileSize;
        if (totalBytes <= 0 && !useHls) totalBytes = OkHttpExoDataSource.lastTotalLength;
        if (x.length() > 0) x.append("\n");
        x.append("已缓存 ").append(loadedBytes > 0 ? FormatUtils.fmtSize(loadedBytes) : "0 KB");
        x.append(" / ");
        if (totalBytes > 0) {
            x.append(FormatUtils.fmtSize(totalBytes)).append(" (")
                    .append(Math.min(100, loadedBytes * 100 / totalBytes)).append("%)");
        } else {
            x.append("未知");
        }
        if (infoTextExtra != null) infoTextExtra.setText(x.toString());
    }

    // ========== 弹幕全部移至 DanmuManager ==========

    // ========== 进度保存 ==========

    private void startSave() { handler.removeCallbacks(saveR); handler.postDelayed(saveR, 10000); }
    private void stopSave() { handler.removeCallbacks(saveR); }
    private final Runnable saveR = new Runnable() {
        @Override public void run() { saveProgress(); handler.postDelayed(this, 15000); }
    };

    private void saveProgress() {
        if (player == null || player.getPlaybackState() != Player.STATE_READY) return;
        long p = player.getCurrentPosition(); if (p <= 0) return;
        long ts = p / 1000;
        Map<String, Object> r = new HashMap<>();
        r.put("item_guid", itemGuid); r.put("media_guid", mediaGuid);
        r.put("video_guid", videoGuid != null ? videoGuid : "");
        r.put("audio_guid", audioGuid != null ? audioGuid : "");
        r.put("subtitle_guid", subtitleGuid != null ? subtitleGuid : "_no_display_");
        // 非原画模式：用切换后的分辨率和码率，并记录 play_link
        if (customQualityBitrate > 0 && !customQualityRes.isEmpty()) {
            r.put("resolution", customQualityRes);
            r.put("bitrate", customQualityBitrate);
            if (!customPlayLink.isEmpty()) r.put("play_link", customPlayLink);
        } else {
            r.put("resolution", !streamResolution.isEmpty() ? streamResolution : (resolution != null ? resolution : ""));
            r.put("bitrate", streamBitrate);
        }
        r.put("ts", ts); r.put("duration", itemDuration > 0 ? itemDuration : player.getDuration()/1000);
        apiManager.setReferer(baseUrl + "/v/video/" + itemGuid + "?media_guid=" + mediaGuid);
        Log.d(TAG, "recordPlayStatus 请求: " + (r != null ? new com.google.gson.Gson().toJson(r) : "null"));
        apiManager.getApi().recordPlayStatus(r).enqueue(new retrofit2.Callback<ApiResponse<Object>>() {
            @Override public void onResponse(retrofit2.Call<ApiResponse<Object>> call, retrofit2.Response<ApiResponse<Object>> response) {
                String respBody = response.body() != null
                        ? "code=" + response.body().code + " msg='" + response.body().msg + "' data=" + response.body().data
                        : "nullBody";
                Log.d(TAG, "recordPlayStatus 响应: HTTP " + response.code() + " " + respBody
                        + " (raw: " + (response.body() != null ? new com.google.gson.Gson().toJson(response.body()) : "null") + ")");
            }
            @Override public void onFailure(retrofit2.Call<ApiResponse<Object>> call, Throwable t) {
                Log.e(TAG, "recordPlayStatus 失败: " + t.getMessage());
            }
        });
    }

    // ========== 按键 ==========

    @Override public boolean onKeyDown(int k, KeyEvent e) {
        if (settingsPanel != null && settingsPanel.getVisibility() == View.VISIBLE
                && (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE)) {
            animatePanelOut();
            if (activeTab != null) activeTab.requestFocus();
            return true;
        }
        if (isLocked) {
            if (k == KeyEvent.KEYCODE_BACK) {
                if (btnLock.hasFocus() || controller.hasFocus()) {
                    controller.clearFocus();
                    btnLock.clearFocus();
                    return true;
                }
                isLocked = false;
                btnLock.setImageResource(R.drawable.ic_unlock);
                showCtrl(true);
                btnPlayPause.postDelayed(new Runnable() { @Override public void run() { btnPlayPause.requestFocus(); } }, 50);
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
                isLocked = false;
                btnLock.setImageResource(R.drawable.ic_unlock);
                showCtrl(true);
                btnPlayPause.postDelayed(new Runnable() { @Override public void run() { btnPlayPause.requestFocus(); } }, 50);
                return true;
            }
            return true;
        }
        if (ctrlVis) {
            switch (k) {
                case KeyEvent.KEYCODE_BACK:
                    if (infoVis) { toggleInfo(); return true; }
                    // 有控件焦点 → 清掉，自动回退到 playerView
                    if (controller.hasFocus() || btnDanmu.hasFocus() || btnLock.hasFocus() || btnCloudMode.hasFocus() || btnBrightness.hasFocus() || btnSkip.hasFocus() || topBar.hasFocus() || btnBack.hasFocus()) {
                        topBar.clearFocus();
                        controller.clearFocus();
                        btnDanmu.clearFocus();
                        btnLock.clearFocus();
                        return true;
                    }
                    // 无按钮焦点（playerView 或其它）→ 收起控制栏
                    showCtrl(false);
                    return true;
                // LEFT/RIGHT 由 SeekBar 自身处理（已设 keyProgressIncrement=5000）
                case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
                    if (seekBar.hasFocus() || btnRewind.hasFocus() || btnForward.hasFocus()
                            || btnSpeed.hasFocus() || btnRatio.hasFocus() || btnInfo.hasFocus()
                            || btnEpisodeList.hasFocus() || btnNextEp.hasFocus() || btnBrightness.hasFocus() || btnSkip.hasFocus()) {
                        return true;
                    }
                    togglePlay(); return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    // 顶栏按上→收起，其余情况交给系统焦点导航
                    if (topBar.hasFocus() || btnCloudMode.hasFocus()) {
                        showCtrl(false);
                        return true;
                    }
                    return super.onKeyDown(k, e);
                case KeyEvent.KEYCODE_INFO: case KeyEvent.KEYCODE_MENU:
                    toggleInfo(); return true;
            }
            return super.onKeyDown(k, e);
        } else {
            switch (k) {
                case KeyEvent.KEYCODE_BACK:
                    // 控制栏隐藏时单击 BACK 直接退出：电视遥控器上 BACK 即"返回"，
                    // 旧的双击确认窗口会被慢速按键不断重置，用户感知为退不出去
                    restoreOrientation();
                    finish();
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_DPAD_UP:
                    showCtrl(true);
                    btnPlayPause.postDelayed(new Runnable() { @Override public void run() { btnPlayPause.requestFocus(); } }, 50);
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT: {
                    long step = k == KeyEvent.KEYCODE_DPAD_LEFT ? -seekStep : seekStep;
                    long cur = pendingSeekMs >= 0 ? pendingSeekMs : (player != null ? player.getCurrentPosition() : 0);
                    long dur = player != null ? player.getDuration() : 0;
                    long target = Math.max(0, Math.min(dur, cur + step));
                    // 立即更新 UI
                    String timeText = FormatUtils.fmt(target) + " / " + FormatUtils.fmt(dur);
                    tvSeekOverlay.setText(timeText);
                    tvSeekOverlay.setVisibility(View.VISIBLE);
                    tvTime.setText(timeText);
                    handler.removeCallbacks(hideSeekOverlayR);
                    handler.postDelayed(hideSeekOverlayR, 2000);
                    // 防抖：真正 seek 延迟到停止操作后
                    pendingSeekMs = target;
                    if (seekCommitR != null) handler.removeCallbacks(seekCommitR);
                    seekCommitR = () -> {
                        if (player != null) {
                            player.seekTo(target);
                            if (danmuManager != null) danmuManager.onSeekTo(target);
                        }
                        pendingSeekMs = -1;
                    };
                    handler.postDelayed(seekCommitR, 1000);
                    return true;
                }
                case KeyEvent.KEYCODE_INFO: case KeyEvent.KEYCODE_MENU:
                    toggleInfo(); return true;
            }
            return super.onKeyDown(k, e);
        }
    }

    /** 播放失败的用户可见反馈：弹窗提供重试/退出，不再静默黑屏 */
    private void showPlayErrorDialog(PlaybackException e, Runnable onRetry) {
        showPlayErrorDialog(shortErrorReason(e), onRetry);
    }

    /** 播放失败唯一反馈出口：任何取数/播放阶段的失败都必须落到这里，禁止静默黑屏 */
    private void showPlayErrorDialog(String reason, Runnable onRetry) {
        handler.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            androidx.appcompat.app.AlertDialog.Builder b =
                    new androidx.appcompat.app.AlertDialog.Builder(this)
                            .setTitle("播放失败")
                            .setMessage(reason)
                            .setNegativeButton("退出播放", (d, w) -> finish());
            if (onRetry != null) b.setPositiveButton("重试", (d, w) -> onRetry.run());
            b.setCancelable(false);
            b.show();
        });
    }

    /** 取数阶段（play/info、stream）失败的统一文案与重试动作 */
    private void showFetchErrorDialog(String stage, Throwable t) {
        String reason = t != null && t.getMessage() != null && !t.getMessage().isEmpty()
                ? stage + "失败：" + t.getMessage()
                : stage + "失败，请检查 NAS 服务或网络后重试。";
        showPlayErrorDialog(reason, this::loadPlayInfo);
    }

    /** 把播放异常压缩成一句用户能懂、能行动的话 */
    private String shortErrorReason(PlaybackException e) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        if (m.contains("NO_EXCEEDS_CAPABILITIES") || m.toLowerCase().contains("exceeds capabilities")) {
            return "当前设备不支持该视频的解码格式（例如 4K HEVC Main10）。可尝试更换片源，或在设置中切换解码模式。";
        }
        int code = OkHttpExoDataSource.lastResponseCode;
        if (code == 401 || code == 403) {
            return "登录态已失效（HTTP " + code + "），请重新登录。";
        }
        if (code >= 400) {
            return "服务器响应异常（HTTP " + code + "），请检查 NAS 服务或网络后重试。";
        }
        return "播放出错：" + (m.isEmpty() ? e.getClass().getSimpleName() : m);
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private TextView tvSeekOverlay;
    private final Runnable hideSeekOverlayR = () -> { if (tvSeekOverlay != null) tvSeekOverlay.setVisibility(View.GONE); };


    /** 控制栏隐藏时显示进度时间浮层 */
    private void showSeekOverlay() {
        if (player == null) return;
        updateTime();
        tvSeekOverlay.setText(FormatUtils.fmt(player.getCurrentPosition()) + " / " + FormatUtils.fmt(player.getDuration()));
        tvSeekOverlay.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideSeekOverlayR);
        handler.postDelayed(hideSeekOverlayR, 2000);
    }

    private boolean isTvDevice() {
        android.app.UiModeManager uiModeManager = (android.app.UiModeManager) getSystemService(UI_MODE_SERVICE);
        return uiModeManager != null
                && uiModeManager.getCurrentModeType() == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION;
    }

    @Override
    public void finish() {
        // 退出时恢复系统亮度
        try {
            android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.screenBrightness = -1f; // 恢复系统默认
            getWindow().setAttributes(lp);
        } catch (Exception ignored) {}
        super.finish();
    }

    private void restoreOrientation() {
        if (isTvDevice()) {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        } else {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        }
    }

    @Override protected void onPause() {
        super.onPause();
        restoreOrientation();
    }
    @Override protected void onStop() { super.onStop(); saveProgress(); if (player != null) player.setPlayWhenReady(false); }
    @Override protected void onDestroy() {
        saveProgress();
        super.onDestroy(); handler.removeCallbacksAndMessages(null);
        if (danmuManager != null) { danmuManager.destroy(); }
        if (player != null) { player.release(); player = null; }
    }
}


