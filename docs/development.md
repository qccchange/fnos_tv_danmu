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
- **返回导航视图寄存**：`NavFrame.cachedViews/cachedScrollY`；`showDetail` 在 `removeAllViews` 前 stash；恢复时重挂 + PreDraw 一次性监听恢复滚动 + 重启懒加载链；恢复焦点必须跳过隐藏目标。
- **图片加载**：`SimpleImageLoader.showImage` 到位即移除 shimmer 视图；LruCache 32MB + `largeHeap`；缓存命中不淡入。
- **设计令牌**：字号梯度/安全区/控件高度在 `dimens.xml`；运动令牌 `MOTION_FAST=150 / BASE=220 / SLOW=320` + `decelerate`；首页 hero 占屏高 `0.45`、详情 `0.55`。
- **焦点放大必须配套裁剪放开**：卡片聚焦 scale 1.04（`focusScale`/`focus_scale.xml`），上下溢出约 4~5dp；行容器默认 `clipToPadding=true` 会把溢出裁在内容盒边缘，绿环上下边被切（只余左右两侧）。承载放大卡片的行/滚动容器须调 `allowFocusOverflow()`；页面视口仍由 ScrollView 裁剪，不会画进导航栏。
- **已看/收藏契约（NAS + Web bundle 双实测）**：`POST/DELETE /item/watched`、`PUT/DELETE /item/favorite` 的 body 均为 `{"item_guid": guid}`（不是 `guid`，错键报 Invalid Params）。长按菜单已接四向操作。`getEditDetail`/`saveEditDetail` 已接编辑表单；库重扫走实测的 `POST /mdb/scan/{guid}`；Web bundle 的 `POST /item/refresh`、`DELETE /item/media/batch` 仍未接入。
- **长按菜单排序契约**：可播放项「播放」置顶（快捷通道），破坏性「从媒体库移除…」置底（遥控器防误触）；「全部标记已看/未看」仅 `isFolder()` 项（文件夹/剧集），电影/视频项无。
- **变更刷新按导航栈顶帧分派**（`reFetchAfterMutation`）：`currentBrowseGuid` 是残留值（进详情/回首页不清空），拿它当当前页依据会误刷——首页删除刷进已脱离视图树的旧浏览容器、文件夹详情里的变更完全刷不到。文件夹详情刷新 = 作废 `folderChildrenGuid` 缓存 + `renderFrame(top)` 整页重建。
- **编辑表单契约**：`getEditDetail` 每字段带 `*_locked` 标记；locked 字段禁用置灰、日期类 locked 不渲染；`content_rating` 带 `content_rating_opts` 时走下拉（嵌套 `showOptionDialog`）。**EditText 默认多行**：遥控器 ENTER 会把换行混进日期/标题/IMDb 等单值字段，必须 `setSingleLine(true)`（实测 `&#10;` 前缀混入日期值）。
- **验证配方坑：uiautomator dump 会裁掉 ScrollView 视口外整节点的辅助树**（部分露出的节点 bounds 被裁到露出部分）。dump 里"少一行"≠代码没渲染，用焦点移动滚动 + 截图确认，别急着改代码。
- **Retrofit 2.6.4 坑**：`@DELETE` 配 `@Body` 运行时抛 `IllegalArgumentException: Non-body HTTP method cannot contain @Body`；带 body 的 DELETE 须用 `@HTTP(method="DELETE", hasBody=true)`。
- **模拟器长按不可模拟**：`adb input keyevent --longpress` 保持时间不足长按阈值；`sendevent` 被 SELinux 拒（production build 无 root）。长按 OK 路径只能真机验证；MENU 键路径与 OK 长按共用同一菜单代码，模拟器用 MENU 键回归。
- **收藏为本地收藏**，不写飞牛服务器，UI 已明示。
- **字体缩放**只作用于代码动态设置的文字（`dimen()` 乘 `fontScale`）；XML 静态字号不跟随但不会裁切。
- **叠加文字不跟主题**：视频/深色 scrim 上的文字（播放器顶栏/控制行/信息面板、hero 衬底 meta、轮播 meta）用 `text_on_scrim` / `text_on_scrim_strong`（深浅主题同值，仅 values/ 定义）。跟主题的令牌在浅色主题下于暗帧上不可见（P3 播放器浅色验证踩实：返回 glyph、顶栏标题、控制行右 pills）。

## 6. 已知边界与待办

- 模拟器无 4K HEVC Main10 与 MPEG-2 解码能力；弹幕服务（默认端口 `9321`）未在测试 NAS 开放，弹幕功能无法端到端验证。
- 电视首页首屏黑边/作品名遮挡：根因未定位（怀疑电视 overscan 或桌面壳裁剪），待真机反馈后排查。
- 维护债：`HomeActivity` ≈4k 行、`PlayerActivity` ≈2k 行；部分列表加载 `onFailure` 仍静默；登录态失效无全局兜底（`AuthInterceptor` 只塞 token，无 401 challenge）。
