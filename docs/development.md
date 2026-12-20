# 开发手册

> 面向维护者与 AI 协作会话的沉淀文档：环境、签名、发版、验证配方、代码契约与已知边界。
> 用户侧说明（功能、下载、常见问题）见根目录 [README.md](../README.md)。

---

## 1. 环境与工具链

- **JDK 17**（macOS：`/opt/homebrew/opt/openjdk@17`）、**Android SDK 33**（`ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools`）、Gradle 7.5（wrapper）。
- 构建：`./gradlew :app:assembleRelease`（或 `:app:assembleDebug`）。
- 模拟器：AVD `fntv_tv_api33`（Android TV 13，1920×1080）。
  - 启动：`nohup "$ANDROID_SDK_ROOT/emulator/emulator" -avd fntv_tv_api33 -no-snapshot -no-boot-anim -no-audio -gpu host -memory 3072 -netdelay none -netspeed full > <log> 2>&1 &`
  - 停止：`adb -s emulator-5554 emu kill`
- **adb 纪律**：所有命令必须带 `-s emulator-5554`（曾有真机短暂接入抢焦点）；验证前先 `am force-stop com.local.ktv.qa`（模拟器上的无关 App，会抢焦点）。

## 2. 签名与版本

- Release 密钥 `app/release.jks`，密码在 `local.properties`；两者均 gitignore，**必须异地备份**（丢失后无法覆盖已安装版本）。未配置时回退 debug 签名。
- 项目密钥证书 SHA-256：`d6251ccc336a1dd1432c8a12493bd486cc1ebfb314cfc3e6196504fe52752e9b`（用 `apksigner verify --print-certs` 核对）。
- 版本号在 `app/build.gradle` 的 `versionCode` / `versionName`，发版时同步 bump。
- 覆盖安装：同签名自 v1.2.4 起可直接 `install -r`；上游旧签名版本需先卸载一次。

## 3. 发版流程清单

1. bump `versionCode` / `versionName`；
2. `./gradlew :app:assembleRelease`；
3. `apksigner verify --print-certs` 核对指纹；
4. `adb -s emulator-5554 install -r <apk>` + `dumpsys package` 核对 versionCode；
5. 提交（含 `app/build.gradle`）；
6. `git push origin master`（只推自己的 fork，不推上游）；
7. `gh release create vX.Y.Z <apk> --title <中英双语> --notes-file <双语说明>`；
8. `gh release view` 核对 tag / 附件 / 说明分节。

**网络对策**：直连 `github.com:443` 在本机网络频繁抖动（`Empty reply from server`、`send-pack: unexpected disconnect`）。
重试顺序：① `-c http.version=HTTP/1.1`；② 用 `curl -s -o /dev/null -w "%{http_code}" -m 6 --resolve github.com:443:<ip> https://github.com` 探活候选 IP（`20.27.177.113`、`140.82.113.3` 曾可达），再 `-c http.curloptResolve=github.com:443:<ip>` 推送。
`gh` / `api.github.com` 通道通常稳定，验证一律走 API，不受 git 通道抖动影响。

**更新源注意**：`UpdateManager` 读取 `https://api.github.com/repos/qccchange/fnos_tv_danmu/releases/latest`（GitHub API 强制 `User-Agent` 头）。
旧版本（< v1.3.0）内置的更新源指向上游仓库，**收不到本修复**，需手动安装一次新版 APK 之后才能享受应用内更新。

## 4. 模拟器与验证配方

- **NAT 网络**：模拟器内服务器地址必须填 `http://10.0.2.2:15666`（host 侧代理转发到 NAS `5666`）；直连局域网地址会 `EHOSTUNREACH`。电视与 NAS 同局域网，不受影响。
- **登录凭据不入库**（见本地笔记）。密码框残留错误输入时清空法：tap 聚焦 → `KEYCODE_MOVE_END` → `KEYCODE_DEL`×40 → `input text`。
- 触摸/按键教训：软键盘会吞登录按钮的 tap（先 `KEYCODE_BACK` 收键盘）；状态变化后首个 tap 常被吞（连点两次）；**DPAD keyevent 始终可靠**。
- UI 取证：`uiautomator dump` 在带动画的页面（首页轮播、播放器）拿不到 idle，返回 stale 或全屏 bounds；静态页（设置、详情、媒体库网格）可靠。动态页改用 `screencap` + logcat 锚点。解析 bounds 用 python 正则遍历 `<node …>`（属性顺序：text…clickable…bounds，勿假设相邻）。
- 播放器控制行按钮设备坐标 ≈ `(x, 989)`：选集 ≈ `(708, 991)`、`(756, 990)`；控制栏隐藏时**单击 BACK 即退出播放页**。
- logcat 设备时钟与主机存在偏差（分钟到小时级），按内容 grep，勿按主机时间对齐。
- 稳定测试片源：《今天是太阳雨》（H.264 + SUBRIP，模拟器可播）；《伟大的长征》（剧集，选集/外部列表测试）；片库 4K HEVC Main10 在模拟器无解码器（`NO_EXCEEDS_CAPABILITIES`），恰好用于验证播放失败弹窗。

## 5. 代码契约与关键机制（避坑清单）

- **文件夹子项服务端契约**：`item/list` 请求体只允许 `{parent_guid, page_size: 10000}`；`ancestor_guid` 仅库根可用；附加 `tags`/`exclude` 会被服务端滤空。
- **`item/list` 返回顺序不保证**（曾导致选集倒序）→ 外部列表入库前按名称升序排序；剧集 `episode/list` 的顺序可信，不动。
- **intent extra 契约**：`item_type` 是类型（`Video`/`Directory`/`Folder`），`category` 是展示标签（`PlayListItem.getCategoryLabel()`）；二者不可混用（曾因混用导致选集 fallback 永不触发）。
- **PlayerActivity 面板重建顺序**：先抓引用（`panelViews`）→ 再摘除 → 再挂载。`row.removeAllViews()` 之后再 `findViewById` 会全部拿到 null 且不报错。
- **动态显隐按钮**（选集/下一集/画质/亮度）的可见性归业务代码管，面板 Tab 过滤逻辑不得覆盖。
- **BACK 语义**：控制栏隐藏时单击退出播放页；旧的 2 秒双击确认窗口会被慢速遥控器按键不断重置，已删除。
- **播放失败必须有反馈**：硬解/软解重试耗尽后弹 AlertDialog（原因 + 重试/退出播放），覆盖 `NO_EXCEEDS_CAPABILITIES`、HTTP 4xx、其它异常三类文案；禁止静默黑屏。
  出口唯一：`PlayerActivity.showPlayErrorDialog(String, Runnable)`，取数阶段走 `showFetchErrorDialog(stage, throwable)`。
  **取数失败同样属于"播放失败"**，不能只留转圈——已接入的四条链路：`play/info` 网络失败、`play/info` HTTP 非 2xx/业务码非 0、
  `startPlayback` 时 `mediaGuid` 为空、以及原有的 ExoPlayer 异常。重试按钮调 `loadPlayInfo()` 重走全链路（用户点击驱动，不会自动递归）。
  **反例（有意保持静默）**：`onStreamDataFailed()` 是合法降级而非错误——`stream` API 失败时回落 NAS 代理地址继续播放，不要给它加弹窗。
- **`onFailure` 按"页面主内容 vs 装饰性回填"分档**，不要一刀切加 Toast：
  主内容（概览媒体库、剧集列表、文件夹子项、季列表）失败必须可见——空态组件或 Toast，因为容器已被清空，静默会让页面停在无解释的空白上；
  装饰性回填（库 2×2 拼贴、概览预览卡、继续观看卡）失败只记 `Log.w`，占位底仍在，弹 Toast 反而是噪声。
- **匿名内部类里的 `this` 指向回调对象**，不是 Activity：`showPlayErrorDialog(..., this::loadPlayInfo)` 会编译失败
  （"找不到符号 loadPlayInfo"），必须写 `PlayerActivity.this::loadPlayInfo`。
- **返回导航视图寄存**：`NavFrame.cachedViews/cachedScrollY`；`showDetail` 在 `removeAllViews` 前 stash；恢复时重挂 + PreDraw 一次性监听恢复滚动 + 重启懒加载链；恢复焦点必须跳过隐藏目标。
- **图片加载**：`SimpleImageLoader.showImage` 到位即移除 shimmer 视图；LruCache 32MB + `largeHeap`；缓存命中不淡入。
  **占位动画只在"确实无图可显"时铺**：构建卡片时先查 `getCached`，命中直接 `setImageBitmap`、不铺 shimmer
  （否则寄存恢复/重建时 shimmer 会扫一下才消失，产生"闪一下"的刷新感）；库卡 2×2 拼贴同理，
  `collageUrlCache`（库 guid → 4 个海报 URL）命中即直出、零网络请求。新增"重建即重刷"的装饰图时照此办理。
- **返回键双击退出**：`onKeyDown` 只处理 `repeatCount == 0` 的首次按下（遥控器长按 BACK 连发 repeat，
  不过滤会一次长按吞掉整条导航栈）；双击窗口 3s，且逐层返回的按键会重置计时——
  "回到根页后的第一次 BACK"永远开启新窗口，不会出现"按了两次却没退出"。
- **设计令牌**：字号梯度/安全区/控件高度在 `dimens.xml`；运动令牌 `MOTION_FAST=150 / BASE=220 / SLOW=320` + `decelerate`；首页 hero 占屏高 `0.45`、详情 `0.55`。
- **播放器缓冲态**：`getBufferedPosition()` 只代表当前预载窗口（默认 30s）。1 小时片源里这段在进度条上不足 1%，且会被 8dp 拇指完全遮住；
  因此主出口是时间行右侧 `tvBufferState`（`已缓冲 Ns` 按 5s 量化、`缓冲不足 Ns` / `缓冲中…` 转警示色），
  进度条 `secondaryProgress` 仅作辅助。**不要因为进度条看不到灰色段就判定缓冲未接入**，先看读数。
  播放器进度条专用色 `progress_track_on_video` / `progress_buffered` 只在 `values/` 定义，不随深浅主题翻转。
- **设置项说明**：设置行统一为“标题 + 一句说明 + 右侧值”，`rl*` 行容器是 `LinearLayout`（Java 字段类型不要写死 `RelativeLayout`）。
  新增设置项必须同时给说明——10-foot 场景下“缓冲时间 30s”与“快进退步长 10s”只靠名称无法理解，用户只能试错。
- **焦点放大必须配套裁剪放开 + 描边走 foreground**：卡片聚焦 scale 1.04（`focusScale`/`focus_scale.xml`），240dp 宽卡单侧溢出约 5dp。**裁剪放开必须覆盖从卡片到 ScrollView 的整条祖先链上每一个 `clipChildren/clipToPadding` 默认为 true 的容器，包括 padding 非零的中间容器**——已因此复发三次：首修只放开行/滚动容器漏了上下边（commit 7779525）；二修漏了首页各库 `previewBox`（`padding 6`）导致首卡左绿环被切；三修漏了 `continueWatchingBox`（`hsv` 的父容器）导致继续观看首卡左缘描边整条缺失。**新增承载放大卡片的容器时，`allowFocusOverflow()` 要与容器创建成对出现**。
  另外，`bg_media_card` 的 2dp accent 描边画在卡片背景上，会被铺满内容区的海报层（`MATCH_PARENT` 的 `RoundedImageView`）盖住左缘——**描边必须走 `foreground`**（API 23+，`focusScale` 里用 `StateListDrawable` + `accentColor()` 代码注入；XML `?attr/colorAccent` 在 framework foreground 路径解析为黑色，不可用）。行容器左右各留 6dp `bleed` + 首卡负 margin 抵消，既防裁剪又保持视觉对齐。页面视口仍由 ScrollView 裁剪，不会画进导航栏。
  **焦点环必须是状态差分**：`foreground` 挂裸 `GradientDrawable` 会常驻，导致非聚焦卡也带绿环（已踩）。正确做法是 `StateListDrawable`：`state_focused` 态画环 + 空基态 `addState(new int[]{}, new GradientDrawable())` 不画。**验收必须同时测三态**——聚焦卡有环、非聚焦卡无环、焦点转移后环跟随；只测聚焦态会漏掉常驻 bug。
  **焦点反馈单一通道**：`focusScale` 只保留缩放（`stateListAnimator`）+ foreground 描边两项；outline 光晕（`outlineSpotShadowColor`/`outlineAmbientShadowColor`）与描边叠加会在暗背景上产生"双框"重影（内层实线 + 外层暗绿渐变，间距约 4px），已弃用。改走光晕规范时删 foreground 描边并恢复 outline 三项。
  **双环根因是双描边源，不是间距**：`bg_media_card.xml` focused 态的 `stroke 2dp ?attr/colorAccent`（background 层）与 `focusScale` 的 foreground `StateListDrawable` 描边**同时绘制**，圆角处叠加成两层绿环（实测 y=665 处 x=66..69 与 x=72..76 各一层，中间夹卡背）。**描边单一来源 = foreground**，background 只留 `solid`。`posterWrap` 的 3dp margin 保留（让绿环与海报分离，非双环主因）。改任一描边源时同步更新此处。
- **已看/收藏契约（NAS + Web bundle 双实测）**：`POST/DELETE /item/watched`、`PUT/DELETE /item/favorite` 的 body 均为 `{"item_guid": guid}`（不是 `guid`，错键报 Invalid Params）。长按菜单已接四向操作。`getEditDetail`/`saveEditDetail` 已接编辑表单；库重扫走实测的 `POST /mdb/scan/{guid}`；Web bundle 的 `POST /item/refresh`、`DELETE /item/media/batch` 仍未接入。
- **长按菜单排序契约**：可播放项「播放」置顶（快捷通道），破坏性「从媒体库移除…」置底（遥控器防误触）；「全部标记已看/未看」仅 `isFolder()` 项（文件夹/剧集），电影/视频项无。
- **变更刷新按导航栈顶帧分派**（`reFetchAfterMutation`）：`currentBrowseGuid` 是残留值（进详情/回首页不清空），拿它当当前页依据会误刷——首页删除刷进已脱离视图树的旧浏览容器、文件夹详情里的变更完全刷不到。文件夹详情刷新 = 作废 `folderChildrenGuid` 缓存 + `renderFrame(top)` 整页重建。
- **编辑表单契约**：`getEditDetail` 每字段带 `*_locked` 标记；locked 字段禁用置灰、日期类 locked 不渲染；`content_rating` 带 `content_rating_opts` 时走下拉（嵌套 `showOptionDialog`）。**EditText 默认多行**：遥控器 ENTER 会把换行混进日期/标题/IMDb 等单值字段，必须 `setSingleLine(true)`（实测 `&#10;` 前缀混入日期值）。
- **验证配方坑：uiautomator dump 会裁掉 ScrollView 视口外整节点的辅助树**（部分露出的节点 bounds 被裁到露出部分）。dump 里"少一行"≠代码没渲染，用焦点移动滚动 + 截图确认，别急着改代码。
- **Retrofit 2.6.4 坑**：`@DELETE` 配 `@Body` 运行时抛 `IllegalArgumentException: Non-body HTTP method cannot contain @Body`；带 body 的 DELETE 须用 `@HTTP(method="DELETE", hasBody=true)`。
- **模拟器长按不可模拟**：`adb input keyevent --longpress` 保持时间不足长按阈值；`sendevent` 被 SELinux 拒（production build 无 root）。长按 OK 路径只能真机验证；MENU 键路径与 OK 长按共用同一菜单代码，模拟器用 MENU 键回归。
- **收藏为本地收藏**，不写飞牛服务器，UI 已明示。
- **飞牛字段实况（2026-12 实测，直连 NAS 普查 229 条）**：模型字段与实际响应有多处偏差，加功能前先探真实数据，勿只看 types。
  - `poster_list`：文件夹/剧集聚合项 `poster` 为 null 时此字段仍有图（实测 4 张）。`PlayListItem.getPosterPath()` 是取图唯一入口，
    新增取图点一律走它，不要直接读 `item.poster`——否则文件夹卡又退回字形图标。
  - `logos`：片名 logo，透明底 webp，`?w=` 可缩放。**电影覆盖约 85%，剧集/TV 聚合项为 0**，故 hero 的"无 logo 走文字"分支是主路径而非兜底。
    logo 高宽比悬殊（实测 800×83 ~ 800×277），必须 `SimpleImageLoader.loadLogo` 按比例内接，禁止固定高度。
    **必须 ARGB_8888 解码**：`tryDecode` 优先 RGB_565 会丢 alpha，透明底会变黑块。
  - `original_title`：与 `title` 不同才作副标题；`detailTitle()` 返回的是主标题，拿它当副标题会与 logo 重复。
  - `genres`：飞牛自有数字枚举，**不是 TMDB ID**（TMDB 剧情是 18，飞牛是 7）。映射见 `HomeActivity.GENRE_ZH`，
    由已知影片反推（7=剧情 4=喜剧 3=动画 8=家庭 11=恐怖 13=悬疑 14=爱情 12=音乐 10=历史 5=犯罪 17=动作 18=战争 等）。
    ID 6/15/16/19 无样本未入表，命中不到即静默跳过，**不要显示"未知"**。
  - `mediadb/sum`：一次调用给全局计数 `{total, movie, tv, video, live, favorite, <库 guid>: n}`，首页统计条用它。
  - `status`：取值混乱（`'1'` / `Released` / `Ended` / `Returning Series` 混排），决策价值低，**已判定不做**。
  - **`play/info` 对 TV 聚合项返回的是解析后的首个单集**（实测 `type` 变 `Episode`、`title` 变单集名、
    `number_of_episodes` 归零），与文件夹同构。因此：
    * 类型语境判定用 `item.type` 而非 `info.type`，否则剧集走进"时长"分支，永远显示不出"共 N 季 · M 集"；
    * 季集总数以 `item.numberOfSeasons/numberOfEpisodes`（`item/list` 层，值准确）优先，`info.item` 仅兜底；
    * **剧集完全没有 `genres`/`logos`/`original_title`/`content_ratings`**（实测 8/8 部 TV 全为空），
      不是 App 缺口而是数据源限制，勿再尝试给剧集补类型标签。
  - **单季剧的 `tv_title` 与 `parent_title` 常为同一字符串**（实测「贞观之治」两者都是剧名），
    chip 行渲染前须去重（`LinkedHashSet`），否则出现两枚相同徽章；多季剧两者不同，去重不会误伤。
  - `poster_width/height`：shimmer 占位已覆盖布局抖动，**已判定不做**。
- **`showOverview` 有多条触发路径**（`loadOverview` 回调 / `renderFrame` 在 `overviewBuilt` 时重建），
  其中插入的子 View 与异步回调必须幂等：先 `findStatBar()` 复用、回调里查 `getChildCount() > 0` 挡重复。
  否则两条路径各建一个占位条，统计文字会渲染两遍（已踩过）。
- **字体缩放**只作用于代码动态设置的文字（`dimen()` 乘 `fontScale`）；XML 静态字号不跟随但不会裁切。
- **叠加文字不跟主题**：视频/深色 scrim 上的文字（播放器顶栏/控制行/信息面板、hero 衬底 meta、轮播 meta）用 `text_on_scrim` / `text_on_scrim_strong`（深浅主题同值，仅 values/ 定义）。跟主题的令牌在浅色主题下于暗帧上不可见（P3 播放器浅色验证踩实：返回 glyph、顶栏标题、控制行右 pills）。

## 6. 已知边界与待办

- 模拟器无 4K HEVC Main10 与 MPEG-2 解码能力；弹幕服务（默认端口 `9321`）未在测试 NAS 开放，弹幕功能无法端到端验证。
- 电视首页首屏黑边/作品名遮挡：根因未定位（怀疑电视 overscan 或桌面壳裁剪），待真机反馈后排查。
- 维护债：`HomeActivity` ≈4.5k 行、`PlayerActivity` ≈2.1k 行；登录态失效无全局兜底（`AuthInterceptor` 只塞 token，无 401 challenge）。
  详情页已拆出 `buildDetailMetaCard`（元信息区：横屏 chip 行 / 竖屏 metaCard）与 `buildDetailPlayButton`（主行动按钮），
  `buildDetailContent` 从 ≈559 行降至 ≈167 行，只剩取数与段落编排；后续继续拆时以"一个语义段落一个方法"为界，勿再按横竖屏切。
- 剩余静默 `onFailure`（有意保留，仅 `Log`/空实现）：`PlayerActivity` 外部选集列表回填、`HomeActivity` 设置页用户名回填。
  新增取数时按上面"主内容 vs 装饰性回填"分档处理。
