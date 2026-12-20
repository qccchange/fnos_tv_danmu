package com.fntv.app;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import com.fntv.app.api.FnApiManager;
import com.fntv.app.api.model.*;
import com.fntv.app.util.SimpleImageLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

public class HomeActivity extends AppCompatActivity {

    private Button tabMovies, tabLibrary, tabSettings;
    private View btnRefresh;
    private ImageView ivRefreshIcon;
    private List<PlayListItem> pendingFolderPlaylist = null;
    private int folderViewMode = 0;   // 0=列表（默认） 1=网状
    private int folderSortCol = 0;    // 0=名称（默认） 1=时长
    private int folderSortOrder = 0;  // 0=升序（默认） 1=降序
    private List<PlayListItem> folderChildren = null;
    private String folderChildrenGuid = null;
    private LinearLayout folderBody = null;
    private boolean refreshing;
    private final Handler refreshPollHandler = new Handler(Looper.getMainLooper());
    private View panelMovies, panelLibrary, panelSettings;
    private LinearLayout moviesContainer, libraryContainer;
    private View topFocusAnchor;   // 焦点链虚拟顶端锚（1px，容器内）：跨容器 override 会被 FocusFinder 丢弃，链只能终止于容器内目标
    private TextView tvMoviesLoading, tvLibraryLoading, tvLibraryEmpty;
    private EditText etSearch;
    private boolean isSearching = false;
    private TextView tvSettingUsername, tvSettingServer, tvDecoderValue, tvDanmuUrl;
    private Button btnLogout, btnFeedback;
    private UpdateManager updateManager;
    private LinearLayout rlDecoderSetting, rlDanmuSetting, rlSeekStep, rlBufferTime;
    private TextView tvSeekStepValue, tvBufferTimeValue;

    private int currentTab = 0;
    private final List<MediaDbItem> mediaLibraries = new ArrayList<>();
    private boolean loadingPreviews = false;

    // 媒体库浏览排序状态
    private String currentBrowseGuid;
    private String currentBrowseTitle;
    private LinearLayout currentBrowseContainer;
    private TextView currentBrowseLoading;
    private int libSortColumnIndex = 0; // 0=添加日期, 1=发行日期
    private int libSortOrderIndex = 1;  // 0=升序, 1=降序

    private FnApiManager apiManager;
    private String baseUrl = "";
    private SharedPreferences prefs;
    private static final String PREF_DECODER = "decoder_mode";

    private long t0;
    private boolean overviewBuilt = false;
    private long backPressedTime = 0;
    private float fontScale = 1f;
    private String lastFocusedTag;
    private boolean focusRestorePending;
    private final java.util.Map<String, View> focusViews = new java.util.HashMap<>();
    // Hero = 焦点镜像（tvOS TopShelf 契约）：上方大图恒等于最近聚焦的 shelf 卡片，自身不再是独立浏览模式
    private ImageView carouselBg;
    private TextView carouselTitle, carouselMeta;


    // ==================== 导航栈 ====================
    // 每帧 = 一个页面 + 重建它所需的全部数据；navStack 的栈顶恒等于当前页面。
    // 跳转 = push 新帧（renderFrame 渲染）；BACK = pop 后重绘新栈顶；栈空时 BACK 走双击退出。
    // 横竖屏切换/从播放器返回 = 重绘当前帧（renderFrame 从数据重建视图，不重新 push）。
    // 帧类型语义与渲染映射见 renderFrame()。

    private static final int NAV_OVERVIEW = 0, NAV_BROWSE_MOVIE = 1, NAV_BROWSE_LIB = 2,
            NAV_LIVE = 3, NAV_DETAIL = 4, NAV_EPISODES = 5, NAV_SETTINGS = 6, NAV_LIB_MAIN = 7;

    /** 导航帧：记录一个页面的全部重建数据（列表/详情数据在异步加载完成后回填） */
    private static class NavFrame {
        final int type;
        String guid, title;              // BROWSE_*: 媒体库 guid/标题
        List<PlayListItem> list;         // BROWSE_*/LIVE/EPISODES: 缓存列表
        PlayListItem item;               // DETAIL: 条目 / EPISODES: 原始条目
        PlayInfoResponse info;           // DETAIL: 详情数据
        List<View> cachedViews;          // 离开帧时寄存的子视图：返回原样挂回，不重建不重刷
        int cachedScrollY = -1;          // 寄存时的滚动位置
        boolean dataStale;               // 数据会随时间过期（播放进度/已看态）：返回时重取而非挂回旧视图
        String seasonGuid;               // EPISODES: 列表未加载时的取数来源
        int seasonNumber;                // EPISODES: 季号
        int total;                       // LIVE: 条目总数（标题计数）
        NavFrame(int type) { this.type = type; }
    }

    private final java.util.Deque<NavFrame> navStack = new java.util.ArrayDeque<>();
    private boolean detailFetchPending = false;

    @Override

    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (navStack.isEmpty()) return;
        // 屏幕配置变化：按当前帧原样重绘（renderFrame 自带横竖屏适配）
        renderFrame(navStack.peek());
    }

    @Override

    protected void onCreate(Bundle savedInstanceState) {
        FntvApplication.applyTheme(this);
        t0 = System.currentTimeMillis();
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarColor(c(R.color.bg_dark));
        }

        prefs = getSharedPreferences("fntv_prefs", MODE_PRIVATE);
        fontScale = prefs.getFloat("font_scale", 1f);
        apiManager = FnApiManager.getInstance();
        baseUrl = prefs.getString("host", "").replaceAll("/+$", "");
        if (apiManager.getApi() == null && !baseUrl.isEmpty()) {
            apiManager.updateBaseUrl(baseUrl);
        }
        // 切换服务器时清空观看记录
        String lastHost = prefs.getString("last_host", "");
        if (!lastHost.equals(baseUrl) && !lastHost.isEmpty()) {
            prefs.edit().remove("watch_history").putString("last_host", baseUrl).apply();
        } else if (lastHost.isEmpty() && !baseUrl.isEmpty()) {
            prefs.edit().putString("last_host", baseUrl).apply();
        }
        initViews();
        setupTabs();
        setupSettings();
        setupLogout();
        updateManager.setup();
        setupFeedback();
        setupSearch();

        tvMoviesLoading.setVisibility(View.VISIBLE);
        tvMoviesLoading.setText("正在加载媒体库...");
        switchTab(pendingTab >= 0 ? pendingTab : 0);
        pendingTab = -1;
    }


    private void initViews() {
        tabMovies = findViewById(R.id.tabMovies);
        tabLibrary = findViewById(R.id.tabLibrary);
        tabSettings = findViewById(R.id.tabSettings);
        btnRefresh = findViewById(R.id.btnRefresh);
        ivRefreshIcon = findViewById(R.id.ivRefreshIcon);
        btnRefresh.setOnClickListener(v -> refreshHome());
        // 图标着色跟焦点：默认 text_secondary，聚焦换种子色（vector 基色与 day/night 同源）
        btnRefresh.setOnFocusChangeListener((v, hasFocus) -> {
            if (ivRefreshIcon != null) {
                ivRefreshIcon.setColorFilter(hasFocus ? accentColor() : c(R.color.text_secondary));
            }
        });
        panelMovies = findViewById(R.id.panelMovies);
        panelLibrary = findViewById(R.id.panelLibrary);
        panelSettings = findViewById(R.id.panelSettings);
        moviesContainer = findViewById(R.id.moviesGridContainer);
        libraryContainer = findViewById(R.id.libraryGridContainer);
        // 焦点放大溢出保护须覆盖整条祖先链：contentContainer/panel 的 ScrollView/moviesContainer
        // 任何一层 clipToPadding=true 都会把放大卡片的左溢绿环裁掉
        allowFocusOverflow(findViewById(R.id.contentContainer),
                (ViewGroup) ((ViewGroup) moviesContainer).getParent(),
                moviesContainer, libraryContainer);
        etSearch = findViewById(R.id.etSearch);
        tvMoviesLoading = findViewById(R.id.tvMoviesLoading);
        tvLibraryLoading = findViewById(R.id.tvLibraryLoading);
        tvLibraryEmpty = findViewById(R.id.tvLibraryEmpty);
        tvSettingUsername = findViewById(R.id.tvSettingUsername);
        tvSettingServer = findViewById(R.id.tvSettingServer);
        tvDecoderValue = findViewById(R.id.tvDecoderValue);
        btnLogout = findViewById(R.id.btnLogout);
        Button btnCheckUpdate = findViewById(R.id.btnCheckUpdate);
        updateManager = new UpdateManager(this, btnCheckUpdate, BuildConfig.VERSION_CODE);
        btnFeedback = findViewById(R.id.btnFeedback);
        rlDecoderSetting = findViewById(R.id.rlDecoderSetting);
        rlDanmuSetting = findViewById(R.id.rlDanmuSetting);
        rlSeekStep = findViewById(R.id.rlSeekStep);
        tvSeekStepValue = findViewById(R.id.tvSeekStepValue);
        rlBufferTime = findViewById(R.id.rlBufferTime);
        tvBufferTimeValue = findViewById(R.id.tvBufferTimeValue);
        tvDanmuUrl = findViewById(R.id.tvDanmuUrl);
        tvSettingServer.setText(prefs.getString("host", ""));

        TextView tvVersion = findViewById(R.id.tvVersionName);
        try {
            tvVersion.setText("FN TV v" + getPackageManager().getPackageInfo(getPackageName(), 0).versionName);
        } catch (Exception ignored) {}
    }


    // ======================== Tab ========================

    @Override

    protected void onResume() {
        super.onResume();
        if (navStack.isEmpty()) return;
        NavFrame f = navStack.peek();
        if (f.type == NAV_DETAIL) {
            if (f.dataStale) refreshDetail(f);   // 播放返回：重取 play/info 刷新继续播放进度
            else renderFrame(f);
        } else if (f.type == NAV_EPISODES) {
            if (f.dataStale) refreshEpisodes(f); // 播放返回：重取选集列表刷新"当前"标记
            else renderFrame(f);
        } else if (f.type == NAV_BROWSE_MOVIE || f.type == NAV_BROWSE_LIB) {
            if (f.dataStale) refreshBrowse(f);   // 播放返回：重取列表刷新已看/进度角标
            else renderFrame(f);
        } else if (f.type == NAV_OVERVIEW && !mediaLibraries.isEmpty() && overviewBuilt) {
            loadingPreviews = false;
            showOverview();
            loadAllPreviews();
            loadContinueWatching();
            loadLiveChannels();
        } else if (f.type == NAV_OVERVIEW && !overviewBuilt) {
            loadOverview();
        }
        // LIVE/LIB_MAIN/SETTINGS：视图树仍完整，无需重建
    }


    private void setupTabs() {
        tabMovies.setOnClickListener(v -> switchTab(0));
        tabLibrary.setOnClickListener(v -> switchTab(1));
        tabSettings.setOnClickListener(v -> switchTab(2));

        // 导航模型：按钮式点击切页（ENTER/触摸）；焦点只移动不切页，杜绝焦点劫持类跳页
    }


    private void switchTab(int index) {
        int prevTab = currentTab;
        if (btnRefresh != null) btnRefresh.setVisibility(index == 2 ? View.GONE : View.VISIBLE);
        // 已在该 Tab 的根页（无历史可清）：不重复重建
        if (index == prevTab && navStack.size() == 1) return;
        currentTab = index;
        // 离开媒体库 Tab 时清除搜索态（清文本；列表由 renderFrame 统一加载）
        if (prevTab == 1 && isSearching) { isSearching = false; etSearch.setText(""); }
        // Tab 切换 = 重置导航根：旧 Tab 的历史随上下文一起作废
        navStack.clear();
        NavFrame root = new NavFrame(rootFrameType(index));
        navStack.push(root);
        renderFrame(root);
        if (index == 0) tabMovies.requestFocus();
        else if (index == 1) tabLibrary.requestFocus();
        else tabSettings.requestFocus();
    }

    private static int rootFrameType(int tab) {
        return tab == 0 ? NAV_OVERVIEW : (tab == 1 ? NAV_LIB_MAIN : NAV_SETTINGS);
    }

    /** 只切面板可见性与 Tab 选中态（不改导航栈）：进入详情页等跨面板跳转用 */
    private void showPanel(int index) {
        currentTab = index;
        View[] panels = {panelMovies, panelLibrary, panelSettings};
        for (int i = 0; i < panels.length; i++) {
            boolean show = i == index;
            boolean wasShown = panels[i].getVisibility() == View.VISIBLE;
            panels[i].setVisibility(show ? View.VISIBLE : View.GONE);
            if (show && !wasShown) {   // 宪法·连续性：面板隐→显 200ms 淡入，帧切换/返回不再硬切
                panels[i].setAlpha(0f);
                panels[i].animate().alpha(1f).setDuration(200).start();
            }

        }
        tabMovies.setSelected(index == 0);
        tabLibrary.setSelected(index == 1);
        tabSettings.setSelected(index == 2);
    }

    /** 按帧数据重建页面（幂等；异步帧渲染完成后把列表回填进帧，供返回/旋转复用） */
    /** 帧类型对应的渲染容器 */
    private LinearLayout containerFor(int type) {
        return (type == NAV_BROWSE_LIB || type == NAV_LIB_MAIN) ? libraryContainer : moviesContainer;
    }

    private android.widget.ScrollView scrollParentOf(View v) {
        android.view.ViewParent p = v.getParent();
        while (p != null) {
            if (p instanceof android.widget.ScrollView) return (android.widget.ScrollView) p;
            p = p.getParent();
        }
        return null;
    }

    /** 进详情前寄存当前帧的子视图与滚动位置：返回时原样挂回，停留位置与焦点不丢 */
    private void stashFrameViews(NavFrame f) {
        LinearLayout cont = containerFor(f.type);
        android.widget.ScrollView sv = scrollParentOf(cont);
        f.cachedScrollY = sv != null ? sv.getScrollY() : -1;
        List<View> saved = new ArrayList<>();
        for (int i = cont.getChildCount() - 1; i >= 0; i--) {
            View v = cont.getChildAt(i);
            cont.removeView(v);
            saved.add(0, v);
        }
        f.cachedViews = saved;
    }

    private void renderFrame(NavFrame f) {
        // 寄存恢复路径：视图树原样挂回，跳过重建/网络/滚动归零
        if (f.cachedViews != null && !f.cachedViews.isEmpty()) {
            LinearLayout cont = containerFor(f.type);
            cont.removeAllViews();
            for (View v : f.cachedViews) cont.addView(v);
            if (f.cachedScrollY >= 0) {
                final android.widget.ScrollView sv = scrollParentOf(cont);
                if (sv != null) {
                    // post() 会跑在 layout 之前被钳回 0；用一次性 PreDraw 在布局完成后恢复
                    sv.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                        @Override public boolean onPreDraw() {
                            sv.getViewTreeObserver().removeOnPreDrawListener(this);
                            sv.scrollTo(0, f.cachedScrollY);
                            return true;
                        }
                    });
                }
            }
            restoreFocusIfNeeded();
            // 寄存期间加载链随旧容器死掉：挂回后重启懒加载，缓存命中直出、未命中续链
            loadImagesLazily(cont, 0);
            return;
        }
        switch (f.type) {
            case NAV_OVERVIEW:
                showPanel(0);
                if (overviewBuilt && !mediaLibraries.isEmpty()) {
                    loadingPreviews = false;
                    showOverview();
                    loadAllPreviews();
                    loadContinueWatching();
                    loadLiveChannels();
                } else {
                    loadOverview();
                }
                break;
            case NAV_BROWSE_MOVIE:
                showPanel(0);
                if (f.list != null) { renderGridInContainer(f.list, f.title, moviesContainer); restoreFocusIfNeeded(); }
                else browseItemsInContainer(f.guid, f.title, moviesContainer, tvMoviesLoading, f);
                break;
            case NAV_BROWSE_LIB:
                showPanel(1);
                etSearch.setVisibility(View.GONE);
                if (f.list != null) { renderGridInContainer(f.list, f.title, libraryContainer); restoreFocusIfNeeded(); }
                else browseItemsInContainer(f.guid, f.title, libraryContainer, tvLibraryLoading, f);
                break;
            case NAV_LIVE:
                showPanel(0);
                if (f.list != null) {
                    moviesContainer.removeAllViews();
                    renderLiveChannelGrid(f.list, f.total);
                    restoreFocusIfNeeded();
                } else {
                    fetchLiveChannels(f);
                }
                break;
            case NAV_LIB_MAIN:
                showPanel(1);
                etSearch.setText("");
                loadMediaLibraries();
                break;
            case NAV_DETAIL:
                showPanel(0);
                buildDetailPage(f.item, f.info);
                break;
            case NAV_EPISODES:
                showPanel(0);
                if (f.list != null) showEpisodes(f.list, f.seasonNumber, f.item);
                else loadEpisodesForSeason(f.seasonGuid, f.seasonNumber, f.item, f);
                break;
            case NAV_SETTINGS:
                showPanel(2);
                break;
        }
    }

    /** 逐层返回：弹出当前帧，重绘上一层 */
    private void navigateBack() {
        if (navStack.size() <= 1) return;
        navStack.pop();
        renderFrame(navStack.peek());
    }

    /** 播放返回刷新详情：重取 play/info 后整页重建（继续播放进度/已看态随之更新） */
    private void refreshDetail(NavFrame f) {
        if (f.item == null || f.item.guid == null) { renderFrame(f); return; }
        Map<String, String> body = new HashMap<>();
        body.put("item_guid", f.item.guid);
        apiManager.getApi().getPlayInfo(body).enqueue(new Callback<ApiResponse<PlayInfoResponse>>() {
            @Override public void onResponse(Call<ApiResponse<PlayInfoResponse>> call,
                                             Response<ApiResponse<PlayInfoResponse>> response) {
                if (navStack.peek() != f) return;   // 用户已离开该帧，不再回填
                f.dataStale = false;
                if (response.isSuccessful() && response.body() != null && response.body().code == 0
                        && response.body().data != null) {
                    f.info = response.body().data;
                }
                renderFrame(f);
            }
            @Override public void onFailure(Call<ApiResponse<PlayInfoResponse>> call, Throwable t) {
                if (navStack.peek() != f) return;
                f.dataStale = false;
                renderFrame(f);   // 取数失败仍挂回旧视图，不让页面空着
            }
        });
    }

    /** 播放返回刷新选集：重取季列表，"当前"标记随之更新 */
    private void refreshEpisodes(NavFrame f) {
        if (f.seasonGuid == null) { renderFrame(f); return; }
        f.dataStale = false;
        loadEpisodesForSeason(f.seasonGuid, f.seasonNumber, f.item, f);
    }

    /** 播放返回刷新浏览网格：重取列表，已看/进度角标随之更新 */
    private void refreshBrowse(NavFrame f) {
        f.dataStale = false;
        f.list = null;   // 作废缓存列表，强制走网络重取
        if (f.type == NAV_BROWSE_MOVIE) {
            browseItemsInContainer(f.guid, f.title, moviesContainer, tvMoviesLoading, f);
        } else {
            browseItemsInContainer(f.guid, f.title, libraryContainer, tvLibraryLoading, f);
        }
    }

    /** 顶部刷新：重拉当前 Tab 数据；按钮显示刷新状态，直至加载完成或 8s 超时 */
    private void refreshHome() {
        if (refreshing || currentTab == 2) return;
        refreshing = true;
        startRefreshSpin();
        if (currentTab == 0) loadOverview();
        else loadMediaLibraries();
        refreshPoll(0);
    }

    private void refreshPoll(final int tries) {
        boolean done = currentTab == 0 ? overviewBuilt
                : (tvLibraryEmpty.getVisibility() == View.VISIBLE || libraryContainer.getChildCount() > 0);
        if (done || tries >= 26) { stopRefresh(); return; }
        refreshPollHandler.postDelayed(() -> refreshPoll(tries + 1), 300);
    }

    private void stopRefresh() {
        refreshing = false;
        if (refreshSpin != null) { refreshSpin.cancel(); refreshSpin = null; }
        if (ivRefreshIcon != null) ivRefreshIcon.setRotation(0f);
    }

    /** 刷新中反馈：图标匀速自转（替代旧"刷新中"文字），stopRefresh 时停止并归位 */
    private android.animation.ObjectAnimator refreshSpin;
    private void startRefreshSpin() {
        if (ivRefreshIcon == null || refreshSpin != null) return;
        refreshSpin = android.animation.ObjectAnimator.ofFloat(ivRefreshIcon, "rotation", 0f, 360f);
        refreshSpin.setDuration(900);
        refreshSpin.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        refreshSpin.setInterpolator(new android.view.animation.LinearInterpolator());
        refreshSpin.start();
    }

    /** 进入媒体库浏览页（同层重复点击不重复压栈） */
    private void navigateBrowse(String guid, String title, boolean inLibrary) {
        int type = inLibrary ? NAV_BROWSE_LIB : NAV_BROWSE_MOVIE;
        NavFrame top = navStack.peek();
        if (top != null && top.type == type && guid != null && guid.equals(top.guid)) return;
        NavFrame f = new NavFrame(type);
        f.guid = guid; f.title = title;
        navStack.push(f);
        if (inLibrary) browseItemsInContainer(guid, title, libraryContainer, tvLibraryLoading, f);
        else browseItemsInContainer(guid, title, moviesContainer, tvMoviesLoading, f);
    }


    // ==================== 影视概览 ====================


    private void loadOverview() {
        Log.d("Overview", "loadOverview start  t=" + (System.currentTimeMillis() - t0) + "ms");
        overviewBuilt = false;
        loadingPreviews = false;
        tvMoviesLoading.setVisibility(View.VISIBLE);

        final int[] retryCount = {1};
        apiManager.getApi().getMediaDbList().enqueue(new Callback<ApiResponse<List<MediaDbItem>>>() {
            @Override
            public void onResponse(Call<ApiResponse<List<MediaDbItem>>> call,
                                   Response<ApiResponse<List<MediaDbItem>>> response) {
                String bodyStr = response.body() != null ? "code=" + response.body().code + " msg=" + response.body().msg + " data=" + (response.body().data != null ? response.body().data.size() + "条" : "null") : "nullBody";
                Log.d("Overview", "getMediaDbList resp code=" + response.code() + " " + bodyStr + " t=" + (System.currentTimeMillis() - t0) + "ms");
                if (response.body() != null && response.body().code != 0) {
                    try { Log.w("Overview", "错误响应: " + new com.google.gson.Gson().toJson(response.body())); } catch (Exception ignored) {}
                }
                // Auth Failed 时重试一次
                if (response.body() != null && response.body().code == -2 && retryCount[0] > 0) {
                    retryCount[0]--;
                    Log.d("Overview", "Auth Failed，重试中...");
                    call.clone().enqueue(this);
                    return;
                }
                if (response.isSuccessful() && response.body() != null && response.body().code == 0
                        && response.body().data != null && !response.body().data.isEmpty()) {
                    mediaLibraries.clear();
                    for (MediaDbItem lib : response.body().data) {
                        if (!lib.refreshDisabled) mediaLibraries.add(lib);
                    }
                    Log.d("Overview", "loaded " + mediaLibraries.size() + " libraries");
                    showOverview();
                    loadAllPreviews();
                    loadContinueWatching();
                    loadLiveChannels();
                } else {
                    tvMoviesLoading.setVisibility(View.GONE);
                    // 概览是首页主体，失败后不能只把 loading 藏掉留一片空白
                    showOverviewLoadFailure("媒体库加载失败", "请检查 NAS 连接后重试");
                }
            }
            @Override
            public void onFailure(Call<ApiResponse<List<MediaDbItem>>> call, Throwable t) {
                tvMoviesLoading.setVisibility(View.GONE);
                Log.e("Overview", "getMediaDbList onFailure: " + t.getMessage() + " t=" + (System.currentTimeMillis() - t0) + "ms");
                showOverviewLoadFailure("媒体库加载失败", "请检查 NAS 连接后重试");
            }
        });
    }

    /** 概览取数失败的用户出口：空态文案 + Toast，避免首页停在无解释的空白上 */
    private void showOverviewLoadFailure(String title, String sub) {
        moviesContainer.removeAllViews();
        moviesContainer.addView(makeEmptyState(title, sub));
        Toast.makeText(this, title, Toast.LENGTH_SHORT).show();
    }

    /**
     * 库规模统计条：mediadb/sum 一次调用取全局计数（实测形如
     * {total, movie, tv, video, live, favorite, <库 guid>: n}）。
     * 纯装饰信息，失败即整条移除，不弹 Toast——首页主体已由库列表承载。
     */
    private void loadLibraryStats() {
        apiManager.getApi().getMediaDbSum().enqueue(new Callback<ApiResponse<java.util.Map<String, Integer>>>() {
            @Override
            public void onResponse(Call<ApiResponse<java.util.Map<String, Integer>>> call,
                                   Response<ApiResponse<java.util.Map<String, Integer>>> response) {
                LinearLayout bar = findStatBar();
                if (bar == null) return;   // 用户已离开概览，或占位条已被 removeAllViews 清掉
                if (bar.getChildCount() > 0) return;   // 已填充过，重复回调不叠加
                java.util.Map<String, Integer> sum = response.body() != null ? response.body().data : null;
                if (response.body() == null || response.body().code != 0 || sum == null) {
                    removeStatBar(bar);
                    return;
                }
                Integer total = sum.get("total");
                if (total == null || total <= 0) { removeStatBar(bar); return; }
                StringBuilder sb = new StringBuilder();
                sb.append("共 ").append(total).append(" 项");
                appendStat(sb, sum, "movie", "电影");
                appendStat(sb, sum, "tv", "剧集");
                appendStat(sb, sum, "video", "视频");
                TextView tv = new TextView(HomeActivity.this);
                tv.setText(sb.toString());
                tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
                tv.setTextColor(c(R.color.text_hint));
                tv.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                bar.addView(tv);
            }

            @Override
            public void onFailure(Call<ApiResponse<java.util.Map<String, Integer>>> call, Throwable t) {
                Log.w("Overview", "库统计加载失败: " + t.getMessage());
                LinearLayout bar = findStatBar();
                if (bar != null) removeStatBar(bar);
            }
        });
    }

    private void appendStat(StringBuilder sb, java.util.Map<String, Integer> sum, String key, String label) {
        Integer n = sum.get(key);
        if (n == null || n <= 0) return;
        if (sb.length() > 0) sb.append("  ·  ");
        sb.append(label).append(" ").append(n);
    }

    private LinearLayout findStatBar() {
        for (int i = 0; i < moviesContainer.getChildCount(); i++) {
            View v = moviesContainer.getChildAt(i);
            if (v instanceof LinearLayout && "library_stats".equals(v.getTag())) return (LinearLayout) v;
        }
        return null;
    }

    private void removeStatBar(LinearLayout bar) {
        if (bar.getParent() == moviesContainer) moviesContainer.removeView(bar);
    }

    /** 构建概览 */

    private void showOverview() {
        tvMoviesLoading.setVisibility(View.GONE);
        moviesContainer.removeAllViews();
        overviewBuilt = true;
        focusRestorePending = lastFocusedTag != null;

        // 首页顶部 FeaturedCarousel（占位，稍后由 loadContinueWatching 填充）
        FrameLayout carouselBox = new FrameLayout(this);
        // 高度按屏高比例（35%），替代固定 dp：电视/模拟器密度不同也能铺满首屏
        int carouselH = (int) (getResources().getDisplayMetrics().heightPixels * 0.45f);
        carouselBox.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, carouselH));
        carouselBox.setTag("featured_carousel");
        carouselBox.setBackgroundResource(R.drawable.bg_card);
        moviesContainer.addView(carouselBox);

        // 库规模统计条（占位，mediadb/sum 到位后回填；接口失败则整条不渲染）
        // showOverview 有多条触发路径（loadOverview 回调 / renderFrame 重建），故先复用已有条，避免重复插入
        LinearLayout statBar = findStatBar();
        if (statBar == null) {
            statBar = new LinearLayout(this);
            statBar.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            statBar.setOrientation(LinearLayout.HORIZONTAL);
            statBar.setGravity(Gravity.CENTER_VERTICAL);
            statBar.setTag("library_stats");
            statBar.setPadding(dp(6), dp(12), dp(6), 0);
            moviesContainer.addView(statBar);
            loadLibraryStats();
        }

        // 继续观看（占位，稍后由 loadContinueWatching 填充）
        LinearLayout continueWatchingBox = new LinearLayout(this);
        continueWatchingBox.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        continueWatchingBox.setOrientation(LinearLayout.VERTICAL);
        continueWatchingBox.setTag("continue_watching");
        allowFocusOverflow(continueWatchingBox);
        moviesContainer.addView(continueWatchingBox);

        // 各媒体库：标题 + 预览容器
        for (MediaDbItem lib : mediaLibraries) {
            LinearLayout headerRow = makeLibHeader(lib.guid, lib.title, 0);
            moviesContainer.addView(headerRow);
            // 预览卡片容器（暂空，loadAllPreviews 后填充）
            LinearLayout previewBox = new LinearLayout(this);
            previewBox.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            previewBox.setOrientation(LinearLayout.VERTICAL);
            previewBox.setPadding(6, 0, 6, 0);
            allowFocusOverflow(previewBox);   // padding 非零 + 默认 clipToPadding=true 会切掉概览卡左溢绿环
            previewBox.setTag("preview_" + lib.guid);
            LinearLayout skRow = new LinearLayout(this);
            skRow.setOrientation(LinearLayout.HORIZONTAL);
            skRow.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            for (int k = 0; k < 6; k++) {
                skRow.addView(makeSkeletonCard());
                if (k < 5) {
                    View sp = new View(this);
                    sp.setLayoutParams(new LinearLayout.LayoutParams(dp(10), 1));
                    skRow.addView(sp);
                }
            }
            previewBox.addView(skRow);
            moviesContainer.addView(previewBox);
            moviesContainer.addView(makeSpacer(16));
        }

        // 继续观看卡片 ↓ 第一个查看全部（在 loadContinueWatching 中设置焦点）

        if (moviesContainer.getChildCount() == 0) {
            moviesContainer.addView(makeEmptyState("暂无影视内容", "NAS 媒体库尚未同步或无权限"));
        }
    }

    /** 加载各媒体库预览 */

    private void loadAllPreviews() {
        if (loadingPreviews) return;
        loadingPreviews = true;
        for (final MediaDbItem lib : mediaLibraries) {
            final String guid = lib.guid;
            apiManager.getApi().getItemList(ItemListRequest.browseLibrary(guid))
                .enqueue(new Callback<ApiResponse<ItemListResponse>>() {
                @Override
                public void onResponse(Call<ApiResponse<ItemListResponse>> call,
                                       Response<ApiResponse<ItemListResponse>> response) {
                    if (!response.isSuccessful() || response.body() == null || response.body().code != 0
                            || response.body().data == null || response.body().data.list == null
                            || response.body().data.list.isEmpty()) return;
                    // 取前6个填到预览容器
                    List<PlayListItem> items = response.body().data.list;
                    if (items.size() > 20) items = items.subList(0, 20);
                    fillPreview(guid, items);
                }
                @Override
                public void onFailure(Call<ApiResponse<ItemListResponse>> call, Throwable t) {
                    // 预览卡是概览的补充内容，单个库失败不该打断整页；记录即可
                    Log.w("Overview", "预览加载失败 lib=" + guid + ": " + t.getMessage());
                }
            });
        }
    }

    /** 填充预览卡片（先清空再填充，防止重复） */

    private void fillPreview(String libGuid, List<PlayListItem> items) {
        for (int i = 0; i < moviesContainer.getChildCount(); i++) {
            View v = moviesContainer.getChildAt(i);
            if (v instanceof LinearLayout && ("preview_" + libGuid).equals(v.getTag())) {
                LinearLayout box = (LinearLayout) v;
                box.removeAllViews();
                populateGrid(box, items);
                restoreFocusIfNeeded();
                break;
            }
        }
    }

    /** 构建媒体库标题行（整行可聚焦，点击 = 查看全部） */

    private LinearLayout makeLibHeader(String libGuid, String libTitle, int count) {
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setPadding(6, 24, 6, 18);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setMinimumHeight(68);
        headerRow.setId(View.generateViewId());

        TextView header = new TextView(this);
        header.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        header.setText(libTitle);
        header.setTextColor(c(R.color.text_primary));
        header.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_title_large));
        header.setTypeface(medium());
        headerRow.addView(header);

        Button viewAll = new Button(this);
        viewAll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, 68));
        viewAll.setBackgroundResource(R.drawable.bg_input);
        viewAll.setText("查看全部 ›");
        viewAll.setTextColor(c(R.color.text_secondary));
        viewAll.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        viewAll.setFocusable(true);
        viewAll.setId(View.generateViewId());
        viewAll.setTag("viewAll:" + libGuid);   // 纵向焦点重连按 tag 识别本区标题按钮
        viewAll.setPadding(24, 0, 24, 0);
        viewAll.setOnClickListener(v -> navigateBrowse(libGuid, libTitle, false));
        bindFocusTextAndBg(viewAll, c(R.color.text_accent), c(R.color.text_secondary),
                c(R.color.bg_chip_focus), c(R.color.transparent));
        headerRow.setOnClickListener(v -> navigateBrowse(libGuid, libTitle, false));
        headerRow.setFocusable(true);
        headerRow.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) viewAll.requestFocus();
        });
        headerRow.addView(viewAll);
        return headerRow;
    }


    private String makePosterUrl(String path) {
        return makePosterUrl(path, 400);
    }

    /** 清晰度是“目标显示宽度”的函数（第一性）：卡位取 400，hero 全幅取 1920，不能一个尺寸喂所有槽位 */
    private String makePosterUrl(String path, int widthPx) {
        if (path == null || path.isEmpty()) {
            Log.d("PosterUrl", "path is null/empty");
            return null;
        }
        String p = path.startsWith("/") ? path : "/" + path;
        String fullUrl = baseUrl + "/v/api/v1/sys/img" + p + "?w=" + widthPx;
        Log.d("PosterUrl", "poster=" + path + " -> " + fullUrl);
        return fullUrl;
    }


    // ==================== 继续观看 ====================


    private void addContinueWatchingApi(LinearLayout cont, List<PlayListItem> items) {
        if (items == null || items.isEmpty()) {
            cont.setVisibility(View.GONE);
            return;
        }
        cont.removeAllViews();
        cont.setVisibility(View.VISIBLE);

        TextView h = new TextView(this);
        h.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        h.setPadding(6, 8, 6, 4);
        h.setText("继续观看");
        h.setTextColor(c(R.color.text_accent));
        h.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        h.setTypeface(medium());
        cont.addView(h);

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        hsv.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        // 左右各留 focus_bleed：首卡聚焦放大后左缘溢出 row 内容区被裁，负 margin 抵消保持视觉对齐
        // 240dp 卡宽放大 1.04 单侧溢出约 5dp，取 6dp 留余量
        int bleed = (int) (6 * getResources().getDisplayMetrics().density);
        row.setPadding(bleed, dp(4), bleed, dp(4));

        for (PlayListItem item : items) {
            View card = makeContinueCard(item);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    dp(240), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(row.getChildCount() == 0 ? -bleed : dp(12), 0, dp(12), 0);
            card.setLayoutParams(lp);
            row.addView(card);
        }

        allowFocusOverflow(hsv, row);
        hsv.addView(row);
        cont.addView(hsv);
        // 继续观看是第一优先位：默认 hero 镜像其首条（之后随卡片焦点走）
        mirrorHero(items.get(0));
        restoreFocusIfNeeded();
        moviesContainer.post(this::relinkVerticalFocus);   // 行间纵向锚点重算（异步填充后统一重连）

        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                loadImagesLazily(hsv, 0);
            }
        });

        cont.addView(makeSpacer(6));
    }

    private String formatContinueTitle(PlayListItem item) {
        if (item.tvTitle != null && !item.tvTitle.isEmpty()) {
            StringBuilder sb = new StringBuilder(item.tvTitle);
            if (item.seasonNumber > 0) sb.append(" 第").append(item.seasonNumber).append("季");
            if (item.episodeNumber > 0) sb.append(item.episodeNumber).append("集");
            return sb.toString();
        }
        return item.title != null ? item.title : "";
    }

    private View makeContinueCard(PlayListItem item) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_media_card);
        focusScale(card);
        card.setPadding(6, 6, 6, 6);
        card.setFocusable(true);
        final String focusTag = "card_" + item.guid;
        focusViews.put(focusTag, card);
        card.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) { lastFocusedTag = focusTag; mirrorHero(item); }   // 焦点镜像：选谁，hero 就是谁
        });

        // 横版卡 + blur pad：背景降采样模糊铺满，前景竖版海报 FIT_CENTER 原比例完整显示
        FrameLayout posterWrap = new FrameLayout(this);
        posterWrap.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(135)));
        ((LinearLayout.LayoutParams) posterWrap.getLayoutParams()).setMargins(dp(3), dp(3), dp(3), 0);
        RoundedImageView posterBg = new RoundedImageView(this);
        posterBg.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        posterBg.setCornerRadius(dimenDp(R.dimen.tv_card_radius));
        posterBg.setBackgroundColor(c(R.color.bg_input));
        posterWrap.addView(posterBg);
        RoundedImageView posterFg = new RoundedImageView(this);
        posterFg.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        posterFg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        posterFg.setCornerRadius(dimenDp(R.dimen.tv_card_radius));
        posterWrap.addView(posterFg);
        String imgUrl = makePosterUrl(item.getPosterPath());
        if (imgUrl != null) {
            posterBg.setTag(imgUrl + "#blur");
            posterFg.setTag(imgUrl);
        }
        card.addView(posterWrap);

        // 进度条
        LinearLayout pBar = new LinearLayout(this);
        pBar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 5));
        pBar.setOrientation(LinearLayout.HORIZONTAL);
        pBar.setWeightSum(100);
        int pct = item.duration > 0 ? Math.max(0, Math.min(100, (int)(item.ts * 100 / item.duration))) : 0;
        Log.d("Overview", "进度条: ts=" + item.ts + " dur=" + item.duration + " pct=" + pct + " " + formatContinueTitle(item));
        if (pct > 0) {
            View f = new View(HomeActivity.this);
            f.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, pct));
            f.setBackgroundColor(c(R.color.colorAccent));
            pBar.addView(f);
        }
        if (pct < 100) {
            View r = new View(HomeActivity.this);
            r.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 100 - pct));
            r.setBackgroundColor(c(R.color.bg_button_normal));
            pBar.addView(r);
        }
        card.addView(pBar);

        TextView title = new TextView(this);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36)));
        title.setSingleLine(true);
        title.setHorizontallyScrolling(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        title.setMarqueeRepeatLimit(-1);
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        title.setTextColor(c(R.color.text_primary));
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(4, 0, 4, 0);
        title.setText(formatContinueTitle(item));
        title.setFocusable(false);
        card.addView(title);

        // 跑马灯：强制选中，始终滚动
        title.post(() -> title.setSelected(true));

        // 点击直接播放
        final PlayListItem fi = item;
        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchPlayer(fi.guid, fi.title, fi.tvTitle != null ? fi.tvTitle : "",
                        fi.episodeNumber, fi.poster, fi.getCategoryLabel(),
                        fi.ts, fi.duration, fi.parentGuid, fi.type);
            }
        });
        attachLongPressMenu(card, () -> showItemActionMenu(fi));   // 长按=操作菜单（与浏览卡一致）

        return card;
    }

    /** 首页顶部 FeaturedCarousel：左右键切换，Enter 播放 */
    /** 构建 hero 骨架；图/标题/播放目标恒由 mirrorHero 焦点镜像驱动（tvOS TopShelf 契约） */
    private void buildCarousel(java.util.List<PlayListItem> items) {
        View box = null;
        for (int i = 0; i < moviesContainer.getChildCount(); i++) {
            View v = moviesContainer.getChildAt(i);
            if ("featured_carousel".equals(v.getTag())) { box = v; break; }
        }
        if (!(box instanceof FrameLayout) || items == null || items.isEmpty()) return;
        final FrameLayout root = (FrameLayout) box;
        root.removeAllViews();

        carouselBg = new ImageView(this);
        carouselBg.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        carouselBg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        carouselBg.setBackgroundColor(c(R.color.bg_card));
        root.addView(carouselBg);

        View scrim = new View(this);
        scrim.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scrim.setBackgroundResource(R.drawable.scrim_bottom);   // 宪法唯一底部 scrim（原 77/88 两配方归一为 88）
        root.addView(scrim);

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setGravity(Gravity.BOTTOM | Gravity.START);
        bottom.setPadding(dp(24), 0, dp(24), dp(22));
        bottom.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.BOTTOM));

        carouselTitle = new TextView(this);
        carouselTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_display_small));
        carouselTitle.setTextColor(c(R.color.text_white));
        carouselTitle.setTypeface(Typeface.DEFAULT_BOLD);
        carouselTitle.setMaxLines(1);
        carouselTitle.setEllipsize(TextUtils.TruncateAt.END);
        carouselTitle.setShadowLayer(6, 0, 2, c(R.color.text_shadow));
        bottom.addView(carouselTitle);

        carouselMeta = new TextView(this);
        carouselMeta.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        carouselMeta.setTextColor(c(R.color.text_on_scrim));
        carouselMeta.setPadding(0, dp(4), 0, 0);
        bottom.addView(carouselMeta);

        root.addView(bottom);

        // 默认镜像第一个精选条目；“继续观看”加载完成后会被其首条覆盖（继续观看是第一优先位）
        mirrorHero(items.get(0));
    }

    /** hero 焦点镜像：聚焦哪张 shelf 卡，上方大图/标题/播放目标就变成谁 */
    private void mirrorHero(PlayListItem item) {
        if (item == null || carouselBg == null || !carouselBg.isAttachedToWindow()) return;
        carouselTitle.setText(formatContinueTitle(item));
        String vote = voteLabel(item);
        StringBuilder meta = new StringBuilder();
        if (vote != null) meta.append("★ ").append(vote);
        String cat = categoryZh(item.getCategoryLabel());
        if (!cat.isEmpty() && !"未分类".equals(cat)) { if (meta.length() > 0) meta.append("　"); meta.append(cat); }
        if (item.duration > 0) { if (meta.length() > 0) meta.append("  ·  "); meta.append(formatDuration(item.duration)); }
        carouselMeta.setText(meta.toString());
        String url = makePosterUrl(item.getPosterPath(), 1920);   // 全幅槽位按显示宽度取图
        if (url != null) {
            carouselBg.setTag(url);
            SimpleImageLoader.load(url, carouselBg, apiManager.getClient());
        }
    }

    /** 继续观看按文件夹去重：同 parent_guid 只保留最新进度 */
    private List<PlayListItem> dedupeContinueByFolder(List<PlayListItem> src) {
        java.util.LinkedHashMap<String, PlayListItem> best = new java.util.LinkedHashMap<>();
        for (PlayListItem it : src) {
            String key = it.parentGuid != null && !it.parentGuid.isEmpty() ? it.parentGuid : it.guid;
            PlayListItem cur = best.get(key);
            if (cur == null || it.ts > cur.ts) best.put(key, it);
        }
        return new ArrayList<>(best.values());
    }

    private void loadContinueWatching() {
        apiManager.getApi().getPlayList().enqueue(new Callback<ApiResponse<List<PlayListItem>>>() {
            @Override
            public void onResponse(Call<ApiResponse<List<PlayListItem>>> call,
                                   Response<ApiResponse<List<PlayListItem>>> response) {
                if (!response.isSuccessful() || response.body() == null || response.body().code != 0
                        || response.body().data == null || response.body().data.isEmpty()) return;
                List<PlayListItem> cwData = dedupeContinueByFolder(response.body().data);
                // 找到继续观看占位容器
                for (int i = 0; i < moviesContainer.getChildCount(); i++) {
                    View v = moviesContainer.getChildAt(i);
                    if (v instanceof LinearLayout && "continue_watching".equals(v.getTag())) {
                        addContinueWatchingApi((LinearLayout) v, cwData);
                        buildCarousel(cwData);
                        break;
                    }
                }
            }
            @Override
            public void onFailure(Call<ApiResponse<List<PlayListItem>>> call, Throwable t) {
                // 继续观看是补充区块，失败不打断概览主流程
                Log.w("Overview", "继续观看加载失败: " + t.getMessage());
            }
        });
    }


    // ==================== 横向滚动卡片 ====================


    /** 运动令牌：全 app 仅此一套（FAST 150 / BASE 220 / SLOW 320 预留） */
    private static final int MOTION_FAST = 150, MOTION_BASE = 220, MOTION_SLOW = 320;
    private static final android.view.animation.Interpolator MOTION_EASE =
            new android.view.animation.DecelerateInterpolator();

    private void populateGrid(LinearLayout cont, List<PlayListItem> items) {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        hsv.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        // 同继续观看行：左右留 bleed + 首卡负 margin 抵消，防聚焦放大左缘被裁
        int bleed = (int) (6 * getResources().getDisplayMetrics().density);
        row.setPadding(bleed, dp(4), bleed, dp(4));

        for (int i = 0; i < items.size(); i++) {
            View card = makeItemCard(items.get(i));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(110), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(i == 0 ? -bleed : dp(12), 0, dp(12), 0);
            card.setLayoutParams(lp);
            row.addView(card);
            // stagger 揭示：仅首次填充运行（populateGrid 只在构建时调用，滚动复用直出）
            final View c = card;
            c.setAlpha(0f);
            c.setTranslationY(dp(8));
            c.animate().alpha(1f).translationY(0f)
                    .setStartDelay(Math.min(i, 8) * 24L)
                    .setDuration(MOTION_FAST).setInterpolator(MOTION_EASE).start();
        }

        allowFocusOverflow(hsv, row);
        hsv.addView(row);
        cont.addView(hsv);
        restoreFocusIfNeeded();
        moviesContainer.post(this::relinkVerticalFocus);   // 新区块填充后重算行间纵向锚点

        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                loadImagesLazily(hsv, 0);
            }
        });
    }

    /** 竖版卡片（2:3 比例适配海报图，图片为主，文字一条） */
    private View makeItemCard(PlayListItem item) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_media_card);
        focusScale(card);
        card.setPadding(6, 6, 6, 6);
        card.setFocusable(true);
        card.setOnFocusChangeListener((v, hasFocus) -> { if (hasFocus) mirrorHero(item); });   // 概览 shelf 卡：焦点镜像驱动 hero

        // 海报 — 等页面显示完后统一逐张加载；外层 FrameLayout 用于叠评分角标
        FrameLayout posterWrap = new FrameLayout(this);
        posterWrap.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(147)));
        ((LinearLayout.LayoutParams) posterWrap.getLayoutParams()).setMargins(dp(3), dp(3), dp(3), 0);
        RoundedImageView iv = new RoundedImageView(this);
        iv.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundResource(R.drawable.bg_poster_placeholder);
        iv.setCornerRadius(dimenDp(R.dimen.tv_card_radius));
        String imgUrl = makePosterUrl(item.getPosterPath());
        if (imgUrl != null) { iv.setTag(imgUrl); }
        // 文件夹无海报：中心放文件夹字形，避免空卡
        boolean folderNoPoster = imgUrl == null
                && ("Directory".equals(item.type) || "Folder".equals(item.type));
        if (folderNoPoster) {
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setImageResource(R.drawable.ic_folder_glyph);
            iv.setPadding(dp(40), dp(40), dp(40), dp(40));
        }
        posterWrap.addView(iv);
        // 占位 shimmer：高光带慢扫，showImage 到位后整体移除；
        // 缓存已命中则直接出图、不铺 shimmer——寄存恢复/重建时消除"闪一下"的刷新感
        boolean cacheHit = imgUrl != null && SimpleImageLoader.getCached(imgUrl) != null;
        if (cacheHit) iv.setImageBitmap(SimpleImageLoader.getCached(imgUrl));
        if (!folderNoPoster && !cacheHit) {
        View shimmer = new View(this);
        shimmer.setTag("shimmer");
        shimmer.setBackgroundResource(R.drawable.bg_shimmer);
        posterWrap.addView(shimmer, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        android.view.animation.TranslateAnimation ta = new android.view.animation.TranslateAnimation(
                android.view.animation.Animation.RELATIVE_TO_SELF, -1.5f,
                android.view.animation.Animation.RELATIVE_TO_SELF, 1.5f);
        ta.setDuration(1400);
        ta.setRepeatCount(android.view.animation.Animation.INFINITE);
        shimmer.startAnimation(ta);
        }
        // 按压反馈：触摸收缩、抬起还原
        card.setOnTouchListener((v, ev) -> {
            int a = ev.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN) {
                v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(MOTION_FAST).setInterpolator(MOTION_EASE).start();
            } else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).setDuration(MOTION_FAST).setInterpolator(MOTION_EASE).start();
            }
            return false;
        });

        String vote = item.voteAverage;
        if (vote != null && !vote.isEmpty() && !"0".equals(vote) && !"0.0".equals(vote)) {
            TextView badge = new TextView(this);
            try {
                float score = Float.parseFloat(vote);
                badge.setText(score > 0 && score <= 10 ? String.format("%.1f", score) : vote);
            } catch (NumberFormatException ignored) {
                badge.setText(vote);
            }
            badge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
            badge.setTextColor(c(R.color.text_white));
            badge.setBackgroundResource(R.drawable.bg_rating_badge);
            badge.setPadding(dp(8), dp(2), dp(8), dp(2));
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.END);
            blp.setMargins(0, 0, dp(6), dp(6));
            badge.setLayoutParams(blp);
            posterWrap.addView(badge);
        }
        card.addView(posterWrap);

        // 底部文字条：类型 + 标题
        LinearLayout textBar = new LinearLayout(this);
        textBar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        textBar.setMinimumHeight(dp(52));
        textBar.setOrientation(LinearLayout.VERTICAL);
        textBar.setGravity(Gravity.CENTER_VERTICAL);
        textBar.setPadding(0, 4, 0, 4);

        TextView tag = new TextView(this);
        tag.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        tag.setTextColor(c(R.color.text_hint));
        String t = item.type;
        if ("TV".equals(t)) t = "剧集";
        else if ("Movie".equals(t)) t = "电影";
        else if ("Directory".equals(t)) t = "文件夹";
        else if ("Video".equals(t)) t = "视频";
        tag.setText(t);
        textBar.addView(tag);

        final TextView title = new TextView(this);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        title.setMarqueeRepeatLimit(-1);
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        title.setTextColor(c(R.color.text_primary));
        title.setText(item.title != null ? item.title : "未知");
        textBar.addView(title);

        card.addView(textBar);

        card.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                title.setSelected(hasFocus);
                if (hasFocus) lastFocusedTag = "card_" + item.guid;
            }
        });
        focusViews.put("card_" + item.guid, card);

        card.setTag(item);
        card.setOnClickListener(v -> onItemClick((PlayListItem) card.getTag()));
        attachLongPressMenu(card, () -> showItemActionMenu((PlayListItem) card.getTag()));
        return card;
    }

    /** 长按 OK（≥600ms，只记首次 DOWN 防 auto-repeat 刷新）或 MENU 键触发；消费 UP 防误触点击 */
    private void attachLongPressMenu(View card, final Runnable action) {
        final Handler handler = new Handler(Looper.getMainLooper());
        final long[] downAt = {0};
        final boolean[] fired = {false};
        final Runnable fire = () -> { fired[0] = true; action.run(); };
        card.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_MENU
                    && event.getAction() == KeyEvent.ACTION_DOWN) {
                action.run();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    downAt[0] = event.getEventTime();
                    fired[0] = false;
                    handler.postDelayed(fire, 600);   // 按住满 600ms 立即弹菜单，不等松开
                } else if (event.getAction() == KeyEvent.ACTION_UP) {
                    handler.removeCallbacks(fire);
                    if (fired[0]) return true;   // 已弹菜单，松开不再触发点击
                }
            }
            return false;
        });
    }

    /** 条目操作菜单（长按触发）：播放快捷置顶、破坏性项置底（遥控器防误触）；
     *  非破坏项直发；移除/删除/编辑走确认弹窗；契约逐条实测 */
    private void showItemActionMenu(PlayListItem item) {
        if (item == null || item.guid == null) return;
        final boolean w = item.watched == 1, f = item.isFavorite == 1;
        final List<String> names = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        if (item.isPlayable()) {
            names.add("播放");
            actions.add(() -> launchPlayer(item.guid, item.title,
                    item.tvTitle != null ? item.tvTitle : "", item.episodeNumber,
                    item.poster, item.getCategoryLabel(), item.ts, item.duration,
                    item.parentGuid, item.type));
        }
        names.add(w ? "标记未看" : "标记已看");
        actions.add(() -> itemAction(w, f, 0, item));
        names.add(f ? "取消收藏" : "收藏");
        actions.add(() -> itemAction(w, f, 1, item));
        if (item.isFolder()) {
            names.add(w ? "全部标记未看" : "全部标记已看");
            actions.add(() -> bulkWatch(item, !w));
        }
        names.add("文件信息");
        actions.add(() -> showFileInfoDialog(item));
        names.add("编辑元数据…");
        actions.add(() -> showEditDialog(item));
        names.add("从媒体库移除…");
        actions.add(() -> showRemoveDialog(item));
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(item.getDisplayTitle())
                .setItems(names.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    /** 库卡长按菜单：重扫此库（加盘后立即可见） */
    private void showLibActionMenu(final MediaDbItem lib) {
        if (lib == null || lib.guid == null) return;
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(lib.title)
                .setItems(new String[]{"重新扫描此库"}, (d, w) ->
                        apiManager.getApi().scanLibrary(lib.guid).enqueue(new Callback<ApiResponse<Object>>() {
                    @Override public void onResponse(Call<ApiResponse<Object>> call, Response<ApiResponse<Object>> response) {
                        boolean ok = response.isSuccessful() && response.body() != null && response.body().code == 0;
                        Toast.makeText(HomeActivity.this, ok ? "扫描任务已启动" : "扫描失败", Toast.LENGTH_SHORT).show();
                    }
                    @Override public void onFailure(Call<ApiResponse<Object>> call, Throwable t) {
                        Toast.makeText(HomeActivity.this, "扫描失败", Toast.LENGTH_SHORT).show();
                    }
                })).show();
    }

    /** 批量标记：文件夹→parent_guid 直接子项中可播放者；剧集→episode/list；逐个发 watched 端点 */
    private void bulkWatch(final PlayListItem item, final boolean mark) {
        fetchBulkTargets(item, rows -> {
            final List<String> guids = new ArrayList<>();
            for (PlayListItem x : rows) if (x.guid != null) guids.add(x.guid);
            if (guids.isEmpty()) {
                Toast.makeText(this, "未找到可播放子项", Toast.LENGTH_SHORT).show();
                return;
            }
            final int[] done = {0};
            for (final String g : guids) {
                Object body = java.util.Collections.singletonMap("item_guid", g);
                Call<ApiResponse<Object>> call = mark ? apiManager.getApi().setWatched(body) : apiManager.getApi().setUnwatched(body);
                call.enqueue(new Callback<ApiResponse<Object>>() {
                    @Override public void onResponse(Call<ApiResponse<Object>> call, Response<ApiResponse<Object>> response) {
                        if (++done[0] == guids.size()) {
                            Toast.makeText(HomeActivity.this, (mark ? "已标记已看 " : "已标记未看 ") + guids.size() + " 项", Toast.LENGTH_SHORT).show();
                            reFetchAfterMutation();
                        }
                    }
                    @Override public void onFailure(Call<ApiResponse<Object>> call, Throwable t) {
                        if (++done[0] == guids.size()) Toast.makeText(HomeActivity.this, "部分条目失败", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private interface ListReady { void on(List<PlayListItem> rows); }

    private void fetchBulkTargets(PlayListItem item, final ListReady ready) {
        if ("TV".equals(item.type)) {
            apiManager.getApi().getEpisodeList(item.guid).enqueue(new Callback<ApiResponse<List<PlayListItem>>>() {
                @Override public void onResponse(Call<ApiResponse<List<PlayListItem>>> call, Response<ApiResponse<List<PlayListItem>>> response) {
                    ready.on(response.isSuccessful() && response.body() != null && response.body().data != null
                            ? response.body().data : new ArrayList<PlayListItem>());
                }
                @Override public void onFailure(Call<ApiResponse<List<PlayListItem>>> call, Throwable t) {
                    ready.on(new ArrayList<PlayListItem>());
                }
            });
        } else {
            Map<String, Object> req = new HashMap<>();
            req.put("parent_guid", item.guid);
            req.put("page_size", 10000);
            apiManager.getApi().getItemListRaw(req).enqueue(new Callback<ApiResponse<ItemListResponse>>() {
                @Override public void onResponse(Call<ApiResponse<ItemListResponse>> call, Response<ApiResponse<ItemListResponse>> response) {
                    List<PlayListItem> playable = new ArrayList<>();
                    if (response.isSuccessful() && response.body() != null && response.body().code == 0
                            && response.body().data != null && response.body().data.list != null) {
                        for (PlayListItem x : response.body().data.list) if (x.isPlayable()) playable.add(x);
                    }
                    ready.on(playable);
                }
                @Override public void onFailure(Call<ApiResponse<ItemListResponse>> call, Throwable t) {
                    ready.on(new ArrayList<PlayListItem>());
                }
            });
        }
    }

    /** 移除确认：默认文件保留（重扫可恢复）；升级选项"同时删除文件"再二次确认。
     *  注意：appcompat 下 setMessage+setItems 同用时选项列表不渲染，说明文字改走 setView */
    private void showRemoveDialog(final PlayListItem item) {
        String pathLine = item.path != null && !item.path.isEmpty() ? "\n文件: " + item.path : "";
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("从媒体库移除")
                .setView(msgView("将「" + item.getDisplayTitle() + "」的媒体库记录移除。" + pathLine
                        + "\n\n默认文件保留在磁盘，重新扫描库可恢复。"))
                .setItems(new String[]{"确认移除（文件保留）", "同时删除文件（不可恢复）", "取消"}, (d, which) -> {
                    if (which == 0) deleteItemApi(item, false);
                    else if (which == 1) confirmHardDelete(item);
                })
                .show();
    }

    private void confirmHardDelete(final PlayListItem item) {
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("删除文件")
                .setView(msgView("将永久删除：\n" + (item.path != null && !item.path.isEmpty() ? item.path : item.getDisplayTitle())
                        + "\n\n此操作不可恢复。"))
                .setItems(new String[]{"确认删除", "取消"}, (d, w) -> {
                    if (w == 0) deleteItemApi(item, true);
                })
                .show();
    }

    /** 弹窗说明文字（自定义 view，与 setItems 同用时可渲染） */
    private TextView msgView(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(c(R.color.text_secondary));
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        tv.setPadding(dp(24), dp(12), dp(24), 0);
        return tv;
    }

    private void deleteItemApi(final PlayListItem item, final boolean deleteFile) {
        Map<String, Object> body = new HashMap<>();
        body.put("guid", item.guid);
        body.put("delete_file", deleteFile ? 1 : 0);
        body.put("media_guids", item.mediaGuid != null ? Arrays.asList(item.mediaGuid) : new ArrayList<String>());
        apiManager.getApi().deleteItem(item.guid, body).enqueue(new Callback<ApiResponse<Object>>() {
            @Override public void onResponse(Call<ApiResponse<Object>> call, Response<ApiResponse<Object>> response) {
                boolean ok = response.isSuccessful() && response.body() != null && response.body().code == 0;
                Toast.makeText(HomeActivity.this, ok ? (deleteFile ? "文件已删除" : "已移除，文件保留") : "操作失败",
                        Toast.LENGTH_SHORT).show();
                if (ok) reFetchAfterMutation();
            }
            @Override public void onFailure(Call<ApiResponse<Object>> call, Throwable t) {
                Toast.makeText(HomeActivity.this, "操作失败", Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** 变更刷新：按导航栈顶帧类型分派。
     *  不能拿 currentBrowseGuid 当当前页依据——它进详情/回首页都不清空，是残留值：
     *  首页长按删除会误刷进已脱离视图树的旧浏览容器，文件夹详情里的变更则完全刷不到。 */
    private void reFetchAfterMutation() {
        NavFrame top = navStack.peek();
        if (top != null) {
            if (top.type == NAV_DETAIL) {
                // 文件夹详情（网格子项菜单可达变更）：作废子项缓存强制重取，整页重建
                if (top.item != null
                        && ("Directory".equals(top.item.type) || "Folder".equals(top.item.type))) {
                    folderChildrenGuid = null;
                    renderFrame(top);
                }
                return;   // 其余详情帧菜单不可达变更，不刷新防误清页面
            }
            if (top.type == NAV_BROWSE_MOVIE || top.type == NAV_BROWSE_LIB) {
                reFetchLibraryItems();
                return;
            }
            if (top.type == NAV_OVERVIEW) {
                loadOverview();
                return;
            }
        }
        if (currentTab == 0) loadOverview();
        else if (currentTab == 1) loadMediaLibraries();
    }

    /** 文件信息弹窗：零 API 风险，字段来自 item/list 原始 JSON（path/时长等） */
    private void showFileInfoDialog(PlayListItem item) {
        StringBuilder sb = new StringBuilder();
        sb.append("类型: ").append(typeLabel(item.type)).append('\n');
        sb.append("状态: ").append(item.watched == 1 ? "已看" : "未看")
                .append(" · ").append(item.isFavorite == 1 ? "已收藏" : "未收藏").append('\n');
        if (item.duration > 0) sb.append("时长: ").append(clock(item.duration)).append('\n');
        if (item.voteAverage != null && !item.voteAverage.isEmpty() && !"0".equals(item.voteAverage)) {
            try {
                sb.append("评分: ").append(String.format("%.1f", Float.parseFloat(item.voteAverage))).append('\n');
            } catch (NumberFormatException ignored) {
                sb.append("评分: ").append(item.voteAverage).append('\n');
            }
        }
        if (item.path != null && !item.path.isEmpty()) sb.append("文件: ").append(item.path);
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(item.getDisplayTitle())
                .setMessage(sb.toString())
                .setPositiveButton("关闭", null)
                .show();
    }

    private String typeLabel(String t) {
        if ("TV".equals(t)) return "剧集";
        if ("Movie".equals(t)) return "电影";
        if ("Directory".equals(t) || "Folder".equals(t)) return "文件夹";
        if ("Video".equals(t)) return "视频";
        if ("Episode".equals(t)) return "单集";
        return t != null ? t : "未知";
    }

    private String clock(long sec) {
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, s) : String.format("%d:%02d", m, s);
    }

    /** 编辑元数据：getEditDetail 取当前值+locked 标记 → 表单 → saveEditDetail */
    private void showEditDialog(final PlayListItem item) {
        apiManager.getApi().getEditDetail(java.util.Collections.singletonMap("item_guid", item.guid))
                .enqueue(new Callback<ApiResponse<com.google.gson.JsonObject>>() {
            @Override public void onResponse(Call<ApiResponse<com.google.gson.JsonObject>> call, Response<ApiResponse<com.google.gson.JsonObject>> response) {
                if (!response.isSuccessful() || response.body() == null || response.body().code != 0 || response.body().data == null) {
                    Toast.makeText(HomeActivity.this, "读取元数据失败", Toast.LENGTH_SHORT).show();
                    return;
                }
                buildEditForm(item, response.body().data);
            }
            @Override public void onFailure(Call<ApiResponse<com.google.gson.JsonObject>> call, Throwable t) {
                Toast.makeText(HomeActivity.this, "读取元数据失败", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void buildEditForm(final PlayListItem item, com.google.gson.JsonObject d) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(12), dp(20), 0);
        final EditText etTitle = editRow(form, "标题", strOf(d, "title"), boolOf(d, "title_locked"));
        etTitle.setSingleLine(true);
        final EditText etOverview = editRow(form, "简介", strOf(d, "overview"), boolOf(d, "overview_locked"));
        etOverview.setMinLines(2);
        final EditText etRating = editRow(form, "评分", strOf(d, "rating"), boolOf(d, "rating_locked"));
        etRating.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);

        // 分级：契约带 content_rating_opts 时走下拉（TV 遥控器选比键盘输友好），否则不渲染
        final String[] contentRating = {strOf(d, "content_rating")};
        if (d.has("content_rating") && !boolOf(d, "content_rating_locked")) {
            formLabel(form, "分级");
            final TextView picker = new TextView(this);
            picker.setText((contentRating[0].isEmpty() ? "未设置" : contentRating[0]) + " ▾");
            picker.setBackgroundResource(R.drawable.bg_input);
            picker.setTextColor(c(R.color.text_primary));
            picker.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
            picker.setPadding(dp(12), dp(10), dp(12), dp(10));
            picker.setFocusable(true);
            picker.setOnClickListener(v -> {
                final String[] opts = strArray(d, "content_rating_opts");
                if (opts.length == 0) return;
                int cur = 0;
                for (int i = 0; i < opts.length; i++) if (opts[i].equals(contentRating[0])) { cur = i; break; }
                showOptionDialog("分级", opts, cur, idx -> {
                    contentRating[0] = opts[idx];
                    picker.setText(opts[idx] + " ▾");
                });
            });
            form.addView(picker, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // 日期字段按契约存在性渲染：剧集有首播/末播，电影有上映日期；locked 的不渲染
        final LinkedHashMap<String, EditText> dateFields = new LinkedHashMap<>();
        addDateRow(form, dateFields, d, "first_air_date", "首播日期");
        addDateRow(form, dateFields, d, "last_air_date", "末播日期");
        addDateRow(form, dateFields, d, "air_date", "上映日期");
        final EditText etTrim = editRow(form, "IMDb ID", strOf(d, "trim_id"), false);
        etTrim.setSingleLine(true);

        // 字段扩后表单必超屏高：ScrollView 兜底（TV DPAD 移动焦点自动带动滚动）
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(form, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("编辑元数据")
                .setView(scroll)
                .setPositiveButton("保存", (dlg, w) -> {
                    Map<String, Object> body = new HashMap<>();
                    body.put("item_guid", item.guid);
                    body.put("title", etTitle.getText().toString());
                    body.put("overview", etOverview.getText().toString());
                    try { body.put("rating", Double.parseDouble(etRating.getText().toString())); } catch (Exception ignored) {}
                    if (!contentRating[0].isEmpty()) body.put("content_rating", contentRating[0]);
                    for (Map.Entry<String, EditText> e : dateFields.entrySet()) {
                        String v = e.getValue().getText().toString().trim();
                        if (!v.isEmpty()) body.put(e.getKey(), v);
                    }
                    String trim = etTrim.getText().toString().trim();
                    if (!trim.isEmpty()) body.put("trim_id", trim);
                    apiManager.getApi().saveEditDetail(body).enqueue(new Callback<ApiResponse<Object>>() {
                        @Override public void onResponse(Call<ApiResponse<Object>> call, Response<ApiResponse<Object>> response) {
                            boolean ok = response.isSuccessful() && response.body() != null && response.body().code == 0;
                            Toast.makeText(HomeActivity.this, ok ? "已保存" : "保存失败", Toast.LENGTH_SHORT).show();
                            if (ok) reFetchAfterMutation();   // 保存后刷新列表，否则卡片标题滞留旧值
                        }
                        @Override public void onFailure(Call<ApiResponse<Object>> call, Throwable t) {
                            Toast.makeText(HomeActivity.this, "保存失败", Toast.LENGTH_SHORT).show();
                        }
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 日期行：契约有该键且非 null 且未锁定才渲染，值收集进 out 供保存组包。
     *  单行：EditText 默认多行，遥控器 ENTER 会把换行混进日期值 */
    private void addDateRow(LinearLayout form, LinkedHashMap<String, EditText> out,
                            com.google.gson.JsonObject d, String key, String label) {
        if (!d.has(key) || d.get(key).isJsonNull() || boolOf(d, key + "_locked")) return;
        EditText et = editRow(form, label, strOf(d, key), false);
        et.setSingleLine(true);
        out.put(key, et);
    }

    private TextView formLabel(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(c(R.color.text_hint));
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        parent.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return tv;
    }

    private String[] strArray(com.google.gson.JsonObject d, String key) {
        try {
            if (d.has(key) && d.get(key).isJsonArray()) {
                com.google.gson.JsonArray arr = d.getAsJsonArray(key);
                String[] out = new String[arr.size()];
                for (int i = 0; i < arr.size(); i++) out[i] = arr.get(i).getAsString();
                return out;
            }
        } catch (Exception ignored) {}
        return new String[0];
    }

    private EditText editRow(LinearLayout parent, String label, String value, boolean locked) {
        TextView tv = new TextView(this);
        tv.setText(label + (locked ? "（已锁定）" : ""));
        tv.setTextColor(c(R.color.text_hint));
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        parent.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        EditText et = new EditText(this);
        et.setText(value);
        et.setEnabled(!locked);
        et.setAlpha(locked ? 0.5f : 1f);
        parent.addView(et, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return et;
    }

    private boolean boolOf(com.google.gson.JsonObject d, String key) {
        try {
            return d.has(key) && !d.get(key).isJsonNull() && d.get(key).getAsBoolean();
        } catch (Exception e) { return false; }
    }

    private String strOf(com.google.gson.JsonObject d, String key) {
        try {
            if (d.has(key) && !d.get(key).isJsonNull()) return d.get(key).getAsString();
        } catch (Exception ignored) {}
        return "";
    }

    private void itemAction(boolean wasWatched, boolean wasFav, int which, PlayListItem item) {
        Object body = java.util.Collections.singletonMap("item_guid", item.guid);
        Call<ApiResponse<Object>> call;
        if (which == 0) call = wasWatched ? apiManager.getApi().setUnwatched(body) : apiManager.getApi().setWatched(body);
        else call = wasFav ? apiManager.getApi().setUnfavorite(body) : apiManager.getApi().setFavorite(body);
        call.enqueue(new Callback<ApiResponse<Object>>() {
            @Override public void onResponse(Call<ApiResponse<Object>> call, Response<ApiResponse<Object>> response) {
                boolean ok = response.isSuccessful() && response.body() != null && response.body().code == 0;
                if (ok) {
                    if (which == 0) item.watched = wasWatched ? 0 : 1;
                    else item.isFavorite = wasFav ? 0 : 1;
                }
                Toast.makeText(HomeActivity.this, ok
                        ? (which == 0 ? (wasWatched ? "已标记未看" : "已标记已看") : (wasFav ? "已取消收藏" : "已收藏"))
                        : "操作失败", Toast.LENGTH_SHORT).show();
            }
            @Override public void onFailure(Call<ApiResponse<Object>> call, Throwable t) {
                Toast.makeText(HomeActivity.this, "操作失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });
    }


    private void onItemClick(PlayListItem item) {
        showDetail(item);  // 全部走 getPlayInfo
    }


    // ==================== 查看全部 ====================


    private void browseItemsInContainer(String ancestorGuid, String title,
                                        LinearLayout container, TextView loadingView, NavFrame frame) {
        Log.d("Overview", "browseItems: guid=" + ancestorGuid + " title=" + title);
        if (container == libraryContainer) etSearch.setVisibility(View.GONE);

        // 存储当前浏览上下文，排序变化时用于重新加载
        currentBrowseGuid = ancestorGuid;
        currentBrowseTitle = title;
        currentBrowseContainer = container;
        currentBrowseLoading = loadingView;

        container.removeAllViews();
        loadingView.setVisibility(View.VISIBLE);

        String sortColumn = libSortColumnIndex == 0 ? "create_time" : "release_date";
        String sortType = libSortOrderIndex == 0 ? "ASC" : "DESC";
        ItemListRequest request = new ItemListRequest(ancestorGuid,
                Arrays.asList("Movie", "TV", "Directory", "Video"),
                true, sortColumn, sortType, 10000);
        apiManager.getApi().getItemList(request)
                .enqueue(new Callback<ApiResponse<ItemListResponse>>() {
            @Override
            public void onResponse(Call<ApiResponse<ItemListResponse>> call,
                                   Response<ApiResponse<ItemListResponse>> response) {
                loadingView.setVisibility(View.GONE);
                Log.d("Overview", "browseItems response code=" + response.code());

                if (response.isSuccessful() && response.body() != null && response.body().code == 0
                        && response.body().data != null && response.body().data.list != null
                        && !response.body().data.list.isEmpty()) {
                    List<PlayListItem> list = response.body().data.list;
                    if (frame != null) frame.list = list;   // 回填缓存列表，供返回/旋转时无网络重建
                    int total = response.body().data.total;
                    Log.d("Overview", "browseItems: got " + list.size() + " items, total=" + total);

                    // 统一用浏览页渲染器绘制（标题+排序栏+网格），避免两条路径漂移
                    renderGridInContainer(list, title, container);
                    if (container.findFocus() == null) focusFirstCard(container);
                } else {
                    container.addView(makeEmptyState("暂无内容", null));
                }
            }
            @Override
            public void onFailure(Call<ApiResponse<ItemListResponse>> call, Throwable t) {
                loadingView.setVisibility(View.GONE);
            }
        });
    }

    /** 在指定容器中绘制缓存网格 */

    private void renderGridInContainer(List<PlayListItem> list, String title, LinearLayout container) {
        container.removeAllViews();
        int total = list.size();

        TextView h = new TextView(this);
        h.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        h.setPadding(6, 8, 6, 4);
        h.setText(title + "  (" + total + "项)");
        h.setTextColor(c(R.color.text_primary));
        h.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        container.addView(h);

        // 排序筛选栏（浏览页的一部分：缓存重绘/旋转恢复时也必须存在）
        LinearLayout sortFilterBar = makeLibSortFilterBar();
        sortFilterBar.setTag("lib_sort_bar");
        container.addView(sortFilterBar);
        container.addView(makeSpacer(6));

        float density = getResources().getDisplayMetrics().density;
        int cols = Math.max(3, (int) (getResources().getDisplayMetrics().widthPixels / (130 * density)));
        for (int idx = 0; idx < list.size(); idx += cols) {
            LinearLayout row = new LinearLayout(this);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            row.setOrientation(LinearLayout.HORIZONTAL);
            allowFocusOverflow(row);
            int inRow = Math.min(cols, list.size() - idx);
            for (int c = 0; c < cols && idx + c < list.size(); c++) {
                PlayListItem pli = list.get(idx + c);
                View card = makeItemCard(pli);
                if (card instanceof ViewGroup) {
                    View ch = ((ViewGroup) card).getChildAt(0);
                    if (ch instanceof ImageView) {
                        int posterH = Math.min(550, (getResources().getDisplayMetrics().widthPixels / cols) * 3 / 2);
                        ch.setLayoutParams(new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, posterH));
                    }
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                lp.rightMargin = 6; lp.leftMargin = 6;
                card.setLayoutParams(lp);
                row.addView(card);
            }
            for (int e = inRow; e < cols; e++) {
                View spacer = new View(this);
                spacer.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
                row.addView(spacer);
            }
            container.addView(row);
            container.addView(makeSpacer(12));
        }
        new Handler(Looper.getMainLooper()).post(() -> loadImagesLazily(container, 0));
    }

    // ==================== 媒体库排序筛选 ====================

    /** 使用当前排序重新加载媒体库内容 */
    private void reFetchLibraryItems() {
        if (currentBrowseGuid == null || currentBrowseContainer == null) return;
        // 排序变化不换页：刷新当前 BROWSE 帧的缓存列表
        NavFrame top = navStack.peek();
        NavFrame frame = (top != null && (top.type == NAV_BROWSE_MOVIE || top.type == NAV_BROWSE_LIB)) ? top : null;
        browseItemsInContainer(currentBrowseGuid, currentBrowseTitle,
                currentBrowseContainer, currentBrowseLoading, frame);
    }

    /** 构建排序筛选栏 */
    private LinearLayout makeLibSortFilterBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundResource(R.drawable.bg_input);
        bar.setPadding(16, 18, 16, 18);

        // 排序方式标签
        TextView sortLabel = new TextView(this);
        sortLabel.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sortLabel.setGravity(Gravity.CENTER_VERTICAL);
        sortLabel.setText("排序方式: ");
        sortLabel.setTextColor(c(R.color.text_secondary));
        sortLabel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        bar.addView(sortLabel);

        // 排序列选择按钮
        Button sortColumnBtn = new Button(this);
        sortColumnBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, 78));
        sortColumnBtn.setBackgroundResource(R.drawable.bg_btn_primary);
        String[] colLabels = {"添加日期", "发行日期"};
        sortColumnBtn.setText(colLabels[libSortColumnIndex] + " ▾");
        sortColumnBtn.setTextColor(c(R.color.text_primary));
        sortColumnBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        sortColumnBtn.setFocusable(true);
        sortColumnBtn.setPadding(14, 0, 14, 0);
        final Button colBtnRef = sortColumnBtn;
        sortColumnBtn.setOnClickListener(v ->
                new android.app.AlertDialog.Builder(this)
                        .setTitle("排序方式")
                        .setSingleChoiceItems(colLabels, libSortColumnIndex,
                                (dialog, which) -> {
                                    libSortColumnIndex = which;
                                    colBtnRef.setText(colLabels[which] + " ▾");
                                    dialog.dismiss();
                                    reFetchLibraryItems();
                                })
                        .setNegativeButton("取消", null)
                        .show()
        );
        bar.addView(sortColumnBtn);

        // 弹性间隔
        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        bar.addView(spacer);

        // 顺序标签
        TextView orderLabel = new TextView(this);
        orderLabel.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        orderLabel.setGravity(Gravity.CENTER_VERTICAL);
        orderLabel.setText("顺序: ");
        orderLabel.setTextColor(c(R.color.text_secondary));
        orderLabel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        bar.addView(orderLabel);

        // 排序顺序选择按钮
        Button sortOrderBtn = new Button(this);
        sortOrderBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, 78));
        sortOrderBtn.setBackgroundResource(R.drawable.bg_btn_primary);
        String[] orderLabels = {"升序", "降序"};
        sortOrderBtn.setText(orderLabels[libSortOrderIndex] + " ▾");
        sortOrderBtn.setTextColor(c(R.color.text_primary));
        sortOrderBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        sortOrderBtn.setFocusable(true);
        sortOrderBtn.setPadding(14, 0, 14, 0);
        final Button orderBtnRef = sortOrderBtn;
        sortOrderBtn.setOnClickListener(v ->
                new android.app.AlertDialog.Builder(this)
                        .setTitle("排序顺序")
                        .setSingleChoiceItems(orderLabels, libSortOrderIndex,
                                (dialog, which) -> {
                                    libSortOrderIndex = which;
                                    orderBtnRef.setText(orderLabels[which] + " ▾");
                                    dialog.dismiss();
                                    reFetchLibraryItems();
                                })
                        .setNegativeButton("取消", null)
                        .show()
        );
        bar.addView(sortOrderBtn);

        return bar;
    }

    /** 启动播放器 */
    private void launchPlayer(String guid, String title, String tvTitle, int epNum,
                              String poster, String cat, long ts, long dur) {
        launchPlayer(guid, title, tvTitle, epNum, poster, cat, ts, dur, null);
    }

    private void launchPlayer(String guid, String title, String tvTitle, int epNum,
                              String poster, String cat, long ts, long dur, String parentGuid) {
        launchPlayer(guid, title, tvTitle, epNum, poster, cat, ts, dur, parentGuid, null);
    }

    private void launchPlayer(String guid, String title, String tvTitle, int epNum,
                              String poster, String cat, long ts, long dur, String parentGuid,
                              String itemType) {
        EpisodeManager.pendingExternal = pendingFolderPlaylist;
        pendingFolderPlaylist = null;
        Intent intent = new Intent(this, PlayerActivity.class);
        intent.putExtra("guid", guid);
        intent.putExtra("title", title);
        intent.putExtra("tv_title", tvTitle);
        intent.putExtra("episode_number", epNum);
        intent.putExtra("poster", poster);
        intent.putExtra("category", cat);
        intent.putExtra("ts", ts);
        intent.putExtra("duration", dur);
        if (parentGuid != null) intent.putExtra("parent_guid", parentGuid);
        if (itemType != null) intent.putExtra("item_type", itemType);
        // 播放会改变进度/已看态：栈内所有帧标记数据过期，返回时 onResume 重取而非挂回旧视图
        // （浏览页在栈底，详情页在栈顶；只标 peek 会漏掉浏览帧的已看/进度角标刷新）
        for (NavFrame nf : navStack) nf.dataStale = true;
        startActivity(intent);
    }


    // ==================== 详情页（getPlayInfo → 按类型展示） ====================


    private void showDetail(PlayListItem item) {
        if (detailFetchPending) return;   // 加载中忽略重复点击，避免重复压栈
        // 清空容器前先寄存当前帧视图与滚动位置（必须在 removeAllViews 之前）
        NavFrame topFrame = navStack.peek();
        if (topFrame != null) stashFrameViews(topFrame);
        showPanel(0);
        moviesContainer.removeAllViews();
        tvMoviesLoading.setVisibility(View.VISIBLE);
        tvMoviesLoading.setText("加载中...");
        detailFetchPending = true;

        Map<String, String> body = new HashMap<>();
        body.put("item_guid", item.guid);
        apiManager.getApi().getPlayInfo(body).enqueue(new Callback<ApiResponse<PlayInfoResponse>>() {
            @Override
            public void onResponse(Call<ApiResponse<PlayInfoResponse>> call,
                                   Response<ApiResponse<PlayInfoResponse>> response) {
                detailFetchPending = false;
                tvMoviesLoading.setVisibility(View.GONE);
                if (!response.isSuccessful() || response.body() == null || response.body().code != 0
                        || response.body().data == null) {
                    Toast.makeText(HomeActivity.this, "获取详情失败", Toast.LENGTH_SHORT).show();
                    return;
                }
                NavFrame f = new NavFrame(NAV_DETAIL);
                f.item = item; f.info = response.body().data;
                navStack.push(f);
                buildDetailPage(item, response.body().data);
            }
            @Override
            public void onFailure(Call<ApiResponse<PlayInfoResponse>> call, Throwable t) {
                detailFetchPending = false;
                tvMoviesLoading.setVisibility(View.GONE);
                Toast.makeText(HomeActivity.this, "网络错误: " + t.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** 评分文本（0~10 分，保留一位小数） */
    private String voteLabel(PlayListItem item) {
        String v = item != null ? item.voteAverage : null;
        if (v == null || v.isEmpty() || "0".equals(v) || "0.0".equals(v)) return null;
        try {
            float f = Float.parseFloat(v);
            return f > 0 && f <= 10 ? String.format("%.1f", f) : v;
        } catch (NumberFormatException e) {
            return v;
        }
    }

    /** 类型/分类英文值 → 中文（契约表；未知值原样透出，不吞信息） */
    private String categoryZh(String slug) {
        if (slug == null) return "";
        switch (slug) {
            case "movie": case "Movie": return "电影";
            case "tv": case "TV": case "Episode": return "剧集";
            case "video": case "Video": return "视频";
            case "live": case "Live": return "直播";
            default: return slug;
        }
    }

    /** 剧集语境判定（契约）：只有带季/集语境的条目才渲染选集区；电影与单条视频永不出现“选择剧集” */
    private boolean hasSeriesContext(String typeStr, PlayInfoResponse info) {
        if ("TV".equalsIgnoreCase(typeStr) || "Episode".equalsIgnoreCase(typeStr)) return true;
        return info.item != null && ((info.item.tvTitle != null && !info.item.tvTitle.isEmpty())
                || info.item.numberOfSeasons > 0);
    }

    /** 详情页信息徽章（chip）：语义单元独立成枚，不再拼进一个长句 */
    private TextView makeInfoChip(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        t.setTextColor(c(R.color.text_secondary));
        t.setBackgroundResource(R.drawable.bg_chip);
        t.setPadding(dp(12), dp(5), dp(12), dp(5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(8), 0);
        t.setLayoutParams(lp);
        return t;
    }

    // ==================== 详情页·媒体信息卡（getStream 二级规格，懒载回填） ====================

    private static final java.util.HashMap<String, String> LANG_ZH = new java.util.HashMap<String, String>();
    private static final java.util.HashMap<String, String> AUDIO_CODEC_ZH = new java.util.HashMap<String, String>();
    private static final java.util.HashMap<String, String> SUB_CODEC_ZH = new java.util.HashMap<String, String>();
    private static final java.util.HashMap<String, String> COUNTRY_ZH = new java.util.HashMap<String, String>();
    /**
     * genres ID → 中文。飞牛用自有数字枚举（非 TMDB ID），本表由已知影片反推：
     * 7=剧情（几乎所有片命中）、4=喜剧（跨类型高频）、3=动画（玩具总动员/机器人之梦/姜子牙）、
     * 8=家庭（狮子王/海洋奇缘/帕丁顿熊）、11=恐怖（死神来了/某种物质）、13=悬疑（锅匠裁缝/花漾少女杀人事件）、
     * 14=爱情（可能的爱情/好东西）、12=音乐（摇滚诗人/巨星之路）、10=历史（南京照相馆/芙蓉镇）、
     * 5=犯罪（空枪/抓特务/捕风追影）、17=动作（老男孩/火遮眼）、18=战争（用武之地）、2=冒险（八仙/驯龙高手）、1=动作冒险（曼达洛人）、9=科幻奇幻（奥德赛/电幻国度）。
     * 无样本的 ID 不入表：命中不到即静默跳过，不显示"未知"噪音。
     */
    private static final java.util.HashMap<Integer, String> GENRE_ZH = new java.util.HashMap<Integer, String>();
    static {
        GENRE_ZH.put(1, "动作冒险"); GENRE_ZH.put(2, "冒险"); GENRE_ZH.put(3, "动画");
        GENRE_ZH.put(4, "喜剧"); GENRE_ZH.put(5, "犯罪"); GENRE_ZH.put(7, "剧情");
        GENRE_ZH.put(8, "家庭"); GENRE_ZH.put(9, "科幻奇幻"); GENRE_ZH.put(10, "历史");
        GENRE_ZH.put(11, "恐怖"); GENRE_ZH.put(12, "音乐"); GENRE_ZH.put(13, "悬疑");
        GENRE_ZH.put(14, "爱情"); GENRE_ZH.put(17, "动作"); GENRE_ZH.put(18, "战争");
    }
    static {
        String[][] langs = {
                {"chi", "中文"}, {"zho", "中文"}, {"chs", "中文简"}, {"cht", "中繁"}, {"cn", "中文"}, {"zh", "中文"}, {"yue", "粤语"},
                {"eng", "英文"}, {"en", "英文"}, {"jpn", "日文"}, {"ja", "日文"}, {"kor", "韩文"}, {"ko", "韩文"},
                {"fra", "法文"}, {"fre", "法文"}, {"fr", "法文"}, {"deu", "德文"}, {"ger", "德文"}, {"de", "德文"},
                {"spa", "西班牙文"}, {"es", "西班牙文"}, {"ita", "意大利文"}, {"it", "意大利文"}, {"rus", "俄文"}, {"ru", "俄文"},
                {"por", "葡文"}, {"nld", "荷兰文"}, {"dut", "荷兰文"}, {"dan", "丹麦文"}, {"swe", "瑞典文"}, {"sv", "瑞典文"},
                {"pol", "波兰文"}, {"tur", "土耳其文"}, {"tha", "泰文"}, {"ind", "印尼文"}, {"vie", "越南文"}, {"hin", "印地文"}
        };
        for (String[] kv : langs) LANG_ZH.put(kv[0], kv[1]);
        String[][] acodecs = {
                {"ac3", "AC3"}, {"eac3", "E-AC3"}, {"dts", "DTS"}, {"dts-hd", "DTS-HD"}, {"dtshd", "DTS-HD"}, {"dtsx", "DTS:X"},
                {"truehd", "TrueHD"}, {"aac", "AAC"}, {"mp3", "MP3"}, {"flac", "FLAC"}, {"opus", "Opus"}, {"vorbis", "Vorbis"}
        };
        for (String[] kv : acodecs) AUDIO_CODEC_ZH.put(kv[0], kv[1]);
        String[][] scopecs = {
                {"hdmv_pgs_subtitle", "PGS"}, {"pgs", "PGS"}, {"ass", "ASS"}, {"ssa", "ASS"}, {"subrip", "SRT"}, {"srt", "SRT"},
                {"dvb_subtitle", "DVB"}, {"webvtt", "VTT"}
        };
        for (String[] kv : scopecs) SUB_CODEC_ZH.put(kv[0], kv[1]);
        String[][] countries = {
                {"cn", "中国"}, {"hk", "中国香港"}, {"tw", "中国台湾"}, {"us", "美国"}, {"gb", "英国"}, {"uk", "英国"},
                {"jp", "日本"}, {"kr", "韩国"}, {"fr", "法国"}, {"de", "德国"}, {"it", "意大利"}, {"es", "西班牙"},
                {"in", "印度"}, {"ru", "俄罗斯"}, {"ca", "加拿大"}, {"au", "澳大利亚"}, {"nz", "新西兰"}, {"se", "瑞典"},
                {"dk", "丹麦"}, {"nl", "荷兰"}, {"be", "比利时"}, {"at", "奥地利"}, {"ch", "瑞士"}, {"pl", "波兰"},
                {"ie", "爱尔兰"}, {"pt", "葡萄牙"}, {"no", "挪威"}, {"fi", "芬兰"}, {"mx", "墨西哥"}, {"br", "巴西"},
                {"th", "泰国"}, {"id", "印度尼西亚"}, {"sg", "新加坡"}, {"my", "马来西亚"}, {"vn", "越南"}, {"il", "以色列"},
                {"tr", "土耳其"}, {"za", "南非"}, {"eg", "埃及"}
        };
        for (String[] kv : countries) COUNTRY_ZH.put(kv[0], kv[1]);
    }

    private static String langZh(String code) {
        if (code == null) return null;
        String k = code.trim().toLowerCase(java.util.Locale.US);
        if (k.isEmpty() || k.equals("und") || k.equals("zxx") || k.equals("mul")) return null;   // 未定义/无语言：不给噪音
        String v = LANG_ZH.get(k);
        return v != null ? v : code.trim();
    }

    private static String codecDisplay(String codecName, java.util.Map<String, String> alias) {
        if (codecName == null || codecName.trim().isEmpty()) return null;
        String v = alias.get(codecName.trim().toLowerCase(java.util.Locale.US));
        return v != null ? v : codecName.trim().toUpperCase(java.util.Locale.US);
    }

    private static String joinColl(String sep, java.util.Collection<String> items) {
        StringBuilder sb = new StringBuilder();
        for (String it : items) {
            if (it == null || it.isEmpty()) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(it);
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    private static String joinSkipEmpty(String sep, String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(p);
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    /** 字节数 → 人类可读容量 */
    private static String formatSize(long bytes) {
        if (bytes <= 0) return null;
        if (bytes >= 1024L * 1024 * 1024)
            return String.format(java.util.Locale.US, bytes >= 10737418240L ? "%.0f GB" : "%.1f GB", bytes / 1073741824.0);
        if (bytes >= 1024L * 1024) return String.format(java.util.Locale.US, "%.0f MB", bytes / 1048576.0);
        return String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0);
    }

    private static String formatMbps(int bps) {
        return bps > 0 ? String.format(java.util.Locale.US, "%.1f Mbps", bps / 1000000.0) : null;
    }

    /** 文字是否真被裁断：layout 末行带省略才算——数行数判不出裁断 */
    private static boolean isEllipsized(TextView tv) {
        android.text.Layout layout = tv.getLayout();
        return layout != null && layout.getLineCount() > 0
                && layout.getEllipsisCount(layout.getLineCount() - 1) > 0;
    }

    /** 媒体信息行：定宽标签列 + 单行值（宪法：text_hint 标签 / text_secondary 值 / caption+body 刻度） */
    private LinearLayout makeSpecRow(String label, String value, boolean keepTail) {
        LinearLayout row = new LinearLayout(this);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(5), 0, 0);
        TextView l = new TextView(this);
        l.setLayoutParams(new LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT));
        l.setText(label);
        l.setTextColor(c(R.color.text_hint));
        l.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        TextView v = new TextView(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        v.setText(value);
        v.setTextColor(c(R.color.text_secondary));
        v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        v.setMaxLines(1);
        v.setEllipsize(keepTail ? TextUtils.TruncateAt.MIDDLE : TextUtils.TruncateAt.END);   // 文件名保留扩展名
        row.addView(l);
        row.addView(v);
        return row;
    }

    /** 媒体信息卡：占位即出（防布局跳动），getStream 回填后 180ms 淡入；失败整卡淡出移除 */
    private void loadMediaSpecCard(final LinearLayout content, final String mediaGuid) {
        final LinearLayout card = new LinearLayout(this);
        card.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_card);
        card.setTag("media_spec_section");
        // hero 之下原本没有任何焦点落点（展开键裁断判定修复后才出现）——卡片必须可达，否则整页滚不动
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        focusScale(card);
        card.setPadding(16, 16, 16, 16);
        TextView label = new TextView(this);
        label.setText("媒体信息");
        label.setTextColor(c(R.color.text_hint));
        label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        card.addView(label);
        final LinearLayout rows = new LinearLayout(this);
        rows.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rows.setOrientation(LinearLayout.VERTICAL);
        TextView loading = new TextView(this);
        loading.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        loading.setPadding(0, dp(5), 0, 0);
        loading.setText("读取中…");
        loading.setTextColor(c(R.color.text_hint));
        loading.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        rows.addView(loading);
        card.addView(rows);
        final View spacer = makeSpacer(12);
        content.addView(card);
        content.addView(spacer);

        Map<String, Object> body = new HashMap<>();
        Map<String, Object> header = new HashMap<>();
        header.put("User-Agent", new String[]{"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"});
        body.put("header", header);
        body.put("media_guid", mediaGuid);
        body.put("level", 1);
        String account = prefs.getString("user", "video");
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(account.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b & 0xff));
            body.put("ip", sb.toString());
        } catch (Exception e) {
            body.put("ip", "");
        }
        body.put("nonce", String.valueOf(100000 + (int) (Math.random() * 900000)));

        Runnable dismiss = () -> {
            card.animate().alpha(0f).setDuration(150).withEndAction(() -> {
                content.removeView(card);
                content.removeView(spacer);
            }).start();
        };
        apiManager.getApi().getStream(body).enqueue(new Callback<ApiResponse<StreamResponse>>() {
            @Override
            public void onResponse(Call<ApiResponse<StreamResponse>> call,
                                   Response<ApiResponse<StreamResponse>> response) {
                java.util.List<String[]> spec = null;
                if (response.isSuccessful() && response.body() != null && response.body().code == 0
                        && response.body().data != null)
                    spec = buildMediaSpecRows(response.body().data);
                if (spec == null || spec.isEmpty()) { dismiss.run(); return; }
                rows.removeAllViews();
                for (String[] rw : spec) rows.addView(makeSpecRow(rw[0], rw[1], "f".equals(rw[2])));
                rows.setAlpha(0f);
                rows.animate().alpha(1f).setDuration(180).start();
            }
            @Override public void onFailure(Call<ApiResponse<StreamResponse>> call, Throwable t) { dismiss.run(); }
        });
    }

    /** 从 stream 响应提炼规格行（无数据的行直接不出——缺失不是噪音） */
    private java.util.List<String[]> buildMediaSpecRows(StreamResponse st) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        StreamResponse.VideoStreamInfo v = st.videoStream;
        if (v != null) {
            String codec = codecDisplay(v.codecName, java.util.Collections.<String, String>emptyMap());
            if (codec != null && v.profile != null && !v.profile.isEmpty()) codec += " " + v.profile;
            String res = v.width > 0 && v.height > 0 ? v.width + "×" + v.height : null;
            String fps = v.rFrameRate != null ? v.rFrameRate.replace(" fps", "fps") : null;
            String val = joinSkipEmpty(" · ", codec, res, fps, v.colorRangeType);
            if (val != null) out.add(new String[]{"视频", val, "e"});
        }
        if (st.audioStreams != null && !st.audioStreams.isEmpty()) {
            StringBuilder tracks = new StringBuilder();
            java.util.LinkedHashSet<String> codecs = new java.util.LinkedHashSet<>();
            for (StreamResponse.AudioStreamInfo a : st.audioStreams) {
                String layout = a.channelLayout != null ? a.channelLayout.replace("(side)", "").trim() : "";
                if (layout.isEmpty() && a.channels > 0)
                    layout = a.channels == 2 ? "2.0" : a.channels == 6 ? "5.1" : a.channels == 8 ? "7.1" : String.valueOf(a.channels);
                String cd = codecDisplay(a.codecName, AUDIO_CODEC_ZH);
                if (cd != null) codecs.add(cd);
                String one = joinSkipEmpty(" ", langZh(a.language), layout, a.audioType);
                if (one == null) continue;
                if (tracks.length() > 0) tracks.append("、");
                tracks.append(one);
            }
            if (tracks.length() > 0) {
                String codecGroup = codecs.isEmpty() ? null : joinColl("、", codecs);
                String val = joinSkipEmpty(" · ", codecGroup, tracks.toString(),
                        st.audioStreams.size() > 1 ? st.audioStreams.size() + " 条" : null);
                out.add(new String[]{"音频", val, "e"});
            }
        }
        if (st.subtitleStreams != null && !st.subtitleStreams.isEmpty()) {
            java.util.LinkedHashSet<String> codecs = new java.util.LinkedHashSet<>();
            StringBuilder tracks = new StringBuilder();
            for (StreamResponse.SubtitleStreamInfo sub : st.subtitleStreams) {
                String cd = codecDisplay(sub.codecName, SUB_CODEC_ZH);
                if (cd != null) codecs.add(cd);
                String lang = langZh(sub.language);
                String one = lang != null ? (sub.title != null && !sub.title.isEmpty() ? lang + "·" + sub.title : lang)
                        : (sub.title != null && !sub.title.isEmpty() ? sub.title : null);
                if (one == null) continue;
                if (tracks.length() > 0) tracks.append("、");
                tracks.append(one);
            }
            String val = joinSkipEmpty(" · ", joinColl("、", codecs),
                    tracks.length() > 0 ? tracks.toString() : null,
                    st.subtitleStreams.size() > 1 ? st.subtitleStreams.size() + " 条" : null);
            if (val != null) out.add(new String[]{"字幕", val, "e"});
        }
        String size = st.fileStream != null ? formatSize(st.fileStream.size) : null;
        String bps = v != null ? formatMbps(v.bps) : null;
        String vol = joinSkipEmpty(" · ", size, bps != null ? "码率 " + bps : null);
        if (vol != null) out.add(new String[]{"容量", vol, "e"});
        String bluray = v != null && Boolean.TRUE.equals(v.isBluray) ? "蓝光原盘" : null;
        String fn = st.fileStream != null ? st.fileStream.fileName : null;
        String fileRow = joinSkipEmpty(" · ", codecDisplay(v != null ? v.wrapper : null,
                java.util.Collections.<String, String>emptyMap()), bluray, fn);
        if (fileRow != null) out.add(new String[]{"文件", fileRow, "f"});
        return out;
    }

    /** 详情页大标题 */
    private String detailTitle(PlayListItem item, PlayInfoResponse info, String epTitle, String series, int epNum) {
        String t = epTitle != null ? epTitle : "";
        if (series != null && !series.isEmpty() && !series.equals(epTitle)) {
            t = series + (epNum > 0 ? " " + epNum + "集" : "") + (epTitle != null ? " " + epTitle : "");
        }
        return t.trim();
    }

    /** 构建详情页（自动适应横竖屏） */

    private void buildDetailPage(PlayListItem item, PlayInfoResponse info) {
        moviesContainer.removeAllViews();
        // 详情与概览共用面板 ScrollView：清空后复位到顶部，避免继承概览的滚动位置
        if (moviesContainer.getParent() instanceof android.widget.ScrollView) {
            ((android.widget.ScrollView) moviesContainer.getParent()).scrollTo(0, 0);
        }

        boolean isLandscape = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;

        // 文件夹的 play/info 会被服务端解析成首个子项：标题/季集语境一律以条目自身为准
        boolean folder = item.isFolder();
        String epTitle = folder || info.item == null || info.item.title == null ? item.title : info.item.title;
        String series = folder || info.item == null || info.item.tvTitle == null ? "" : info.item.tvTitle;
        int epNum = folder ? 0 : (info.item != null ? info.item.episodeNumber : 0);

        // 海报路径
        String posterPath = info.getBackdropPath();
        if (posterPath == null || (info.item != null && info.item.backdrops == null)) {
            posterPath = info.getPosterPath();
        }
        if (posterPath == null) posterPath = item.getPosterPath();
        String pUrl = makePosterUrl(posterPath);

        if (isLandscape) {
            // ====== 横屏：Hero 全幅背景 + 渐变遮罩（设计语言升级，信息项不变） ======
            int screenH = getResources().getDisplayMetrics().heightPixels;
            int sbId = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (sbId > 0) screenH -= getResources().getDimensionPixelSize(sbId);
            int nbId = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            if (nbId > 0) screenH -= getResources().getDimensionPixelSize(nbId);
            screenH -= dp(53); // 底部 TabBar

            // 不再包内层滚动容器：详情内容直接挂 moviesContainer，由面板经典 ScrollView 统一滚动。
            // 嵌套 ScrollView 在 UNSPECIFIED 测量下会胀成内容高（滚动量程 0），还多一层无意义的焦点容器；
            // 与概览共用同一条滚动/焦点路径，行为一致。
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(0, 0, 0, dp(20));

            // Hero 容器：全幅氛围图 + 双渐变 + 标题锁版 + 主 CTA 钉在图内（Netflix/tvOS 10 英尺惯例）
            FrameLayout hero = new FrameLayout(this);
            hero.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, (int) (screenH * 0.55f)));

            // 氛围图：有横版大图 → 清晰 CENTER_CROP 出血；只剩竖版海报 → 降采样模糊铺底（Plex 式兜底，避免黑边和竖图硬裁）
            final boolean hasBackdrop = info.item != null && info.item.backdrops != null
                    && !info.item.backdrops.isEmpty();
            ImageView heroBg = new ImageView(this);
            heroBg.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            heroBg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            heroBg.setBackgroundColor(c(R.color.bg_card));
            // 清晰度随显示宽度取图：横版图按 1920 取（高→低采样=清晰）；无横版图时海报 400 模糊铺底（模糊本来就不需细节）
            final String heroUrl = hasBackdrop ? makePosterUrl(info.item.backdrops, 1920)
                    : makePosterUrl(posterPath, 400);
            if (heroUrl != null) {
                heroBg.setTag(heroUrl);
                if (hasBackdrop) {
                    new Handler(Looper.getMainLooper()).post(() ->
                            SimpleImageLoader.load(heroUrl, heroBg, apiManager.getClient()));
                } else {
                    new Handler(Looper.getMainLooper()).post(() ->
                            SimpleImageLoader.loadBlur(heroUrl, heroBg, apiManager.getClient()));
                }
            }
            hero.addView(heroBg);

            // 渐变遮罩 A：全幅纵向（顶部透明 → 底部背景色），标题/CTA 落在稳定暗区上
            View scrim = new View(this);
            scrim.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            scrim.setBackgroundResource(R.drawable.scrim_bottom);
            hero.addView(scrim);

            // 渐变遮罩 B：左侧横向（左深 → 右透明），左侧文字列与艺术图分离（Netflix 惯例）
            View scrimL = new View(this);
            scrimL.setLayoutParams(new FrameLayout.LayoutParams(
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.62f),
                    ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START));
            scrimL.setBackgroundResource(R.drawable.scrim_left);
            hero.addView(scrimL);

            // 无左上返回钮：tvOS/Netflix 惯例，返回由遥控器 BACK 承担（导航栈逐层返回），
            // 左上留给氛围艺术的呼吸空间，标题锁版是 hero 唯一主人。

            // 主行动区参数：与 buildDetailContent 同一取数规则（续播进度钉在氛围图底边）
            final long hTs = info.ts > 0 ? info.ts : (item.ts > 0 ? item.ts : 0);
            long hDurRaw = info.item != null && info.item.duration > 0 ? info.item.duration : 0;
            if (hDurRaw <= 0 && info.item != null && info.item.runtime > 0) hDurRaw = info.item.runtime * 60L;
            if (hDurRaw <= 0) hDurRaw = item.duration;
            final long hDur = hDurRaw;
            final int hPct = hDur > 0 ? Math.max(0, Math.min(100, (int) (hTs * 100 / hDur))) : 0;

            // 左下文字列：标题锁版 → 元信息行 → CTA 行。决策三要素（是什么/多长/看没看过）全在第一屏
            LinearLayout heroText = new LinearLayout(this);
            heroText.setOrientation(LinearLayout.VERTICAL);
            heroText.setGravity(Gravity.BOTTOM | Gravity.START);
            heroText.setPadding(dp(24), 0, dp(24), dp(34));
            heroText.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.BOTTOM));

            // 标题锁版：有片名 logo 用 logo（透明底、按真实比例内接），无则回退文字。
            // 实测 logo 仅电影覆盖约 85%，剧集/聚合项为 0，故回退分支是主路径而非兜底。
            final String logoPath = info.item != null ? info.item.logos : null;
            if (logoPath != null && !logoPath.isEmpty()) {
                ImageView logoView = new ImageView(this);
                logoView.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                heroText.addView(logoView);
                final String heroLogoUrl = makePosterUrl(logoPath, 900);
                final int logoMaxW = (int) (getResources().getDisplayMetrics().widthPixels * 0.5f);
                final int logoMaxH = dp(72);
                if (heroLogoUrl != null) {
                    SimpleImageLoader.loadLogo(heroLogoUrl, logoView, apiManager.getClient(),
                            logoMaxW, logoMaxH, null);
                }
            }
            TextView heroTitle = new TextView(this);
            heroTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_display_medium));
            heroTitle.setTypeface(Typeface.DEFAULT_BOLD);
            heroTitle.setMaxLines(2);
            heroTitle.setEllipsize(TextUtils.TruncateAt.END);
            if (logoPath != null && !logoPath.isEmpty()) {
                // 有 logo：片名已由 logo 承载，副标题只放"与主标题不同"的原名，相同则整行不渲染
                String orig = info.item != null && info.item.originalTitle != null
                        ? info.item.originalTitle.trim() : "";
                String main = detailTitle(item, info, epTitle, series, epNum);
                if (orig.isEmpty() || orig.equals(main)) {
                    heroTitle.setVisibility(View.GONE);
                } else {
                    heroTitle.setText(orig);
                    heroTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_title));
                    heroTitle.setTypeface(Typeface.DEFAULT);
                    heroTitle.setTextColor(c(R.color.text_on_scrim));
                    heroTitle.setShadowLayer(0, 0, 0, c(R.color.transparent));
                }
            } else {
                heroTitle.setText(detailTitle(item, info, epTitle, series, epNum));
                heroTitle.setTextColor(c(R.color.text_white));
                heroTitle.setShadowLayer(6, 0, 2, c(R.color.text_shadow));
            }
            heroText.addView(heroTitle);

            // 元信息行：评分 · 年份 · 类型(中文) · 时长/总季集 —— 语义分组、单一来源、不再与下半屏重复
            LinearLayout heroMeta = new LinearLayout(this);
            heroMeta.setOrientation(LinearLayout.HORIZONTAL);
            heroMeta.setGravity(Gravity.CENTER_VERTICAL);
            heroMeta.setPadding(0, dp(8), 0, 0);
            String vote = voteLabel(item);
            if (vote != null) {
                TextView rating = new TextView(this);
                rating.setText("★ " + vote);
                rating.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
                rating.setTextColor(c(R.color.accent_gold));
                rating.setBackgroundResource(R.drawable.bg_chip);
                rating.setPadding(dp(10), dp(3), dp(10), dp(3));
                heroMeta.addView(rating);
                View chipGap = new View(this);
                chipGap.setLayoutParams(new LinearLayout.LayoutParams(dp(10), 1));
                heroMeta.addView(chipGap);
            }
            // 类型标签：genres 是飞牛自有 ID 枚举，映射表命中才渲染（最多 3 个，防 chip 行溢出）
            if (info.item != null && info.item.genres != null && !info.item.genres.isEmpty()) {
                int shown = 0;
                StringBuilder gb = new StringBuilder();
                for (Integer gid : info.item.genres) {
                    if (gid == null || shown >= 3) continue;
                    String zh = GENRE_ZH.get(gid);
                    if (zh == null) continue;   // 表外 ID：静默跳过，不显示"未知"
                    if (gb.length() > 0) gb.append(" · ");
                    gb.append(zh);
                    shown++;
                }
                if (shown > 0) {
                    TextView genreChip = new TextView(this);
                    genreChip.setText(gb.toString());
                    genreChip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
                    genreChip.setTextColor(c(R.color.text_on_scrim));
                    genreChip.setBackgroundResource(R.drawable.bg_chip);
                    genreChip.setPadding(dp(10), dp(3), dp(10), dp(3));
                    heroMeta.addView(genreChip);
                    View genreGap = new View(this);
                    genreGap.setLayoutParams(new LinearLayout.LayoutParams(dp(10), 1));
                    heroMeta.addView(genreGap);
                }
            }
            if (info.item != null && info.item.contentRatings != null
                    && !info.item.contentRatings.trim().isEmpty()) {
                // 分级同属决策信息，与评分 chip 同级呈现
                String cr = info.item.contentRatings.trim();
                TextView crChip = new TextView(this);
                crChip.setText(cr.matches("[A-Za-z][A-Za-z0-9 +-]{0,5}") ? cr + " 级" : cr);
                crChip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
                crChip.setTextColor(c(R.color.text_on_scrim));
                crChip.setBackgroundResource(R.drawable.bg_chip);
                crChip.setPadding(dp(10), dp(3), dp(10), dp(3));
                heroMeta.addView(crChip);
                View crGap = new View(this);
                crGap.setLayoutParams(new LinearLayout.LayoutParams(dp(10), 1));
                heroMeta.addView(crGap);
            }
            String date = info.item != null && info.item.releaseDate != null
                    ? info.item.releaseDate : (info.item != null ? info.item.airDate : null);
            // 类型语境以条目自身为准：TV 聚合项的 play/info 会被服务端解析成首个单集（实测 type 变 Episode、
            // number_of_episodes 归零），拿 info.type 判定会让剧集走进"时长"分支，永远显示不出"共 N 季 · M 集"
            String hType = item.isFolder() || "TV".equalsIgnoreCase(item.type)
                    ? item.type : (info.type != null ? info.type : item.type);
            StringBuilder hm = new StringBuilder();
            if (date != null && !date.isEmpty()) hm.append(date);
            String typeZh = categoryZh(hType);
            if (!typeZh.isEmpty()) { if (hm.length() > 0) hm.append("  ·  "); hm.append(typeZh); }
            long runtimeSec = info.item != null && info.item.duration > 0 ? info.item.duration
                    : (info.item != null ? info.item.runtime * 60L : item.runtime * 60L);
            if ("Movie".equalsIgnoreCase(hType) || "Video".equalsIgnoreCase(hType)
                    || "Episode".equalsIgnoreCase(hType)) {
                if (runtimeSec > 0) { if (hm.length() > 0) hm.append("  ·  "); hm.append(formatDuration(runtimeSec)); }
            } else {
                // 季集总数：play/info 对 TV 聚合项返回的 number_of_episodes 恒为 0（实测），
                // 故以条目自身（item/list 层，值准确）优先，info 仅兜底
                int seasons = item.numberOfSeasons > 0 ? item.numberOfSeasons
                        : (info.item != null ? info.item.numberOfSeasons : 0);
                int episodes = item.numberOfEpisodes > 0 ? item.numberOfEpisodes
                        : (info.item != null ? info.item.numberOfEpisodes : 0);
                if (seasons > 0) {
                    if (hm.length() > 0) hm.append("  ·  ");
                    hm.append("共 ").append(seasons).append(" 季");
                    if (episodes > 0) hm.append(" · ").append(episodes).append(" 集");
                }
            }
            TextView shortMeta = new TextView(this);
            shortMeta.setText(hm.toString());
            shortMeta.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
            shortMeta.setTextColor(c(R.color.text_on_scrim));
            shortMeta.setShadowLayer(4, 0, 1, c(R.color.text_shadow));
            heroMeta.addView(shortMeta);
            heroText.addView(heroMeta);

            // CTA 行：主行动（播放/继续播放）钉在图内 + 收藏幽灵键；进页焦点直达主行动（tvOS 惯例）
            LinearLayout ctaRow = new LinearLayout(this);
            ctaRow.setOrientation(LinearLayout.HORIZONTAL);
            ctaRow.setGravity(Gravity.CENTER_VERTICAL);
            ctaRow.setPadding(0, dp(18), 0, 0);

            Button playBtn = new Button(this);
            playBtn.setBackgroundResource(R.drawable.bg_play_white);
            playBtn.setTextColor(c(R.color.text_on_bright));
            playBtn.setFocusable(true);
            playBtn.setFocusableInTouchMode(true);   // 触摸模式下允许程序化焦点（遥控器/触摸混用场景）
            playBtn.setMinWidth(dp(196));
            playBtn.setMinHeight(0);
            playBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
            playBtn.setAllCaps(false);
            playBtn.setPadding(dp(26), 0, dp(26), 0);
            playBtn.setText(hTs > 0
                    ? "继续播放  " + formatDuration(hTs) + " / " + formatDuration(hDur)
                    : "播放");
            playBtn.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(52)));

            final String pGuid = item.guid;
            final String pTitle = item.title;
            final String pTV = info.item != null && info.item.tvTitle != null ? info.item.tvTitle : "";
            final String pPoster = item.poster;
            final String pCat = item.getCategoryLabel();
            final int pEp = item.episodeNumber;
            final String pParentGuid = info.parentGuid != null && !info.parentGuid.isEmpty()
                    ? info.parentGuid : item.parentGuid;
            playBtn.setOnClickListener(v ->
                    launchPlayer(pGuid, pTitle, pTV, pEp, pPoster, pCat, hTs, hDur, pParentGuid, hType));
            ctaRow.addView(playBtn);

            // 本地收藏（不写服务器，明确提示）——与主行动同排，圆形幽灵键尺寸一致
            final String favKey = "fav_" + item.guid;
            Button fav = new Button(this);
            fav.setText(prefs.getBoolean(favKey, false) ? "♥" : "♡");
            fav.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
            fav.setTextColor(c(R.color.text_primary));
            fav.setBackgroundResource(R.drawable.bg_circle);
            fav.setFocusable(true);
            fav.setFocusableInTouchMode(true);
            fav.setMinWidth(0); fav.setMinHeight(0);
            LinearLayout.LayoutParams favLp = new LinearLayout.LayoutParams(dp(52), dp(52));
            favLp.setMargins(dp(12), 0, 0, 0);
            fav.setLayoutParams(favLp);
            fav.setOnClickListener(v -> {
                boolean now = !prefs.getBoolean(favKey, false);
                prefs.edit().putBoolean(favKey, now).apply();
                fav.setText(now ? "♥" : "♡");
                Toast.makeText(this, now ? "已加入本地收藏（不同步服务器）" : "已取消本地收藏",
                        Toast.LENGTH_SHORT).show();
            });
            ctaRow.addView(fav);

            heroText.addView(ctaRow);
            hero.addView(heroText);

            // 续播进度：钉在氛围图底边的细线（Netflix 式），旧按钮内双色块废弃
            if (hPct > 0) {
                View track = new View(this);
                track.setLayoutParams(new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(4), Gravity.BOTTOM | Gravity.START));
                track.setBackgroundColor(c(R.color.progress_track));
                hero.addView(track);
                View bar = new View(this);
                bar.setLayoutParams(new FrameLayout.LayoutParams(
                        (int) (getResources().getDisplayMetrics().widthPixels * (hPct / 100.0f)),
                        dp(4), Gravity.BOTTOM | Gravity.START));
                bar.setBackgroundColor(accentColor());
                hero.addView(bar);
            }

            content.addView(hero);
            buildDetailContent(content, item, info, epTitle, series, epNum, pUrl, true);
            moviesContainer.addView(content);

            // 焦点直达主行动（进详情页第一落点 = Play）
            playBtn.post(() -> {
                if (!playBtn.requestFocus()) moviesContainer.post(() -> playBtn.requestFocus());
            });
        } else {
            // ====== 竖屏：原布局 ======
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(14, 0, 14, 20);

            // 海报
            RoundedImageView poster = new RoundedImageView(this);
            poster.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            poster.setAdjustViewBounds(true);
            poster.setScaleType(ImageView.ScaleType.FIT_CENTER);
            poster.setBackgroundColor(c(R.color.bg_card));
            poster.setCornerRadius(dimenDp(R.dimen.tv_card_radius));
            if (pUrl != null) { poster.setTag(pUrl); }
            content.addView(poster);
            if (pUrl != null) {
                new Handler(Looper.getMainLooper()).post(() ->
                        SimpleImageLoader.load(pUrl, poster, apiManager.getClient()));
            }
            content.addView(makeSpacer(12));

            buildDetailContent(content, item, info, epTitle, series, epNum,
                    makePosterUrl(posterPath, 1200), false);

            moviesContainer.addView(content);
        }
    }

    /** 构建详情页的核心内容（元数据、播放按钮、剧集列表） */
    private void buildDetailContent(LinearLayout content, PlayListItem item, PlayInfoResponse info,
                                     String epTitle, String series, int epNum, String pUrl,
                                     boolean heroMode) {
        String typeStr = info.type != null ? info.type : item.type;
        int runtime = info.item != null ? info.item.runtime : item.runtime;

        // 评分（直接取 PlayListItem 的 vote_average，保留一位小数）
        String voteRaw = item.voteAverage;
        Log.d("Detail", "vote_average from item=" + voteRaw
                + " from info=" + (info.item != null ? info.item.voteAverage : "null"));
        String voteLabel = null;
        if (voteRaw != null && !voteRaw.isEmpty() && !voteRaw.equals("0") && !voteRaw.equals("0.0")) {
            try {
                float v = Float.parseFloat(voteRaw);
                // vote_average 是 0~10 分
                if (v > 0) voteLabel = String.format("%.1f", v);
            } catch (NumberFormatException ignored) {}
        }

        // 日期/时长单一来源（hero 元信息行与竖屏日志串共用取数规则，去重）
        String mDate = info.item != null && info.item.releaseDate != null
                ? info.item.releaseDate : (info.item != null ? info.item.airDate : null);
        long durSec = info.item != null && info.item.duration > 0 ? info.item.duration
                : (runtime > 0 ? runtime * 60L : item.duration);

        LinearLayout infoCol = buildDetailMetaCard(content, item, info, epTitle, series, epNum,
                typeStr, durSec, voteLabel, mDate, heroMode);

        // 文件夹语境 → 子文件列表（严格 Directory/Folder；TV 聚合项不走这里）
        final boolean strictFolder = item.guid != null && !item.guid.isEmpty()
                && ("Directory".equals(item.type) || "Folder".equals(item.type));
        if (strictFolder) {
            content.addView(makeSpacer(16));
            loadFolderChildren(content, item, info);
        } else if (item.guid != null && !item.guid.isEmpty() && hasSeriesContext(typeStr, info)) {
            // 剧集语境 → 选集区上移：进详情先看到可播内容，简介/媒体信息后置
            content.addView(makeSpacer(16));
            loadSeasons(content, item.guid, item, info.ts > 0 ? info.ts : (item.ts > 0 ? item.ts : 0));
        }

        // 简介卡片（限制最大高度，防过长遮挡播放按钮）
        // 媒体信息：只对携带具体 media_guid 的单项（电影/视频/单集）成立；TV 聚合项 media_guid 为空自然跳过
        // 先于简介/双栏布局构建，否则双栏判断时 infoCol 仍为 null
        if (info.mediaGuid != null && !info.mediaGuid.isEmpty()) {
            infoCol = new LinearLayout(this);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            loadMediaSpecCard(infoCol, info.mediaGuid);
        }
        String overview = info.item != null && info.item.overview != null
                ? info.item.overview : item.overview;
        if (overview != null && !overview.isEmpty()) {
            LinearLayout overviewCard = new LinearLayout(this);
            overviewCard.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            overviewCard.setOrientation(LinearLayout.VERTICAL);
            overviewCard.setBackgroundResource(R.drawable.bg_card);
            overviewCard.setTag("overview_section");
            overviewCard.setPadding(16, 16, 16, 16);

            TextView ovLabel = new TextView(this);
            ovLabel.setText("简介");
            ovLabel.setTextColor(c(R.color.text_hint));
            ovLabel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
            overviewCard.addView(ovLabel);

            androidx.core.widget.NestedScrollView ovScroll = new androidx.core.widget.NestedScrollView(this);
            ovScroll.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, heroMode
                            ? ViewGroup.LayoutParams.MATCH_PARENT : 300));
            ovScroll.setFocusable(true);
            ovScroll.setFocusableInTouchMode(true);
            ovScroll.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
            bindFocusColor(ovScroll, c(R.color.bg_chip_focus), c(R.color.transparent), false);
            TextView ov = new TextView(this);
            ov.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            ov.setPadding(0, 6, 0, 0);
            ov.setText(overview);
            ov.setTextColor(c(R.color.text_secondary));
            ov.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
            ov.setLineSpacing(6, 1);
            if (heroMode) {
                // 横屏：限行长（CJK 阅读 measure ≤40 字）+ 4 行 clamp + 就地真展开（不再定高裁断）
                ov.setMaxEms(40);
                ov.setMaxLines(4);
                ov.setEllipsize(TextUtils.TruncateAt.END);
                overviewCard.addView(ov);
                TextView expand = new TextView(this);
                expand.setText("展开 ▾");
                expand.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
                expand.setTextColor(c(R.color.colorPrimary));
                expand.setPadding(0, dp(6), 0, 0);
                expand.setFocusable(true);
                expand.setFocusableInTouchMode(true);
                final boolean[] expanded = {false};
                expand.setOnClickListener(v -> {
                    expanded[0] = !expanded[0];
                    ov.setMaxLines(expanded[0] ? Integer.MAX_VALUE : 4);
                    expand.setText(expanded[0] ? "收起 ▴" : "展开 ▾");
                });
                overviewCard.addView(expand);
                // 只有真被裁断时才显示“展开”——没裁断却给个展开键是骗人的
                ov.post(() -> {
                    if (!expanded[0]) expand.setVisibility(isEllipsized(ov) ? View.VISIBLE : View.GONE);
                });
            } else {
                ovScroll.addView(ov);
                overviewCard.addView(ovScroll);
            }
            if (heroMode && infoCol != null) {
                LinearLayout rowH = new LinearLayout(this);
                rowH.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                rowH.setOrientation(LinearLayout.HORIZONTAL);
                overviewCard.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 3));
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 2);
                ilp.setMargins(dp(12), 0, 0, 0);
                infoCol.setLayoutParams(ilp);
                rowH.addView(overviewCard);
                rowH.addView(infoCol);
                content.addView(rowH);
                content.addView(makeSpacer(12));
            } else {
                content.addView(overviewCard);
                content.addView(makeSpacer(12));
                if (infoCol != null && infoCol.getChildCount() > 0) {
                    content.addView(infoCol);
                    content.addView(makeSpacer(12));
                }
            }
        }

        if (infoCol != null && infoCol.getParent() == null && infoCol.getChildCount() > 0) {
            content.addView(infoCol);
            content.addView(makeSpacer(12));
        }

        // 播放时间优先用 play/info 接口返回的 ts
        final String pGuid = item.guid;
        final String pTitle = item.title;
        final String pTV = info.item != null && info.item.tvTitle != null ? info.item.tvTitle : "";
        final String pPoster = item.poster;
        final String pCat = item.getCategoryLabel();
        final long pTs = info.ts > 0 ? info.ts : (item.ts > 0 ? item.ts : 0);
        // 总时长优先用 play/info 接口的 duration，其次是 runtime 转秒、item.duration
        long rawDur = info.item != null && info.item.duration > 0 ? info.item.duration : 0;
        if (rawDur <= 0 && info.item != null && info.item.runtime > 0) rawDur = info.item.runtime * 60L;
        if (rawDur <= 0) rawDur = item.duration;
        final long pDur = rawDur;

        final int pEp = item.episodeNumber;
        final int progressPct = pDur > 0 ? Math.max(0, Math.min(100, (int)(pTs * 100 / pDur))) : 0;
        final String pParentGuid = info.parentGuid != null && !info.parentGuid.isEmpty() ? info.parentGuid : item.parentGuid;

        Log.d("Detail", "pParentGuid=" + pParentGuid + " info.parentGuid=" + (info.parentGuid != null ? info.parentGuid : "null") + " item.parentGuid=" + (item.parentGuid != null ? item.parentGuid : "null"));
        Log.d("Detail", "继续播放: info.ts=" + info.ts + " pTs=" + pTs
                + " info.item.duration=" + (info.item != null ? info.item.duration : "null")
                + " info.item.runtime=" + (info.item != null ? info.item.runtime : "null")
                + " item.duration=" + item.duration + " → pDur=" + pDur + " pTs=" + pTs);

        buildDetailPlayButton(content, item, pGuid, pTitle, pTV, pPoster, pCat, pEp,
                pTs, pDur, progressPct, pParentGuid, strictFolder, heroMode);
        // 文件夹语境 → 子文件列表可选区（契约：文件夹不走选集区，走子内容区；判定用条目自身类型，
        // 因为 play/info 对文件夹 guid 会返回首个子项的 type）
    }

    /** 详情页主行动按钮：heroMode 下主行动已钉在 hero 内，此处只渲染竖屏的全宽大按钮。
     *  strictFolder 语境下点击时回填播放列表，保证文件夹内"播放"仍按当前排序起播。 */
    private void buildDetailPlayButton(LinearLayout content, PlayListItem item,
                                       String pGuid, String pTitle, String pTV, String pPoster, String pCat,
                                       int pEp, long pTs, long pDur, int progressPct, String pParentGuid,
                                       boolean strictFolder, boolean heroMode) {
        // 播放按钮（自适应高度）
        FrameLayout playFrame = new FrameLayout(this);
        playFrame.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        playFrame.setMinimumHeight(dp(56));

        // 播放按钮：heroMode 下主行动已钉在 hero 内，这里不再重复一个全宽大按钮（一套页面一种主行动）
        if (!heroMode) {
        // 圆角背景（进度条用两层：蓝色 + 灰色）
        if (!heroMode && progressPct > 0) {
            LinearLayout progressLayer = new LinearLayout(this);
            progressLayer.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            progressLayer.setOrientation(LinearLayout.HORIZONTAL);
            progressLayer.setWeightSum(100);

            // 圆角裁剪：用 GradientDrawable 做背景
            float r = 28 * getResources().getDisplayMetrics().density;
            android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
            gd.setCornerRadii(new float[]{r, r, r, r, r, r, r, r});
            gd.setColor(c(R.color.bg_button_normal));
            progressLayer.setBackgroundDrawable(gd);

            View fill = new View(HomeActivity.this);
            fill.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, progressPct));
            android.graphics.drawable.GradientDrawable fillGd = new android.graphics.drawable.GradientDrawable();
            fillGd.setCornerRadii(new float[]{r, r, 0, 0, 0, 0, r, r});
            fillGd.setColor(accentColor());
            fill.setBackgroundDrawable(fillGd);
            progressLayer.addView(fill);

            View rest = new View(HomeActivity.this);
            rest.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 100 - progressPct));
            rest.setBackgroundColor(c(R.color.transparent)); // 透明
            progressLayer.addView(rest);

            playFrame.addView(progressLayer);
        } else {
            playFrame.setBackgroundResource(heroMode ? R.drawable.bg_play_white : R.drawable.bg_play_pill);
        }

        // 按钮本身（透明背景）
        Button playBtn = new Button(this);
        playBtn.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        playBtn.setBackgroundDrawable(null);
        playBtn.setFocusable(true);
        playBtn.setGravity(Gravity.CENTER);
        playBtn.setTextColor(heroMode ? c(R.color.text_on_bright) : c(R.color.text_white));
        bindFocusColor(playBtn, c(R.color.bg_chip_focus), c(R.color.transparent), false);
        if (pTs > 0) {
            playBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
            playBtn.setText("继续播放\n" + formatDuration(pTs) + " / " + formatDuration(pDur));
        } else {
            playBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
            playBtn.setText("播放");
        }

        playBtn.setOnClickListener(v -> {
            Object tag = playBtn.getTag();
            long finalDur = tag instanceof Long ? (Long) tag : pDur;
            if (strictFolder) pendingFolderPlaylist = sortedFolderRows();
            launchPlayer(pGuid, pTitle, pTV, pEp, pPoster, pCat, pTs, finalDur, pParentGuid, item.type);
        });
        playFrame.addView(playBtn);
        content.addView(playFrame);
        }
    }

    /** 详情页元信息区：横屏走 chip 行（hero 已承载标题/评分/年份），竖屏走单串 metaCard。
     *  返回 infoCol（横屏时为 null 或空容器，由调用方决定是否追加）。 */
    private LinearLayout buildDetailMetaCard(LinearLayout content, PlayListItem item, PlayInfoResponse info,
                                             String epTitle, String series, int epNum,
                                                 String typeStr, long durSec, String voteLabel,
                                                 String mDate, boolean heroMode) {
        LinearLayout infoCol = null;
        if (heroMode) {
            // 横屏：标题/评分/年份/类型/时长已在 hero 元信息行，这里只补剧集语境 + 技术徽章
            LinearLayout chipRow = new LinearLayout(this);
            chipRow.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            if (info.item != null) {
                // 单季剧的 tv_title 与 parent_title 常为同一字符串（实测「贞观之治」两者都是剧名），
                // 去重后再渲染，否则 chip 行出现两枚相同徽章
                java.util.LinkedHashSet<String> seriesChips = new java.util.LinkedHashSet<String>();
                if (info.item.tvTitle != null && !info.item.tvTitle.trim().isEmpty())
                    seriesChips.add(info.item.tvTitle.trim());
                if (info.item.parentTitle != null && !info.item.parentTitle.trim().isEmpty())
                    seriesChips.add(info.item.parentTitle.trim());
                for (String s : seriesChips) chipRow.addView(makeInfoChip(s));
                if (info.item.episodeNumber > 0)
                    chipRow.addView(makeInfoChip("第 " + info.item.episodeNumber + " 集"));
            }
            if (info.item != null && info.item.productionCountries != null && !info.item.productionCountries.isEmpty()) {
                StringBuilder cs = new StringBuilder();
                for (String code : info.item.productionCountries) {
                    String zh = COUNTRY_ZH.get(code == null ? "" : code.trim().toLowerCase(java.util.Locale.US));
                    if (zh == null) zh = code;
                    if (cs.length() > 0) cs.append("/");
                    cs.append(zh);
                }
                if (cs.length() > 0) chipRow.addView(makeInfoChip(cs.toString()));
            }
            if (info.item != null && info.item.mediaStream != null) {
                // 每类只取首个徽章（与旧日志串取数一致），保证 chip 行单行不溢出
                if (info.item.mediaStream.resolutions != null && !info.item.mediaStream.resolutions.isEmpty())
                    chipRow.addView(makeInfoChip(info.item.mediaStream.resolutions.get(0)));
                if (info.item.mediaStream.audioType != null && !info.item.mediaStream.audioType.isEmpty())
                    chipRow.addView(makeInfoChip(info.item.mediaStream.audioType.get(0)));
                if (info.item.mediaStream.colorRangeType != null && !info.item.mediaStream.colorRangeType.isEmpty())
                    chipRow.addView(makeInfoChip(info.item.mediaStream.colorRangeType.get(0)));
            }
            // chips 保持横排：hero 下套滚动行整宽展示，不挤右栏
            if (chipRow.getChildCount() > 0) {
                chipRow.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                android.widget.HorizontalScrollView chipScroll =
                        new android.widget.HorizontalScrollView(this);
                chipScroll.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                chipScroll.setHorizontalScrollBarEnabled(false);
                chipScroll.addView(chipRow);
                content.addView(chipScroll);
                content.addView(makeSpacer(12));
            }
        } else {
            // 竖屏（手机兜底）：保留标题 + 单串元信息卡
            LinearLayout metaCard = new LinearLayout(this);
            metaCard.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            metaCard.setOrientation(LinearLayout.VERTICAL);
            metaCard.setBackgroundResource(R.drawable.bg_card);
            metaCard.setPadding(16, 16, 16, 16);

            String bigTitle = detailTitle(item, info, epTitle, series, epNum);
            TextView titleBig = new TextView(this);
            titleBig.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            titleBig.setText(bigTitle);
            titleBig.setTextColor(c(R.color.text_primary));
            titleBig.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_headline_large));
            titleBig.setTypeface(Typeface.DEFAULT_BOLD);
            metaCard.addView(titleBig);

            TextView meta = new TextView(this);
            meta.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            meta.setPadding(0, 8, 0, 0);
            StringBuilder mt = new StringBuilder(categoryZh(typeStr));
            if (info.item != null) {
                if (info.item.tvTitle != null && !info.item.tvTitle.isEmpty()) mt.append("  ").append(info.item.tvTitle);
                if (info.item.parentTitle != null && !info.item.parentTitle.isEmpty()) mt.append("  ").append(info.item.parentTitle);
                if (info.item.episodeNumber > 0) mt.append("  第").append(info.item.episodeNumber).append("集");
            }
            if (durSec > 0) mt.append("  ·  ").append(formatDuration(durSec));
            if (voteLabel != null) mt.append("  ·  ⭐").append(voteLabel);
            if (info.item != null && info.item.mediaStream != null) {
                if (info.item.mediaStream.resolutions != null && !info.item.mediaStream.resolutions.isEmpty())
                    mt.append("  ·  ").append(info.item.mediaStream.resolutions.get(0));
                if (info.item.mediaStream.audioType != null && !info.item.mediaStream.audioType.isEmpty())
                    mt.append("  ·  ").append(info.item.mediaStream.audioType.get(0));
            }
            if (mDate != null && !mDate.isEmpty()) mt.append("  ·  ").append(mDate);
            meta.setText(mt.toString());
            meta.setTextColor(c(R.color.text_secondary));
            meta.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
            metaCard.addView(meta);

        content.addView(metaCard);
        content.addView(makeSpacer(12));
        }

        return infoCol;
    }

    /** 文件夹详情：文件列表（默认列表视图 + 按名升序），带排序与视图切换；
     *  子项 = play/info 解析项 + parent_guid 子项去重（单文件文件夹解析项即列表） */
    private void loadFolderChildren(final LinearLayout content, final PlayListItem folder,
                                    final PlayInfoResponse info) {
        TextView h = new TextView(this);
        h.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        h.setPadding(0, 14, 0, 14);
        h.setText("文件列表");
        h.setTextColor(c(R.color.text_primary));
        h.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_title_large));
        h.setTypeface(medium());
        content.addView(h);

        final String[] colLabels = { "名称", "时长" };
        final String[] ordLabels = { "升序", "降序" };
        final String[] viewLabels = { "列表", "网状" };
        LinearLayout ctrl = new LinearLayout(this);
        ctrl.setOrientation(LinearLayout.HORIZONTAL);
        ctrl.setGravity(Gravity.CENTER_VERTICAL);
        ctrl.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final Button sortBtn = makeCtrlButton(ctrl, 0);
        sortBtn.setText(colLabels[folderSortCol] + "·" + ordLabels[folderSortOrder] + " ▾");
        sortBtn.setOnClickListener(v -> showOptionDialog("排序方式", colLabels, folderSortCol, idx -> {
            folderSortCol = idx;
            sortBtn.setText(colLabels[folderSortCol] + "·" + ordLabels[folderSortOrder] + " ▾");
            renderFolderBody();
        }));
        final Button ordBtn = makeCtrlButton(ctrl, 1);
        ordBtn.setText(ordLabels[folderSortOrder] + " ▾");
        ordBtn.setOnClickListener(v -> showOptionDialog("顺序", ordLabels, folderSortOrder, idx -> {
            folderSortOrder = idx;
            ordBtn.setText(ordLabels[folderSortOrder] + " ▾");
            renderFolderBody();
        }));
        final Button viewBtn = makeCtrlButton(ctrl, 2);
        viewBtn.setText(viewLabels[folderViewMode] + " ▾");
        viewBtn.setOnClickListener(v -> showOptionDialog("视图", viewLabels, folderViewMode, idx -> {
            folderViewMode = idx;
            viewBtn.setText(viewLabels[folderViewMode] + " ▾");
            renderFolderBody();
        }));
        content.addView(ctrl);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(body);
        folderBody = body;
        allowFocusOverflow(folderBody);

        final List<PlayListItem> base = new ArrayList<>();
        if (info != null && info.item != null && info.item.guid != null) {
            PlayListItem resolved = new PlayListItem();
            resolved.guid = info.item.guid;
            resolved.title = info.item.title;
            resolved.tvTitle = info.item.tvTitle;
            resolved.poster = info.item.poster;
            resolved.type = info.type != null ? info.type : "Video";
            base.add(resolved);
        }
        if (folderChildren != null && folder.guid.equals(folderChildrenGuid)) {
            renderFolderBody();   // 缓存命中：按当前排序/视图直渲
            return;
        }
        folderChildrenGuid = folder.guid;
        // 子节点键是 parent_guid（服务端契约：ancestor_guid 仅库根可用）；形状同探针：仅 parent_guid + page_size
        java.util.Map<String, Object> req = new java.util.HashMap<>();
        req.put("parent_guid", folder.guid);
        req.put("page_size", 10000);
        apiManager.getApi().getItemListRaw(req)
                .enqueue(new Callback<ApiResponse<ItemListResponse>>() {
                    @Override
                    public void onResponse(Call<ApiResponse<ItemListResponse>> call,
                                           Response<ApiResponse<ItemListResponse>> response) {
                        List<PlayListItem> rows = new ArrayList<>(base);
                        List<PlayListItem> children = (response.body() != null && response.body().data != null)
                                ? response.body().data.list : null;
                        if (children != null) {
                            for (PlayListItem child : children) {
                                boolean dup = false;
                                for (PlayListItem r : rows) {
                                    if (child.guid != null && child.guid.equals(r.guid)) { dup = true; break; }
                                }
                                if (!dup) rows.add(child);
                            }
                        }
                        folderChildren = rows;
                        renderFolderBody();
                    }

                    @Override
                    public void onFailure(Call<ApiResponse<ItemListResponse>> call, Throwable t) {
                        Log.w("Folder", "子项加载失败: " + t.getMessage());
                        // 子项是文件夹详情页的唯一内容，失败必须可见，否则只剩一个解析项像"空文件夹"
                        Toast.makeText(HomeActivity.this, "文件列表加载失败", Toast.LENGTH_SHORT).show();
                    }
                });
    }

    private Button makeCtrlButton(LinearLayout ctrl, int marginIndex) {
        Button b = new Button(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        lp.setMargins(marginIndex == 0 ? 0 : dp(8), 0, dp(8), 0);
        b.setLayoutParams(lp);
        b.setBackgroundResource(R.drawable.bg_input);
        b.setTextColor(c(R.color.text_secondary));
        b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        b.setPadding(24, 0, 24, 0);
        b.setFocusable(true);
        ctrl.addView(b);
        return b;
    }

    /** 按当前排序设置对文件夹子项排序（默认按名升序） */
    private List<PlayListItem> sortedFolderRows() {
        List<PlayListItem> rows = new ArrayList<>(folderChildren != null ? folderChildren : new ArrayList<PlayListItem>());
        java.util.Collections.sort(rows, (a, b) -> {
            int v;
            if (folderSortCol == 0) {
                String ta = a.title == null ? "" : a.title;
                String tb = b.title == null ? "" : b.title;
                v = ta.compareTo(tb);
            } else {
                v = Long.compare(a.duration, b.duration);
            }
            return folderSortOrder == 0 ? v : -v;
        });
        return rows;
    }

    private void renderFolderBody() {
        if (folderBody == null || folderChildren == null) return;
        folderBody.removeAllViews();
        List<PlayListItem> rows = sortedFolderRows();
        if (rows.isEmpty()) {
            folderBody.addView(makeEmptyState("文件夹为空", "该文件夹下还没有视频文件"));
            return;
        }
        if (folderViewMode == 0) {
            for (PlayListItem child : rows) folderBody.addView(makeFileRow(child));
        } else {
            int cols = 6;
            for (int i = 0; i < rows.size(); i += cols) {
                LinearLayout row = new LinearLayout(this);
                row.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int c = 0; c < cols; c++) {
                    int idx = i + c;
                    if (idx < rows.size()) {
                        final PlayListItem child = rows.get(idx);
                        View card = makeItemCard(child);
                        card.setOnClickListener(v -> onFolderChildClick(child));
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                        lp.setMargins(dp(6), dp(6), dp(6), dp(6));
                        card.setLayoutParams(lp);
                        row.addView(card);
                    } else {
                        View spacer = new View(this);
                        spacer.setLayoutParams(new LinearLayout.LayoutParams(
                                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                        row.addView(spacer);
                    }
                }
                folderBody.addView(row);
            }
        }
        new Handler(Looper.getMainLooper()).post(() -> loadImagesLazily(folderBody, 0));
    }

    /** 列表视图行：海报缩略 + 标题 + 元信息，点击顺序播放 */
    private View makeFileRow(PlayListItem child) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackgroundResource(R.drawable.bg_media_card);
        focusScale(row);
        row.setPadding(dp(12), dp(10), dp(16), dp(10));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(true);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, 0, 0, dp(6));
        row.setLayoutParams(rlp);
        RoundedImageView iv = new RoundedImageView(this);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(66)));
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setCornerRadius(dimenDp(R.dimen.tv_card_radius));
        iv.setBackgroundResource(R.drawable.bg_poster_placeholder);
        String u = makePosterUrl(child.getPosterPath());
        if (u != null) iv.setTag(u);
        row.addView(iv);
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams txlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        txlp.setMargins(dp(14), 0, 0, 0);
        tx.setLayoutParams(txlp);
        TextView t = new TextView(this);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setText(child.title != null ? child.title : "未知");
        t.setTextColor(c(R.color.text_primary));
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        tx.addView(t);
        StringBuilder mb = new StringBuilder(categoryZh(child.type));
        if (child.duration > 0) mb.append(" · ").append(formatDuration(child.duration));
        TextView m = new TextView(this);
        m.setText(mb.toString());
        m.setTextColor(c(R.color.text_secondary));
        m.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        tx.addView(m);
        row.addView(tx);
        row.setOnClickListener(v -> playFromFolder(child));
        return row;
    }

    /** 顺序播放入口：注入当前排序序作为播放列表，播完自动下一项 */
    private void playFromFolder(PlayListItem child) {
        pendingFolderPlaylist = sortedFolderRows();
        launchPlayer(child.guid, child.title,
                child.tvTitle != null ? child.tvTitle : "",
                child.episodeNumber, child.poster, child.getCategoryLabel(),
                child.ts, child.duration, child.parentGuid, child.type);
    }

    /** 子项点击：文件夹递归进详情，可播放项直接起播 */
    private void onFolderChildClick(PlayListItem child) {
        if (child.isFolder()) {
            showDetail(child);
        } else {
            playFromFolder(child);
        }
    }

    /** 加载季列表（season/list），渲染为季 pill 切换行；点击某季进入该季剧集页（EPISODES 帧） */
    private void loadSeasons(final LinearLayout content, final String itemGuid, final PlayListItem item,
                              final long pTs) {
        TextView h = new TextView(this);
        h.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        h.setPadding(0, 14, 0, 14);
        h.setText("选择剧集");
        h.setTag("episodes_section");
        h.setTextColor(c(R.color.text_primary));
        h.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_title_large));
        h.setTypeface(medium());
        content.addView(h);

        // 季 pill 占位容器：异步回调只填占位，避免追加到 content 末尾（选集跑到页底）
        final LinearLayout pillHost = new LinearLayout(this);
        pillHost.setOrientation(LinearLayout.HORIZONTAL);
        pillHost.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        android.widget.HorizontalScrollView pillScroll = new android.widget.HorizontalScrollView(this);
        pillScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        pillScroll.setHorizontalScrollBarEnabled(false);
        pillScroll.setPadding(0, 0, dp(24), 0);
        pillScroll.addView(pillHost);
        content.addView(pillScroll);

        apiManager.getApi().getSeasonList(itemGuid).enqueue(new Callback<ApiResponse<List<PlayListItem>>>() {
            @Override
            public void onResponse(Call<ApiResponse<List<PlayListItem>>> call,
                                   Response<ApiResponse<List<PlayListItem>>> response) {
                if (!response.isSuccessful() || response.body() == null || response.body().code != 0
                        || response.body().data == null || response.body().data.isEmpty()) return;
                List<PlayListItem> seasons = response.body().data;

                // 季 pill 切换行（Apple tvOS 式）：当前高亮，点击进该季剧集页。
                // 不用 HorizontalScrollView 包裹——实测 HSV 会吞掉子 View 的 touch click（焦点能进、点击不触发）
                LinearLayout pills = new LinearLayout(HomeActivity.this);
                pills.setOrientation(LinearLayout.HORIZONTAL);
                int curSeason = item.seasonNumber > 0 ? item.seasonNumber : -1;
                for (final PlayListItem season : seasons) {
                    final int sn = season.seasonNumber > 0 ? season.seasonNumber : 1;
                    Button p = new Button(HomeActivity.this);
                    p.setText("第 " + sn + " 季"
                            + (season.localNumberOfEpisodes > 0 ? " · " + season.localNumberOfEpisodes + "集" : ""));
                    p.setAllCaps(false);
                    p.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
                    p.setTextColor(sn == curSeason ? c(R.color.colorPrimary) : c(R.color.text_primary));
                    p.setBackgroundResource(R.drawable.bg_chip);
                    p.setFocusable(true);
                    p.setFocusableInTouchMode(true);
                    p.setMinWidth(0); p.setMinHeight(0);
                    p.setPadding(dp(20), 0, dp(20), 0);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
                    lp.setMargins(0, 0, dp(10), 0);
                    p.setLayoutParams(lp);
                    p.setOnClickListener(v -> navigateEpisodesFetch(season.guid, sn, item));
                    pills.addView(p);
                }
                pillHost.addView(pills);
            }
            @Override
            public void onFailure(Call<ApiResponse<List<PlayListItem>>> call, Throwable t) {
                Log.w("Detail", "季列表加载失败: " + t.getMessage());
                Toast.makeText(HomeActivity.this, "剧集季列表加载失败", Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** 进入某季剧集页（异步取数） */
    private void navigateEpisodesFetch(String seasonGuid, int seasonNumber, PlayListItem original) {
        NavFrame f = new NavFrame(NAV_EPISODES);
        f.seasonGuid = seasonGuid; f.seasonNumber = seasonNumber; f.item = original;
        navStack.push(f);
        loadEpisodesForSeason(seasonGuid, seasonNumber, original, f);
    }

    /** 加载某季的剧集列表（列表已加载时走 showEpisodes；这里处理未缓存的帧重绘） */
    private void loadEpisodesForSeason(String seasonGuid, int seasonNumber, PlayListItem original, NavFrame frame) {
        moviesContainer.removeAllViews();
        // 标题
        TextView h = new TextView(this);
        h.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 78));
        h.setGravity(Gravity.CENTER);
        h.setText("第 " + seasonNumber + " 季");
        h.setTextColor(c(R.color.text_primary));
        h.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_title_large));
        h.setTypeface(medium());
        moviesContainer.addView(h);
        moviesContainer.addView(makeSpacer(8));

        apiManager.getApi().getEpisodeList(seasonGuid).enqueue(new Callback<ApiResponse<List<PlayListItem>>>() {
            @Override
            public void onResponse(Call<ApiResponse<List<PlayListItem>>> call,
                                   Response<ApiResponse<List<PlayListItem>>> response) {
                if (!response.isSuccessful() || response.body() == null || response.body().code != 0
                        || response.body().data == null || response.body().data.isEmpty()) return;
                if (navStack.peek() != frame) return;   // 用户已离开该页，不再回填
                frame.list = response.body().data;
                for (PlayListItem ep : response.body().data) {
                    moviesContainer.addView(makeEpisodeItem(ep, ep.guid.equals(original.guid)));
                    moviesContainer.addView(makeSpacer(8));
                }
            }
            @Override
            public void onFailure(Call<ApiResponse<List<PlayListItem>>> call, Throwable t) {
                Log.w("Episodes", "剧集列表加载失败: " + t.getMessage());
                if (navStack.peek() != frame) return;   // 用户已离开该页，不再回填
                // 容器已清空且标题仍在，失败不给出口会让页面停在"第 N 季"的空壳上
                moviesContainer.addView(makeEmptyState("剧集加载失败", "请返回重试"));
            }
        });
    }

    /** 显示某季剧集（EPISODES 帧的缓存重绘也走这里） */
    private void showEpisodes(List<PlayListItem> eps, int sn, PlayListItem original) {
        moviesContainer.removeAllViews();

        // 标题
        TextView h = new TextView(this);
        h.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 78));
        h.setGravity(Gravity.CENTER);
        h.setText("第 " + sn + " 季");
        h.setTextColor(c(R.color.text_primary)); h.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_title_large));
        h.setTypeface(medium());
        moviesContainer.addView(h);
        moviesContainer.addView(makeSpacer(8));

        for (PlayListItem ep : eps) {
            moviesContainer.addView(makeEpisodeItem(ep, ep.guid.equals(original.guid)));
            moviesContainer.addView(makeSpacer(8));
        }
    }

    /** 剧集条目卡片 */

    private View makeEpisodeItem(PlayListItem ep, boolean isCurrent) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setBackgroundResource(R.drawable.bg_media_card);
        focusScale(card);
        card.setPadding(16, 18, 16, 18);
        card.setFocusable(true);
        card.setMinimumHeight(72);

        final String eg = ep.guid;
        final String et = ep.title;
        final String eTV = ep.tvTitle != null ? ep.tvTitle : "";
        final int eEp = ep.episodeNumber;
        final String epPo = ep.poster;
        final String epCa = ep.getCategoryLabel();
        final long epTs = ep.ts > 0 ? ep.ts : 0;
        final long epDu = ep.duration;
        final String epPG = ep.parentGuid;

        card.setOnClickListener(v -> launchPlayer(eg, et, eTV, eEp, epPo, epCa, epTs, epDu, epPG));

        LinearLayout infoCol = new LinearLayout(this);
        infoCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        infoCol.setOrientation(LinearLayout.HORIZONTAL);
        infoCol.setGravity(Gravity.CENTER_VERTICAL);

        TextView epNum = new TextView(this);
        epNum.setLayoutParams(new LinearLayout.LayoutParams(130, ViewGroup.LayoutParams.WRAP_CONTENT));
        epNum.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        epNum.setTextColor(isCurrent ? c(R.color.text_accent) : c(R.color.text_secondary));
        epNum.setText("EP" + (ep.episodeNumber > 0 ? ep.episodeNumber : "?"));
        infoCol.addView(epNum);

        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        rightCol.setOrientation(LinearLayout.HORIZONTAL);
        rightCol.setGravity(Gravity.CENTER_VERTICAL);

        TextView epTitle = new TextView(this);
        epTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        epTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        epTitle.setTextColor(isCurrent ? c(R.color.text_accent) : c(R.color.text_primary));
        epTitle.setSingleLine(true);
        epTitle.setEllipsize(TextUtils.TruncateAt.END);
        StringBuilder titleText = new StringBuilder();
        titleText.append(ep.title != null ? ep.title : "未知");
        if (ep.duration > 0) titleText.append("  ").append(formatDuration(ep.duration));
        if (ep.watched == 1) titleText.append("  ✓");
        epTitle.setText(titleText.toString());
        rightCol.addView(epTitle);

        infoCol.addView(rightCol);
        card.addView(infoCol);

        if (isCurrent) {
            TextView badge = new TextView(this);
            badge.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            badge.setGravity(Gravity.CENTER);
            badge.setText("当前");
            badge.setTextColor(c(R.color.text_accent));
            badge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
            badge.setPadding(8, 0, 0, 8);
            card.addView(badge);
        } else {
            Button playEp = new Button(this);
            playEp.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, 76));
            playEp.setBackgroundResource(R.drawable.bg_btn_primary);
            playEp.setText("播放");
            playEp.setTextColor(c(R.color.text_primary));
            playEp.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
            playEp.setFocusable(true);
            playEp.setPadding(14, 0, 14, 0);
            playEp.setOnClickListener(v -> launchPlayer(eg, et, eTV, eEp, epPo, epCa, epTs, epDu, epPG));
            card.addView(playEp);
        }
        return card;
    }


    // ==================== 媒体库 Tab ====================


    private void loadMediaLibraries() {
        isSearching = false;
        etSearch.setVisibility(View.VISIBLE);
        clearContainer(libraryContainer, tvLibraryLoading, tvLibraryEmpty);
        tvLibraryLoading.setVisibility(View.VISIBLE);

        final int[] retryCount = {1};
        apiManager.getApi().getMediaDbList().enqueue(new Callback<ApiResponse<List<MediaDbItem>>>() {
            @Override
            public void onResponse(Call<ApiResponse<List<MediaDbItem>>> call,
                                   Response<ApiResponse<List<MediaDbItem>>> response) {
                tvLibraryLoading.setVisibility(View.GONE);
                // Auth Failed 时重试一次
                if (response.body() != null && response.body().code == -2 && retryCount[0] > 0) {
                    retryCount[0]--;
                    Log.d("Home", "Auth Failed，重试中...");
                    call.clone().enqueue(this);
                    return;
                }
                if (response.isSuccessful() && response.body() != null && response.body().code == 0
                        && response.body().data != null && !response.body().data.isEmpty()) {
                    mediaLibraries.clear();
                    List<MediaDbItem> filteredLibs = new ArrayList<>();
                    for (MediaDbItem lib : response.body().data) {
                        if (!lib.refreshDisabled) filteredLibs.add(lib);
                    }
                    mediaLibraries.addAll(filteredLibs);
                    populateLibGrid(libraryContainer, filteredLibs);
                    return;
                }
                tvLibraryEmpty.setVisibility(View.VISIBLE);
            }
            @Override
            public void onFailure(Call<ApiResponse<List<MediaDbItem>>> call, Throwable t) {
                tvLibraryLoading.setVisibility(View.GONE);
                tvLibraryEmpty.setText("加载失败: " + t.getMessage());
                tvLibraryEmpty.setVisibility(View.VISIBLE);
            }
        });
    }

    // ==================== 搜索 ====================

    private void setupSearch() {
        etSearch.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_UNSPECIFIED
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                String q = v.getText().toString().trim();
                performSearch(q);
                hideKeyboard();
                return true;
            }
            return false;
        });
    }

    private void hideKeyboard() {
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(etSearch.getWindowToken(), 0);
    }

    private void performSearch(String query) {
        if (query.isEmpty()) {
            clearSearch();
            return;
        }
        isSearching = true;
        libraryContainer.removeAllViews();
        tvLibraryLoading.setVisibility(View.VISIBLE);
        tvLibraryLoading.setText("搜索中...");

        SearchHelper.search(apiManager, query, new SearchHelper.SearchCallback() {
            @Override
            public void onResults(List<PlayListItem> results) {
                tvLibraryLoading.setVisibility(View.GONE);
                showSearchResults(results);
            }

            @Override
            public void onEmpty() {
                tvLibraryLoading.setVisibility(View.GONE);
                showSearchEmpty();
            }

            @Override
            public void onError(String msg) {
                tvLibraryLoading.setVisibility(View.GONE);
                tvLibraryEmpty.setText(msg);
                tvLibraryEmpty.setVisibility(View.VISIBLE);
            }
        });
    }

    private void showSearchResults(List<PlayListItem> results) {
        libraryContainer.removeAllViews();
        float density = getResources().getDisplayMetrics().density;
        int cols = Math.max(3, (int) (getResources().getDisplayMetrics().widthPixels / (130 * density)));
        for (int idx = 0; idx < results.size(); idx += cols) {
            LinearLayout row = new LinearLayout(this);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            row.setOrientation(LinearLayout.HORIZONTAL);
            int inRow = Math.min(cols, results.size() - idx);
            for (int c = 0; c < cols && idx + c < results.size(); c++) {
                PlayListItem item = results.get(idx + c);
                View card = makeItemCard(item);
                if (card instanceof ViewGroup) {
                    View ch = ((ViewGroup) card).getChildAt(0);
                    if (ch instanceof ImageView) {
                        int posterH = Math.min(550, (int) (getResources().getDisplayMetrics().widthPixels / cols * 1.5));
                        ch.setLayoutParams(new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, posterH));
                    }
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                lp.rightMargin = 6;
                lp.leftMargin = 6;
                card.setLayoutParams(lp);
                row.addView(card);
            }
            for (int e = inRow; e < cols; e++) {
                View spacer = new View(this);
                spacer.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
                row.addView(spacer);
            }
            libraryContainer.addView(row);
            libraryContainer.addView(makeSpacer(12));
        }
        new Handler(Looper.getMainLooper()).post(() -> loadImagesLazily(libraryContainer, 0));
    }

    /** 统一空态：字形 + 主文 + 副文 */
    private LinearLayout makeEmptyState(String title, String sub) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(16), dp(24), dp(16), dp(24));
        ImageView glyph = new ImageView(this);
        glyph.setImageResource(R.drawable.ic_empty_inbox);
        glyph.setColorFilter(c(R.color.text_hint));
        glyph.setAlpha(0.7f);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(dp(44), dp(44));
        glp.bottomMargin = dp(10);
        box.addView(glyph, glp);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(c(R.color.text_secondary));
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        box.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (sub != null && !sub.isEmpty()) {
            TextView st = new TextView(this);
            st.setText(sub);
            st.setTextColor(c(R.color.text_hint));
            st.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
            st.setPadding(0, dp(4), 0, 0);
            box.addView(st, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return box;
    }

    private void showSearchEmpty() {
        libraryContainer.removeAllViews();
        libraryContainer.addView(makeEmptyState("搜索无结果", "换个关键词试试"));
    }

    private void clearSearch() {
        if (isSearching) {
            isSearching = false;
            etSearch.setText("");
            etSearch.setVisibility(View.VISIBLE);
            loadMediaLibraries();
        }
    }

    private void populateLibGrid(LinearLayout cont, List<MediaDbItem> libs) {
        cont.removeAllViews();
        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        for (int i = 0; i < libs.size(); i++) {
            row.addView(makeLibCard(libs.get(i)));
            if (i < libs.size() - 1) {
                View sp = new View(this);
                sp.setLayoutParams(new LinearLayout.LayoutParams(dp(10), 1));
                row.addView(sp);
            }
        }
        allowFocusOverflow(hsv, row);
        hsv.addView(row);
        cont.addView(hsv);
    }


    /** 货架加载占位：海报位 + 双灰条 + shimmer，fillPreview 时被真实卡片替换 */
    private View makeSkeletonCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_media_card);
        card.setPadding(6, 6, 6, 6);
        card.setLayoutParams(new LinearLayout.LayoutParams(
                dp(104), ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout pw = new FrameLayout(this);
        pw.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(156)));
        View ph = new View(this);
        ph.setBackgroundResource(R.drawable.bg_poster_placeholder);
        pw.addView(ph);
        View shimmer = new View(this);
        shimmer.setBackgroundResource(R.drawable.bg_shimmer);
        pw.addView(shimmer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        android.view.animation.TranslateAnimation ta = new android.view.animation.TranslateAnimation(
                android.view.animation.Animation.RELATIVE_TO_SELF, -1.5f,
                android.view.animation.Animation.RELATIVE_TO_SELF, 1.5f);
        ta.setDuration(1400);
        ta.setRepeatCount(android.view.animation.Animation.INFINITE);
        shimmer.startAnimation(ta);
        card.addView(pw);

        int barColor = 0x22FFFFFF;
        for (int w : new int[]{0, 1}) {
            View bar = new View(this);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    w == 0 ? ViewGroup.LayoutParams.MATCH_PARENT : dp(60), dp(10));
            blp.setMargins(2, 8, 0, 0);
            android.graphics.drawable.GradientDrawable bd = new android.graphics.drawable.GradientDrawable();
            bd.setCornerRadius(dp(5));
            bd.setColor(barColor);
            bar.setLayoutParams(blp);
            bar.setBackground(bd);
            card.addView(bar);
        }
        return card;
    }

    /** 媒体库卡：方形 2×2 拼贴（最新加入的海报）+ 名称/类别 */
    private View makeLibCard(MediaDbItem lib) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_media_card);
        focusScale(card);
        card.setPadding(6, 6, 6, 6);
        card.setFocusable(true);
        card.setLayoutParams(new LinearLayout.LayoutParams(dp(168), ViewGroup.LayoutParams.WRAP_CONTENT));

        android.widget.GridLayout grid = new android.widget.GridLayout(this);
        grid.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(156)));
        grid.setColumnCount(2);
        grid.setRowCount(2);
        for (int i = 0; i < 4; i++) {
            RoundedImageView cell = new RoundedImageView(this);
            android.widget.GridLayout.LayoutParams lp = new android.widget.GridLayout.LayoutParams(
                    android.widget.GridLayout.spec(i / 2, 1f),
                    android.widget.GridLayout.spec(i % 2, 1f));
            lp.width = 0; lp.height = 0;
            int m = dp(2);
            lp.setMargins(m, m, m, m);
            cell.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cell.setBackgroundResource(R.drawable.bg_poster_placeholder);
            cell.setCornerRadius(dimenDp(R.dimen.tv_chip_radius));
            grid.addView(cell, lp);
        }
        card.addView(grid);
        loadLibCollage(lib, grid);

        TextView title = new TextView(this);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        title.setPadding(2, 8, 2, 0);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setText(lib.title);
        title.setTextColor(c(R.color.text_primary));
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        card.addView(title);

        TextView sub = new TextView(this);
        sub.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sub.setPadding(2, 2, 2, 4);
        sub.setMaxLines(1);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setText(lib.category != null ? lib.category : "未分类");
        sub.setTextColor(c(R.color.text_hint));
        sub.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_small));
        card.addView(sub);

        card.setOnTouchListener((v, ev) -> {
            int a = ev.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN) {
                v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(MOTION_FAST).setInterpolator(MOTION_EASE).start();
            } else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).setDuration(MOTION_FAST).setInterpolator(MOTION_EASE).start();
            }
            return false;
        });
        card.setTag(lib);
        card.setOnClickListener(v -> {
            MediaDbItem m = (MediaDbItem) card.getTag();
            navigateBrowse(m.guid, m.title, true);
        });
        attachLongPressMenu(card, () -> showLibActionMenu(lib));
        return card;
    }

    /** 库卡拼贴：create_time DESC 取最新加入的条目，前 4 个有海报的填进 2×2 格子 */
    /** 拼贴海报 URL 缓存：库 guid → 最新 4 个有海报条目的 URL（拼贴内容随库更新而变，刷新时随列表重取作废） */
    private final java.util.Map<String, String[]> collageUrlCache = new java.util.HashMap<>();

    private void loadLibCollage(MediaDbItem lib, android.widget.GridLayout grid) {
        if (lib == null || lib.guid == null) return;
        // 缓存命中：直接填图，不发网络请求——返回重建库页时拼贴瞬时呈现，消除刷新感
        String[] cachedUrls = collageUrlCache.get(lib.guid);
        if (cachedUrls != null) {
            for (int i = 0; i < cachedUrls.length && i < grid.getChildCount(); i++) {
                android.graphics.Bitmap bmp = SimpleImageLoader.getCached(cachedUrls[i]);
                if (bmp != null) ((RoundedImageView) grid.getChildAt(i)).setImageBitmap(bmp);
            }
            return;
        }
        apiManager.getApi().getItemList(ItemListRequest.browseLibrary(lib.guid))
                .enqueue(new Callback<ApiResponse<ItemListResponse>>() {
            @Override public void onResponse(Call<ApiResponse<ItemListResponse>> call, Response<ApiResponse<ItemListResponse>> response) {
                if (!response.isSuccessful() || response.body() == null || response.body().code != 0
                        || response.body().data == null || response.body().data.list == null) return;
                int slot = 0;
                String[] urls = new String[4];
                for (PlayListItem it : response.body().data.list) {
                    if (slot >= 4) break;
                    String path = it.getPosterPath();
                    if (path == null || path.isEmpty()) continue;  // 无任何海报可用，跳过取下一条
                    String url = makePosterUrl(path);
                    if (url != null && grid.getChildCount() > slot) {
                        urls[slot] = url;
                        SimpleImageLoader.load(url, (RoundedImageView) grid.getChildAt(slot),
                                apiManager.getClient());
                    }
                    slot++;
                }
                collageUrlCache.put(lib.guid, urls);
            }
            @Override
            public void onFailure(Call<ApiResponse<ItemListResponse>> call, Throwable t) {
                // 拼贴只是装饰，失败保持静默（占位底仍在，不打断浏览）
                Log.w("Library", "库拼贴加载失败: " + t.getMessage());
            }
        });
    }


    /** 语义色辅助：让动态设置的文字/背景随深浅主题切换 */
    private int c(int res) {
        return androidx.core.content.ContextCompat.getColor(this, res);
    }

    /** 设计令牌尺寸（px），用于 TextView.setTextSize(COMPLEX_UNIT_PX, ...) */
    /** 主题强调色（随种子色主题变化，勿用硬编码色值） */
    private int accentColor() {
        android.util.TypedValue tv = new android.util.TypedValue();
        if (getTheme().resolveAttribute(R.attr.colorAccent, tv, true)) return tv.data;
        return c(R.color.colorAccent);
    }

    private float dimen(int res) {
        return getResources().getDimension(res) * fontScale;
    }

    /** 节标题字重：medium 较 bold 精致、不与内容抢视觉权重（10 英尺距离靠字号不靠字重） */
    private Typeface medium() {
        Typeface t = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        return t != null ? t : Typeface.DEFAULT;
    }

    /** dp -> px */
    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    /** TV 焦点缩放：API 21+ 使用 stateListAnimator，低版本由 selector 描边承担 */
    /** 从详情/播放返回后，把焦点还给之前那张卡片 */
    private void restoreFocusIfNeeded() {
        if (!focusRestorePending || lastFocusedTag == null) return;
        View target = focusViews.get(lastFocusedTag);
        // 目标卡可能属于隐藏面板（如影视卡 vs 媒体库浏览页）：对 GONE 视图 requestFocus 会失败，
        // 焦点回落到顶部 Tab 触发“焦点即切页”，表现为进库浏览被跳回首页。不可见则不恢复，留待回面板时再恢复。
        if (target != null && target.isShown()) {
            focusRestorePending = false;
            target.post(() -> { if (target.isShown()) target.requestFocus(); });
        }
    }

    /**
     * 纵向焦点确定性契约：卡片行之间 ↓ 恒落“下一行最左卡”、↑ 恒落“本区标题按钮”（首区落 hero 播放键）。
     * 系统方向搜索在卡片与行间空隙时会兜底跳到布局序里最靠后的可聚焦节点（最右的“查看全部”），反直觉。
     */
    private void relinkVerticalFocus() {
        if (moviesContainer == null) return;
        java.util.ArrayList<View> rowViews = new java.util.ArrayList<>();
        java.util.ArrayList<View> firstCards = new java.util.ArrayList<>();
        java.util.ArrayList<View> headerBtns = new java.util.ArrayList<>();
        View pendingBtn = null;
        for (int i = 0; i < moviesContainer.getChildCount(); i++) {
            View sec = moviesContainer.getChildAt(i);
            View row = findHorizontalRow(sec);
            if (row != null) {
                View first = firstFocusableIn(row);
                if (first != null) {
                    View ownBtn = findViewAllButton(sec);   // 区块自带标题按钮（如直播频道）优先于前置标题行
                    rowViews.add(row); firstCards.add(first);
                    headerBtns.add(ownBtn != null ? ownBtn : pendingBtn);
                    pendingBtn = null;
                }
            } else {
                View va = findViewAllButton(sec);
                if (va != null) pendingBtn = va;
            }
        }
        for (int r = 0; r < rowViews.size(); r++) {
            ensureCardIds(rowViews.get(r));   // 程序化创建的 View 默认 id=NO_ID，先补发才能作纵向锚点
        }
        if (topFocusAnchor == null) {
            topFocusAnchor = new View(this);
            topFocusAnchor.setFocusable(true);
            topFocusAnchor.setId(View.generateViewId());
        }
        if (topFocusAnchor.getParent() == null)
            moviesContainer.addView(topFocusAnchor, 0, new LinearLayout.LayoutParams(
                    dp(240), 1));   // 窄左锚：从锚 ↑ 的自然搜索按 x 对齐落到「影视」tab，而非居中的媒体库
        int tabUpId = topFocusAnchor.getId();   // 顶端锚在容器内；↑ 到锚后再按一次 ↑ 自然落到 tab 影视
        int prevHeaderId = tabUpId;
        for (int r = 0; r < rowViews.size(); r++) {
            View first = firstCards.get(r);
            View header = headerBtns.get(r);
            int upId = header != null ? header.getId() : tabUpId;   // 首区(继续观看) ↑ = 顶端锚
            int downId = r + 1 < rowViews.size() ? firstCards.get(r + 1).getId() : View.NO_ID;
            setRowVerticalTargets(rowViews.get(r), upId, downId);
            if (header != null) {
                header.setNextFocusDownId(first.getId());   // 查看全部 ↓ = 本区首卡
                header.setNextFocusUpId(prevHeaderId);      // 查看全部 ↑ 逐区上溯，顶区到 tab 影视（防右列循环出不去）
            }
            prevHeaderId = header != null ? header.getId() : tabUpId;
        }
        if (!firstCards.isEmpty()) {
            if (tabMovies != null) tabMovies.setNextFocusDownId(firstCards.get(0).getId());   // tab ↓ 直达首行首卡（tab 作源，容器内目标可达）
            topFocusAnchor.setNextFocusDownId(firstCards.get(0).getId());
        }
    }

    /** 区块容器（或容器本身）内的横向卡片滚动行 */
    private View findHorizontalRow(View sec) {
        if (sec instanceof HorizontalScrollView) return sec;
        if (sec instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) sec;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findHorizontalRow(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    /** 标题行里的“查看全部”按钮（按 tag 识别，hero 播放键等其它按钮不算） */
    private View findViewAllButton(View sec) {
        if (sec instanceof Button && sec.isFocusable() && sec.getTag() instanceof String
                && ((String) sec.getTag()).startsWith("viewAll:")) return sec;
        if (sec instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) sec;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findViewAllButton(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    /** 卡片无 id 时补发唯一 id（NO_ID 会让 setNextFocusXxxId 变成空操作） */
    private void ensureCardIds(View row) {
        if (row instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) row;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c.isFocusable() && c.getId() == View.NO_ID) c.setId(View.generateViewId());
                if (c instanceof ViewGroup) ensureCardIds(c);
            }
        }
    }

    /** 行内所有可聚焦卡片统一挂纵向锚点 */
    private void setRowVerticalTargets(View row, int upId, int downId) {
        if (row instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) row;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c.isFocusable()) {
                    c.setNextFocusUpId(upId);
                    c.setNextFocusDownId(downId);
                }
                if (c instanceof ViewGroup) setRowVerticalTargets(c, upId, downId);
            }
        }
    }

    private View firstFocusableIn(View v) {
        if (v.isFocusable() && !(v instanceof HorizontalScrollView)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = firstFocusableIn(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    /** 宪法·连续性：焦点高亮色彩变化恒缓动（120ms ARGB），永不瞬移 */
    private void bindFocusColor(final View v, final int focusedColor, final int normalColor, final boolean textColor) {
        final int[] cur = {normalColor};
        v.setOnFocusChangeListener((view, has) -> {
            int to = has ? focusedColor : normalColor;
            if (cur[0] == to) return;
            android.animation.ValueAnimator va = android.animation.ValueAnimator.ofInt(cur[0], to);
            va.setEvaluator(new android.animation.ArgbEvaluator());
            va.setDuration(120);
            va.addUpdateListener(an -> {
                cur[0] = (int) an.getAnimatedValue();
                if (textColor && view instanceof TextView) ((TextView) view).setTextColor(cur[0]);
                else view.setBackgroundColor(cur[0]);
            });
            va.start();
        });
    }

    /** 文字色 + 底色同步缓动（查看全部按钮等双属性控件） */
    private void bindFocusTextAndBg(final TextView tv, final int tFocused, final int tNormal,
                                    final int bgFocused, final int bgNormal) {
        final int[] cur = {tNormal, bgNormal};
        tv.setOnFocusChangeListener((view, has) -> {
            final int toT = has ? tFocused : tNormal;
            final int toB = has ? bgFocused : bgNormal;
            if (cur[0] == toT && cur[1] == toB) return;
            final int fromT = cur[0], fromB = cur[1];
            android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(0f, 1f);
            va.setDuration(120);
            final android.animation.ArgbEvaluator ae = new android.animation.ArgbEvaluator();
            va.addUpdateListener(an -> {
                float f = (Float) an.getAnimatedValue();
                cur[0] = (int) ae.evaluate(f, fromT, toT);
                cur[1] = (int) ae.evaluate(f, fromB, toB);
                tv.setTextColor(cur[0]);
                tv.setBackgroundColor(cur[1]);
            });
            va.start();
        });
    }

    /** dimen 资源 → dp 数值（供按 dp 入参的 API 使用） */
    private float dimenDp(int dimenId) {
        return dimen(dimenId) / getResources().getDisplayMetrics().density;
    }

    private void focusScale(View v) {
        if (v == null) return;
        if (Build.VERSION.SDK_INT >= 21) {
            v.setStateListAnimator(android.animation.AnimatorInflater.loadStateListAnimator(this,
                    R.animator.focus_scale));
        }
        // API 23+ 描边走 foreground：画在内容之上，修复左缘描边被海报层盖住。
        // 必须用 StateListDrawable 做状态差分——裸 GradientDrawable 会常驻，导致非聚焦卡也带绿环。
        // 颜色用代码注入 accentColor()（XML ?attr/colorAccent 在 framework foreground 路径解析为黑色）
        if (Build.VERSION.SDK_INT >= 23) {
            android.graphics.drawable.StateListDrawable ring = new android.graphics.drawable.StateListDrawable();
            android.graphics.drawable.GradientDrawable focused = new android.graphics.drawable.GradientDrawable();
            focused.setCornerRadius(dimenDp(R.dimen.tv_card_radius));
            focused.setColor(android.graphics.Color.TRANSPARENT);
            focused.setStroke((int) (2 * getResources().getDisplayMetrics().density), accentColor());
            ring.addState(new int[]{android.R.attr.state_focused}, focused);
            ring.addState(new int[]{}, new android.graphics.drawable.GradientDrawable());   // 空基态：非聚焦不画
            v.setForeground(ring);
        }
        // 焦点反馈单一通道：缩放（stateListAnimator）+ foreground 描边。
        // outline 光晕与描边叠加会在暗背景上产生"双框"重影，弃用；
        // 若日后改走光晕规范，删 foreground 描边并恢复此处。
    }

    /**
     * 焦点放大溢出保护：卡片聚焦 scale 1.04 后上下各溢出约 4~5dp，
     * 行容器默认 clipToPadding=true 会把溢出裁在内容盒边缘，绿环上下边被切。
     * 对承载放大卡片的行/滚动容器放开裁剪（页面视口仍由 ScrollView 裁剪，不会画进导航栏）。
     */
    private void allowFocusOverflow(ViewGroup... vs) {
        for (ViewGroup v : vs) {
            v.setClipChildren(false);
            v.setClipToPadding(false);
        }
    }

    // ==================== 设置 ====================


    /** 设置变更触发 recreate 后恢复的 Tab：留在设置页而非跳回首页 */
    private static int pendingTab = -1;

    private void recreateForSetting() {
        pendingTab = currentTab;
        recreate();
    }

    /** 选项弹窗：TV 方向键可选，选完回调应用并原地刷新 */
    public interface OptionPick { void onPick(int idx); }

    private void showOptionDialog(String title, String[] names, int curIdx, final OptionPick pick) {
        androidx.appcompat.app.AlertDialog.Builder b =
                new androidx.appcompat.app.AlertDialog.Builder(this);
        b.setTitle(title);
        b.setSingleChoiceItems(names, curIdx, (dialog, which) -> {
            dialog.dismiss();
            pick.onPick(which);
        });
        b.show();
    }

    private void setupSettings() {
        tvSettingUsername.setText("用户名: " + prefs.getString("user", ""));
        // 右侧值统一 chip 形态
        for (int vid : new int[]{R.id.tvThemeValue, R.id.tvFontSizeValue, R.id.tvSeedValue,
                R.id.tvDecoderValue, R.id.tvSeekStepValue, R.id.tvBufferTimeValue}) {
            View v = findViewById(vid);
            if (v == null) continue;
            v.setBackgroundResource(R.drawable.bg_chip);
            v.setPadding(dp(12), dp(4), dp(12), dp(4));
        }

        // 主题：深色默认 / 浅色可选
        TextView tvThemeValue = findViewById(R.id.tvThemeValue);
        tvThemeValue.setText("light".equals(prefs.getString("theme_mode", "dark")) ? "浅色" : "深色");
        findViewById(R.id.rlThemeSetting).setOnClickListener(v -> {
            showOptionDialog("主题", new String[]{"深色", "浅色"},
                    "light".equals(prefs.getString("theme_mode", "dark")) ? 1 : 0, idx -> {
                boolean toLight = idx == 1;
                prefs.edit().putString("theme_mode", toLight ? "light" : "dark").apply();
                AppCompatDelegate.setDefaultNightMode(toLight
                        ? AppCompatDelegate.MODE_NIGHT_NO
                        : AppCompatDelegate.MODE_NIGHT_YES);
                recreateForSetting();
            });
        });

        // 字体缩放：主流 TV 提供 0.9x ~ 1.5x 五档
        final float[] fontScales = {0.9f, 1.0f, 1.1f, 1.2f, 1.5f};
        TextView tvFontSizeValue = findViewById(R.id.tvFontSizeValue);
        final float currentScale = prefs.getFloat("font_scale", 1f);
        tvFontSizeValue.setText(String.format("%.1fx", currentScale));
        findViewById(R.id.rlFontSize).setOnClickListener(v -> {
            float cur = prefs.getFloat("font_scale", 1f);
            int idx = 0;
            for (int i = 0; i < fontScales.length; i++) {
                if (Math.abs(fontScales[i] - cur) < 0.01f) { idx = i; break; }
            }
            String[] names = new String[fontScales.length];
            for (int i = 0; i < fontScales.length; i++) names[i] = String.format("%.1fx", fontScales[i]);
            showOptionDialog("字体大小", names, idx, p -> {
                prefs.edit().putFloat("font_scale", fontScales[p]).apply();
                recreateForSetting();
            });
        });

        // 强调色（种子色）
        final String[] seeds = {"green", "purple", "blue", "red", "yellow"};
        final String[] seedNames = {"绿色", "紫色", "蓝色", "红色", "黄色"};
        TextView tvSeedValue = findViewById(R.id.tvSeedValue);
        String curSeed = prefs.getString("theme_seed", "green");
        int seedIdx = 0;
        for (int i = 0; i < seeds.length; i++) if (seeds[i].equals(curSeed)) { seedIdx = i; break; }
        final int currentSeedIdx = seedIdx;
        tvSeedValue.setText(seedNames[currentSeedIdx]);
        findViewById(R.id.rlSeedColor).setOnClickListener(v -> {
            String curSeedNow = prefs.getString("theme_seed", "green");
            int sIdx = 0;
            for (int i = 0; i < seeds.length; i++) if (seeds[i].equals(curSeedNow)) { sIdx = i; break; }
            showOptionDialog("强调色", seedNames, sIdx, p -> {
                prefs.edit().putString("theme_seed", seeds[p]).apply();
                recreateForSetting();
            });
        });
        String d = prefs.getString(PREF_DECODER, "hardware");
        tvDecoderValue.setText("hardware".equals(d) ? "硬解" : "软解");
        rlDecoderSetting.setOnClickListener(v -> toggleDecoder());

        // 弹幕服务器
        String danmuUrl = prefs.getString("danmu_url", "");
        if (danmuUrl.isEmpty()) {
            String host = prefs.getString("host", "");
            host = host.replaceAll("^https?://", "").replaceAll("/.*$", "").replaceAll(":\\d+$", "");
            danmuUrl = "http://" + host + ":9321";
        }
        tvDanmuUrl.setText(danmuUrl);
        rlDanmuSetting.setOnClickListener(v -> {
            android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
            b.setTitle("弹幕服务器地址");
            final android.widget.EditText input = new android.widget.EditText(this);
            input.setText(tvDanmuUrl.getText());
            input.setSelection(input.getText().length());
            b.setView(input);
            b.setPositiveButton("保存", (dialog, which) -> {
                String val = input.getText().toString().trim();
                if (!val.isEmpty()) {
                    prefs.edit().putString("danmu_url", val).apply();
                    tvDanmuUrl.setText(val);
                }
            });
            b.setNegativeButton("重置", (dialog, which) -> {
                prefs.edit().remove("danmu_url").apply();
                String host = prefs.getString("host", "");
                host = host.replaceAll("^https?://", "").replaceAll("/.*$", "").replaceAll(":\\d+$", "");
                tvDanmuUrl.setText("http://" + host + ":9321");
            });
            b.show();
        });

        // 快进退步长
        final int[] savedStep = {prefs.getInt("seek_step", 10)};
        tvSeekStepValue.setText(savedStep[0] + "s");
        rlSeekStep.setOnClickListener(v -> {
            android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
            b.setTitle("快进退步长（秒）");
            final android.widget.EditText input = new android.widget.EditText(this);
            input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            input.setText(String.valueOf(savedStep[0]));
            input.setSelection(input.getText().length());
            b.setView(input);
            b.setPositiveButton("保存", (dialog, which) -> {
                try {
                    int val = Integer.parseInt(input.getText().toString().trim());
                    if (val < 1) val = 1;
                    if (val > 300) val = 300;
                    prefs.edit().putInt("seek_step", val).apply();
                    tvSeekStepValue.setText(val + "s");
                    savedStep[0] = val;
                } catch (Exception ignored) {}
            });
            b.setNegativeButton("取消", null);
            b.show();
        });

        // 缓冲时间
        final int[] savedBuffer = {prefs.getInt("buffer_time", 30)};
        tvBufferTimeValue.setText(savedBuffer[0] + "s");
        rlBufferTime.setOnClickListener(v -> {
            android.app.AlertDialog.Builder b2 = new android.app.AlertDialog.Builder(this);
            b2.setTitle("缓冲时间（秒）");
            final android.widget.EditText input2 = new android.widget.EditText(this);
            input2.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            input2.setText(String.valueOf(savedBuffer[0]));
            input2.setSelection(input2.getText().length());
            b2.setView(input2);
            b2.setPositiveButton("保存", (dialog, which) -> {
                try {
                    int val = Integer.parseInt(input2.getText().toString().trim());
                    if (val < 5) val = 5;
                    if (val > 300) val = 300;
                    prefs.edit().putInt("buffer_time", val).apply();
                    tvBufferTimeValue.setText(val + "s");
                    savedBuffer[0] = val;
                } catch (Exception ignored) {}
            });
            b2.setNegativeButton("取消", null);
            b2.show();
        });

        apiManager.getApi().getUserInfo().enqueue(new Callback<ApiResponse<UserInfoResponse>>() {
            @Override
            public void onResponse(Call<ApiResponse<UserInfoResponse>> call,
                                   Response<ApiResponse<UserInfoResponse>> response) {
                if (response.isSuccessful() && response.body() != null && response.body().code == 0
                        && response.body().data != null) {
                    tvSettingUsername.setText("用户名: " + response.body().data.getDisplayName());
                }
            }
            @Override public void onFailure(Call<ApiResponse<UserInfoResponse>> call, Throwable t) {}
        });
    }


    private void toggleDecoder() {
        String cur = prefs.getString(PREF_DECODER, "hardware");
        if ("hardware".equals(cur)) {
            prefs.edit().putString(PREF_DECODER, "software").apply();
            tvDecoderValue.setText("软解");
            Toast.makeText(this, "解码: 软解 (CPU)", Toast.LENGTH_SHORT).show();
        } else {
            prefs.edit().putString(PREF_DECODER, "hardware").apply();
            tvDecoderValue.setText("硬解");
            Toast.makeText(this, "解码: 硬解 (GPU)", Toast.LENGTH_SHORT).show();
        }
    }


    // ==================== 问题反馈 ====================


    private void setupFeedback() {
        btnFeedback.setOnClickListener(v -> {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("问题反馈")
                    .setMessage("如有问题或建议，请加 QQ群：\n693516430")
                    .setPositiveButton("复制群号", (dialog, which) -> {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                getSystemService(CLIPBOARD_SERVICE);
                        cm.setText("693516430");
                        Toast.makeText(this, "群号已复制", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("关闭", null)
                    .show();
        });
    }


    // ==================== 登出 ====================


    private void setupLogout() {
        btnLogout.setOnClickListener(v -> logout());
    }


    private void logout() {
        apiManager.setToken(null);
        Toast.makeText(this, "已退出", Toast.LENGTH_SHORT).show();
        Intent intent = new Intent(this, MainActivity.class);
        intent.putExtra("skip_auto_login", true);
        startActivity(intent);
        finish();
    }


    // ==================== 工具 ====================


    /** 浏览/搜索渲染后容器无焦点时，把焦点落到第一张卡，避免释放焦点后的真空期 */
    private void focusFirstCard(LinearLayout container) {
        for (int i = 0; i < container.getChildCount(); i++) {
            View v = container.getChildAt(i);
            if (v instanceof LinearLayout) {
                LinearLayout row = (LinearLayout) v;
                for (int j = 0; j < row.getChildCount(); j++) {
                    View c = row.getChildAt(j);
                    if (c.isFocusable()) {
                        final View card = c;
                        card.post(card::requestFocus);
                        return;
                    }
                }
            } else if (v.isFocusable()) {
                final View card = v;
                card.post(card::requestFocus);
                return;
            }
        }
    }

    private void clearContainer(LinearLayout c, TextView l, TextView e) {
        // 聚焦视图被 detach 时系统会把焦点回落到布局序第一个可聚焦节点（顶部 Tab），
        // 触发“焦点即切页”跳页；先释放容器内焦点，切断这条回落链
        View f = c.findFocus();
        if (f != null) f.clearFocus();
        l.setVisibility(View.GONE);
        e.setVisibility(View.GONE);
        for (int i = c.getChildCount() - 1; i >= 0; i--) {
            View v = c.getChildAt(i);
            if (v != l && v != e) c.removeView(v);
        }
    }


    private View makeSpacer(int h) {
        View v = new View(HomeActivity.this);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h));
        return v;
    }


    private String formatDuration(long sec) {
        if (sec <= 0) return "";
        long s = sec % 60;
        long m = (sec / 60) % 60;
        long h = sec / 3600;
        if (h > 0) return h + "h" + m + "m" + s + "s";
        return m + "分" + s + "秒";
    }

    /** 逐张加载图片 */

    private void loadImagesLazily(ViewGroup container, int index) {
        List<ImageView> targets = new ArrayList<>();
        collectImageViews(container, targets);
        if (targets.isEmpty() || index >= targets.size()) return;

        ImageView iv = targets.get(index);
        Object tag = iv.getTag();
        boolean cacheHit = false;
        if (tag instanceof String) {
            String url = (String) tag;
            if (url.startsWith("http")) {
                if (url.endsWith("#blur")) {
                    android.graphics.Bitmap cb = SimpleImageLoader.getCachedBlur(url.substring(0, url.length() - 5));
                    if (cb != null) {
                        iv.setScaleType(ImageView.ScaleType.FIT_XY);
                        iv.setImageBitmap(cb);
                        cacheHit = true;
                    } else {
                        SimpleImageLoader.loadBlur(url.substring(0, url.length() - 5), iv, apiManager.getClient());
                    }
                } else {
                    android.graphics.Bitmap cb = SimpleImageLoader.getCached(url);
                    if (cb != null) {
                        iv.setImageBitmap(cb);
                        cacheHit = true;
                    } else {
                        SimpleImageLoader.load(url, iv, apiManager.getClient());
                    }
                }
            }
        }
        final int next = index + 1;
        if (next < targets.size()) {
            if (cacheHit) {
                // 缓存命中零成本：同步推进，不节流
                loadImagesLazily(container, next);
                return;
            }
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() { loadImagesLazily(container, next); }
            }, 100);
        }
    }


    private void collectImageViews(ViewGroup parent, List<ImageView> out) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child instanceof ImageView) {
                out.add((ImageView) child);
            } else if (child instanceof ViewGroup) {
                collectImageViews((ViewGroup) child, out);
            }
        }
    }


    // ==================== 直播频道 ====================


    /** 加载直播频道（total>0 则显示预览区） */
    private void loadLiveChannels() {
        try {
            ItemListRequest liveReq = ItemListRequest.browseLiveChannels();
            Log.d("LiveChannel", "请求体: " + new com.google.gson.Gson().toJson(liveReq));
            Log.d("LiveChannel", "loadLiveChannels 开始请求...");
            apiManager.getApi().getItemList(liveReq).enqueue(new Callback<ApiResponse<ItemListResponse>>() {
                @Override
                public void onResponse(Call<ApiResponse<ItemListResponse>> call,
                                       Response<ApiResponse<ItemListResponse>> response) {
                    try {
                        Log.d("LiveChannel", "响应 code=" + response.code()
                                + " isSuccessful=" + response.isSuccessful());
                        // 打印请求信息
                        okhttp3.Request req = call.request();
                        Log.d("LiveChannel", "请求URL: " + req.url());
                        Log.d("LiveChannel", "请求Method: " + req.method());
                        Log.d("LiveChannel", "请求Headers:");
                        for (int i = 0; i < req.headers().size(); i++) {
                            Log.d("LiveChannel", "  " + req.headers().name(i) + ": " + req.headers().value(i));
                        }
                        if (response.body() != null) {
                            Log.d("LiveChannel", "body code=" + response.body().code
                                    + " msg=" + response.body().msg
                                    + " data=" + new com.google.gson.Gson().toJson(response.body()));
                        } else {
                            Log.w("LiveChannel", "body=null");
                        }
                        if (!response.isSuccessful() || response.body() == null || response.body().code != 0
                                || response.body().data == null || response.body().data.list == null
                                || response.body().data.list.isEmpty()) return;
                        List<PlayListItem> items = response.body().data.list;
                        int total = response.body().data.total;
                        Log.d("LiveChannel", "直播频道: total=" + total + " items=" + items.size());
                        if (total > 0) {
                            List<PlayListItem> preview = items.size() > 20 ? items.subList(0, 20) : items;
                            fillLiveChannelPreview(preview, total);
                        }
                    } catch (Exception e) {
                        Log.e("LiveChannel", "onResponse 异常", e);
                    }
                }
                @Override
                public void onFailure(Call<ApiResponse<ItemListResponse>> call, Throwable t) {
                    Log.e("LiveChannel", "请求失败: " + t.getMessage(), t);
                }
            });
        } catch (Exception e) {
            Log.e("LiveChannel", "loadLiveChannels 异常", e);
        }
    }

    /** 填充直播频道预览区（先移除旧的再添加） */
    private void fillLiveChannelPreview(List<PlayListItem> items, int total) {
        // 移除已有的直播频道区域
        for (int i = moviesContainer.getChildCount() - 1; i >= 0; i--) {
            View v = moviesContainer.getChildAt(i);
            if (v instanceof LinearLayout && "live_channel".equals(v.getTag())) {
                moviesContainer.removeView(v);
            }
        }

        LinearLayout section = new LinearLayout(this);
        section.setOrientation(LinearLayout.VERTICAL);
        section.setTag("live_channel");
        section.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ── 标题行 ──
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setPadding(6, 24, 6, 18);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setMinimumHeight(68);
        headerRow.setId(View.generateViewId());

        TextView header = new TextView(this);
        header.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        header.setText("直播频道");
        header.setTextColor(c(R.color.text_primary));
        header.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_title_large));
        header.setTypeface(medium());
        headerRow.addView(header);

        Button viewAll = new Button(this);
        viewAll.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));
        viewAll.setBackgroundResource(R.drawable.bg_input);
        viewAll.setText("查看全部 ›");
        viewAll.setTextColor(c(R.color.text_secondary));
        viewAll.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        viewAll.setFocusable(true);
        viewAll.setId(View.generateViewId());
        viewAll.setTag("viewAll:live");   // 纵向焦点重连按 tag 识别本区标题按钮
        viewAll.setPadding(24, 0, 24, 0);
        viewAll.setOnClickListener(v -> browseLiveChannels());
        bindFocusTextAndBg(viewAll, c(R.color.text_accent), c(R.color.text_secondary),
                c(R.color.bg_chip_focus), c(R.color.transparent));
        headerRow.addView(viewAll);
        section.addView(headerRow);

        // ── 横向滚动卡片预览（和其他媒体库预览一致的高度）──
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(220)));
        hsv.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(12, 8, 12, 8);

            for (int i = 0; i < items.size(); i++) {
                View card = makeLiveChannelCard(items.get(i));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(220, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(dp(12), 0, dp(12), 0);
                card.setLayoutParams(lp);
                row.addView(card);
            }

        allowFocusOverflow(hsv, row);
        hsv.addView(row);
        section.addView(hsv);
        section.addView(makeSpacer(16));

        // 插入到 moviesContainer
        moviesContainer.addView(section);
        moviesContainer.post(this::relinkVerticalFocus);   // 新区域插入后重算行间纵向锚点
    }

    /** 直播频道卡片（和其他卡片样式一致，图片区域空白） */
    private View makeLiveChannelCard(PlayListItem item) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_media_card);
        focusScale(card);
        card.setPadding(6, 6, 6, 6);
        card.setFocusable(true);

        // 频道全名 + 彩色背景
        String shortName = item.title != null && !item.title.isEmpty() ? item.title : "?";
        android.content.res.TypedArray catColors = getResources().obtainTypedArray(R.array.category_colors);   // 类别色板 res 单一来源
        int colorIdx = item.guid != null ? Math.abs(item.guid.hashCode() % catColors.length()) : 0;
        int badgeColor = catColors.getColor(colorIdx, c(R.color.text_accent));
        catColors.recycle();
        float r = dimen(R.dimen.tv_pill_radius);
        android.graphics.drawable.GradientDrawable badgeBg = new android.graphics.drawable.GradientDrawable();
        badgeBg.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        badgeBg.setCornerRadius(r);
        int br = (badgeColor >> 16) & 0xFF, bg2 = (badgeColor >> 8) & 0xFF, bb = badgeColor & 0xFF;
        int light = 0xFF000000 | ((br + (255 - br) / 4) << 16)
                | ((bg2 + (255 - bg2) / 4) << 8) | (bb + (255 - bb) / 4);
        int dark = 0xFF000000 | ((br * 7) / 10 << 16) | ((bg2 * 7) / 10 << 8) | (bb * 7) / 10;
        badgeBg.setColors(new int[]{light, badgeColor, dark});
        badgeBg.setOrientation(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM);
        TextView channelBadge = new TextView(this);
        channelBadge.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 280));
        channelBadge.setGravity(Gravity.CENTER);
        channelBadge.setText(shortName);
        channelBadge.setTextColor(c(R.color.text_white));
        int len = shortName.length();
        channelBadge.setTextSize(len <= 2 ? 56 : len <= 4 ? 40 : len <= 6 ? 30 : 22);
        channelBadge.setTypeface(Typeface.DEFAULT_BOLD);
        channelBadge.setBackground(badgeBg);
        card.addView(channelBadge);

        // 底部文字条：类型 + 标题
        LinearLayout textBar = new LinearLayout(this);
        textBar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        textBar.setMinimumHeight(dp(52));
        textBar.setOrientation(LinearLayout.VERTICAL);
        textBar.setGravity(Gravity.CENTER_VERTICAL);
        textBar.setPadding(0, 4, 0, 4);

        TextView tag = new TextView(this);
        tag.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        tag.setTextColor(c(R.color.text_hint));
        tag.setText("直播");
        textBar.addView(tag);

        final TextView title = new TextView(this);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        title.setMarqueeRepeatLimit(-1);
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_caption));
        title.setTextColor(c(R.color.text_primary));
        title.setText(item.title != null ? item.title : "未知");
        textBar.addView(title);

        card.addView(textBar);

        card.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                title.setSelected(hasFocus);
            }
        });

        card.setTag(item);
        card.setOnClickListener(v -> {
            PlayListItem it = (PlayListItem) card.getTag();
            launchPlayer(it.guid, it.title, "", 0, null, "LiveChannel", 0, 0, it.parentGuid);
        });
        return card;
    }

    /** 直播频道查看全部 */
    private void browseLiveChannels() {
        NavFrame top = navStack.peek();
        if (top != null && top.type == NAV_LIVE) return;   // 同层重复点击不重复压栈
        NavFrame f = new NavFrame(NAV_LIVE);
        navStack.push(f);
        fetchLiveChannels(f);
    }

    private void fetchLiveChannels(NavFrame frame) {
        moviesContainer.removeAllViews();
        tvMoviesLoading.setVisibility(View.VISIBLE);
        tvMoviesLoading.setText("加载直播频道...");

        apiManager.getApi().getItemList(ItemListRequest.browseLiveChannels()).enqueue(new Callback<ApiResponse<ItemListResponse>>() {
            @Override
            public void onResponse(Call<ApiResponse<ItemListResponse>> call,
                                   Response<ApiResponse<ItemListResponse>> response) {
                tvMoviesLoading.setVisibility(View.GONE);
                if (!response.isSuccessful() || response.body() == null || response.body().code != 0
                        || response.body().data == null || response.body().data.list == null
                        || response.body().data.list.isEmpty()) {
                    TextView e = new TextView(HomeActivity.this);
                    e.setLayoutParams(new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, 120));
                    e.setGravity(Gravity.CENTER);
                    e.setText("暂无直播频道");
                    e.setTextColor(c(R.color.text_hint));
                    e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
                    moviesContainer.addView(e);
                    return;
                }
                List<PlayListItem> list = response.body().data.list;
                int total = response.body().data.total;
                frame.list = list; frame.total = total;
                Log.d("LiveChannel", "直播频道查看全部: total=" + total + " items=" + list.size()
                        + " resp=" + new com.google.gson.Gson().toJson(response.body()));
                renderLiveChannelGrid(list, total);
            }
            @Override
            public void onFailure(Call<ApiResponse<ItemListResponse>> call, Throwable t) {
                tvMoviesLoading.setVisibility(View.GONE);
                Toast.makeText(HomeActivity.this, "加载直播频道失败", Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** 渲染直播频道网格（自适应列数） */
    private void renderLiveChannelGrid(List<PlayListItem> list, int total) {
        // 标题
        TextView h = new TextView(this);
        h.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        h.setPadding(6, 8, 6, 4);
        h.setText("直播频道  (" + total + "项)");
        h.setTextColor(c(R.color.text_primary));
        h.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.tv_text_body));
        moviesContainer.addView(h);

        // 自适应列数
        float density = getResources().getDisplayMetrics().density;
        int cols = Math.max(3, (int) (getResources().getDisplayMetrics().widthPixels / (130 * density)));

        for (int idx = 0; idx < list.size(); idx += cols) {
            LinearLayout row = new LinearLayout(this);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            row.setOrientation(LinearLayout.HORIZONTAL);
            allowFocusOverflow(row);
            int inRow = Math.min(cols, list.size() - idx);
            for (int c = 0; c < cols && idx + c < list.size(); c++) {
                PlayListItem pli = list.get(idx + c);
                View card = makeLiveChannelCard(pli);
                // 图片占位区域高度与其他卡片一致：基于列数自适应
                if (card instanceof ViewGroup) {
                    View ch = ((ViewGroup) card).getChildAt(0);
                    int posterH = Math.min(550, (getResources().getDisplayMetrics().widthPixels / cols) * 3 / 2);
                    ch.setLayoutParams(new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, posterH));
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                lp.rightMargin = 6;
                lp.leftMargin = 6;
                card.setLayoutParams(lp);
                row.addView(card);
            }
            // 补齐空位
            for (int e = inRow; e < cols; e++) {
                View spacer = new View(this);
                spacer.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
                row.addView(spacer);
            }
            moviesContainer.addView(row);
            moviesContainer.addView(makeSpacer(8));
        }
    }

    // ==================== 按键 ====================

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            // 遥控器长按 BACK 会连发 repeat 事件：只处理首次按下，否则一次长按吞掉整条导航栈
            if (event.getRepeatCount() > 0) return true;
            // 搜索模式 → 清除搜索回库根。不能裸 clearFocus()：焦点会落到首个可聚焦控件（影视 Tab），
            // 触发"焦点即切页"把用户劫持到影视首页；这里显式把焦点钉在媒体库 Tab。
            if (isSearching) {
                if (etSearch.isFocused()) hideKeyboard();
                clearSearch();
                tabLibrary.requestFocus();
                return true;
            }
            // 搜索框有焦点（键盘开着但未触发搜索）→ 只收键盘，焦点归还媒体库 Tab
            if (etSearch.isFocused()) {
                hideKeyboard();
                tabLibrary.requestFocus();
                return true;
            }
            // 逐层返回：弹出当前帧，按上一层帧的数据重绘；stale 帧走重取而非挂回旧视图
            if (navStack.size() > 1) {
                navStack.pop();
                NavFrame up = navStack.peek();
                if (up.dataStale) {
                    if (up.type == NAV_DETAIL) refreshDetail(up);
                    else if (up.type == NAV_EPISODES) refreshEpisodes(up);
                    else if (up.type == NAV_BROWSE_MOVIE || up.type == NAV_BROWSE_LIB) refreshBrowse(up);
                    else renderFrame(up);
                } else {
                    renderFrame(up);
                }
                return true;
            }
            // 双击退出窗口 3s（2s 对遥控器节奏偏紧）；逐层返回的按键会重置计时，
            // 保证"回到根页后的第一次 BACK"永远开启新窗口，不会出现"按了两次却没退出"
            if (backPressedTime + 3000 > System.currentTimeMillis()) {
                finish();
            } else {
                backPressedTime = System.currentTimeMillis();
                Toast.makeText(this, "再按一次返回桌面", Toast.LENGTH_SHORT).show();
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}
