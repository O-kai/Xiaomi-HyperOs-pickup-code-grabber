package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 主界面（v4.0.0 视觉重构，按 prototype/index.html 落地）
 *
 * 结构：固定头部（标题 + 版本副标题）+ 内容区 + 贴底导航（首页 / 应用 / 规则 / 设置）。
 *  - 首页：状态卡（体检结论）→ 双统计卡 → 项目版本信息 → 是否有新版本 → 反馈入口
 *  - 应用：通知来源 6 个 App（官方图标）+ 自定义来源 + 写入目标 / 环境适配下拉
 *  - 规则：官方规则集 / 我的规则 / 黑名单（可展开编辑）/ 工具（链路测试、错题本、排查、诊断）
 *  - 设置：提取与写入（写入目标、待办模板、通知取件、冻结免疫直写）/ 个性化（外观、模糊效果、语言）/ 常规 / 帮助与关于
 *
 * 交互约定：所有编辑类操作都在页面内「就地展开」（不用 AlertDialog 承载 EditText——
 * 历史实测部分 ROM 上 dialog window 会吞掉触摸事件），选择类操作用系统单选弹窗。
 */
public class LauncherActivity extends Activity {

    private static final String PREFS = "dedup";
    /** v4.0.3：上次运行过的 versionCode（用来判断「这次是升级」） */
    private static final String KEY_SEEN_VERSION_CODE = "seen_version_code";
    /** v4.0.3：上次运行过的点分版本名（只用于提示文案） */
    private static final String KEY_SEEN_VERSION_NAME = "seen_version_name";
    /** v4.2.1：用户点掉「建议重启」叉叉的版本码（分级提醒用） */
    private static final String KEY_REBOOT_DISMISSED = "reboot_notice_dismissed";
    private static final String KEY_SYS_DIRECT = "sys_direct_write";
    private static final String REPO_URL = "https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber";
    private static final String ISSUES_URL = REPO_URL + "/issues";
    /**
     * 开发者的酷安个人主页。
     *
     * <p>v4.0.3 第二轮：原先指向一个具体帖子（/feed/73558591）——
     * 帖子会沉，链接也会随版本失效，新用户点进去可能看到几年前的动态。
     * 个人主页长期有效，也不会因为换版本而失效。
     */
    private static final String COOLAPK_URL = "https://coolapk.com/u/1222904";
    private static final String CHANGELOG_URL = REPO_URL + "/blob/main/CHANGELOG.md";
    /** 黑名单默认关键词（恢复默认时回填用；唯一来源在 TodoWriter） */
    private static final String BLACKLIST_DEFAULT = TodoWriter.DEFAULT_BLACKLIST;
    /** 来源识别覆盖的快递公司数（菜鸟 / 丰巢 / 京东 / 顺丰 / 中通 / 圆通 / 韵达 / 申通 / 邮政） */
    private static final int IDENTIFY_SOURCES = 9;
    /** 默认待办模板（唯一来源在 TodoWriter，避免两处各抄一份） */
    private static final String TPL_DEFAULT = TodoWriter.TPL_DEFAULT;
    /** 缺作用域时的统一提示文案（Toast 与开关态共用一份，避免两处说法不一致） */
    private static final String NOTI_SCOPE_TOAST =
            "开关虽已打开，但 LSPosed 作用域没勾「系统框架」，\n"
            + "这种状态下通知取件【不会生效】。\n"
            + "请到：LSPosed → 模块 → 取件码助手 → 作用域勾选「系统框架」\n"
            + "（置顶、带推荐标记那一项；旧版叫「Android 系统」），再重启手机。";
    /** 作用域校验节流窗口：同一次打开里 onResume 可能连着触发多次，不必每次都 su+sqlite3 */
    private static final long NOTI_SCOPE_CHECK_INTERVAL = 60_000L;
    /** 前台恢复节流：避免每次从弹窗/设置返回都同时查库、刷组件、跑诊断和查更新。 */
    private static final long RESUME_MAINTENANCE_INTERVAL = 4_000L;

    // ==================== 界面骨架 ====================
    private UiKit.Palette P;
    private int currentTab = 0;
    private final View[] tabViews = new View[4];
    private LinearLayout contentHost;
    private FrameLayout contentArea;
    private LinearLayout navHolder;
    private TextView headerTitle, headerSub;

    // ==================== 首页 ====================
    private LinearLayout pickupCard;
    private LinearLayout pickupRows;
    private TextView pickupCount;
    private LinearLayout heroCard;
    private ImageView heroIcon;
    private TextView heroTitle, heroSub;
    private LinearLayout checklistCard;
    private LinearLayout checklistBox;
    private TextView deployBtn, troubleshootBtn;
    /** v4.0.2 第三轮：清单里的「点击体检」按钮（手动跑完整校验） */
    private TextView healthBtn;
    /** 清单底部的操作区（体检 / 部署 / 排查向导） */
    private LinearLayout healthActionsBox;
    /** v4.3：新用户「开始配置」引导入口（未完全就绪时显示） */
    private TextView guideBtn;
    /** 4.1：一键链路测试入口（从「规则 → 工具」移到首页） */
    private LinearLayout chainTestBtn;
    /** 4.2：自定义模板的占位符说明卡（选「自定义」时显示） */
    private LinearLayout tplVarHelp;

    /** 4.0 Stage 2.1：本地库变更监听（前台实时刷新待取件卡） */
    private PickupRepository.ChangeListener pickupListener;

    /** 4.0：界面是否已经建好。首启模式选择时不建界面，生命周期回调要跳过视图操作。 */
    private boolean uiReady = false;

    /** 4.0：简洁模式——单页（首页内容 + 反馈），不建另外三个 Tab。 */
    private boolean simpleMode = false;
    /** 更新说明只在本次进程里试探一次 */
    private boolean whatsNewChecked;
    /** 底栏渐隐遮罩（简洁模式无底栏，需要一起隐藏）。 */
    private View navScrim;
    /**
     * 底栏渐隐遮罩的高度（dp）。
     *
     * <p>它同时是「内容底部要留多少空白」的基准：内容底部留白必须 ≥ 遮罩高度，
     * 否则最后一张卡片滚到底时仍然在遮罩下面（被底栏压住、也点不到）。
     */
    /**
     * 底部渐隐遮罩的高度（dp）。
     *
     * <p>它同时是「内容区底部要预留多少」的唯一标尺——
     * 预留小于遮罩高度，最后一张卡就会被底栏吞掉（4.0 踩过这个坑）。
     *
     * <p>平面底栏只需覆盖底部导航和手势区域，保留短渐隐带，避免滚到底出现大块纯色空白。
     */
    /** 底栏渐隐遮罩的高度（dp）——只影响视觉，不影响滚动 */
    private static final int NAV_SCRIM_DP = 104;
    /**
     * 页面内容的底部留白（dp）。必须比遮罩更高：
     * 留白只是「能滚多远」，遮罩是「盖住多高」，两者相等时最后一行的下边缘
     * 正好抵在遮罩上沿，手指点下去会先被底栏接走。
     *
     * <p>平面 60dp 底栏加 18dp 手势安全区后，128dp 足够让最后一行完整露出。
     */
    private static final int NAV_CONTENT_BOTTOM_DP = 128;
    /** 简洁模式右上角的「进阶模式 ›」入口。 */
    private TextView modeSwitch;

    /** 4.0 Stage 2.1：体检结果缓存，避免每次 onResume 都 su（Magisk 会反复弹授权） */
    private static final long HEALTH_CACHE_TTL = 120_000L;
    private volatile List<Diagnostics.Check> lastHealthChecks;
    private volatile boolean lastHealthOk;
    private volatile boolean lastHealthDeploy;
    private volatile String lastHealthErr;
    private volatile long lastHealthAt;
    /** 体检并发控制：只允许最新一次请求写入结果，自动轻量不抢占进行中的完整体检 */
    private long healthReqSeq;
    private boolean healthFullRunning;
    /**
     * v4.0.1：上一次体检是不是「完整体检」。
     *
     * <p>用来区分措辞——轻量体检只覆盖 2 项，不能说成「N 项全部通过」。
     */
    private volatile boolean lastHealthFull;
    private long lastResumeMaintenanceAt;

    // ==================== 应用 ====================
    private TextView backendValue, envValue, extraSummary;
    /** v4.6：「取件码写入目标」整行（用于切换后就地刷新） */
    private LinearLayout backendRowRef;
    /** v4.6：该行右侧值视图的容器（放「自动/手动 · 目标名」组合 View） */
    private LinearLayout backendValueHolder;
    private LinearLayout extraBox;

    // ==================== 规则 ====================
    private TextView urSubView, urBadgeView;
    private TextView blPreview;
    private LinearLayout blActionRow, blBtnRow;
    private EditText blEdit;

    // ==================== 设置 ====================
    private UiKit.Switch notiSw, sdwSw, netSw, pickupNotifySw;
    /** 取件码通知行（开关切换后要刷新副标题） */
    private LinearLayout pickupNotifyRow;
    /** 「外观」行（主题/配色变化后要刷新副标题） */
    private LinearLayout appearanceRow;
    /** 「超级岛」「背屏」两行：两个独立开关（默认都关） */
    private LinearLayout islandRow, rearRow;
    /** 「允许联网检查」行（开关变化后要刷新副标题） */
    private LinearLayout updateRow;
    /** 设置页「界面字号」「保留来源原文」两个入口暂时隐藏：实现与偏好保留，后续可随时恢复。 */
    private static final boolean SHOW_UI_FONT_OPTION = false;
    private static final boolean SHOW_RAW_KEEP_OPTION = false;
    /** 「保留来源原文」行（开关变化后要刷新副标题） */
    private LinearLayout rawKeepRow;
    /** 「官方规则集」行（联网开关变化后要刷新副标题/徽标） */
    private LinearLayout ruleRowRef;
    /** 写入目标弹窗里的「配置 Obsidian 库…」按钮（仅在 Obsidian 待办开启时显示） */
    private View obsidianConfigBtn;
    /** 本地记录管理（保留期 / 导出导入 / 清理），与取件记录页共用实现 */
    private final RecordManager recordManager = new RecordManager(this);
    private TextView notiScopeHintView;
    private LinearLayout sdwRow;
    private TextView tplValueView, tplPreviewText;
    /** v4.0.3：「写入格式」整张卡——「仅内部记录」（不写系统待办）时它没有意义，需要整张隐藏 */
    private LinearLayout tplCardRef;
    private LinearLayout tplPreview;          // 预览容器：标签 + 矢量图标 + 文本
    private ImageView tplPreviewIcon;
    private LinearLayout tplEditorBox, tplBtnRow;
    private EditText tplEdit;
    private TextView tplEditBtn;
    private final List<TextView> modeBtns = new ArrayList<>(3);
    private final int[] modeIds = { TodoWriter.MODE_MIN, TodoWriter.MODE_FULL, TodoWriter.MODE_CUSTOM };
    private int currentMode = TodoWriter.MODE_FULL;

    // ==================== 运行状态 ====================
    private Boolean notiScopeBlocked = null;
    private boolean notiSwitchOn = false;
    private long lastNotiScopeCheck = 0L;
    private boolean healthAllOk = false;
    /** v4.0.2 第三轮：本次体检是不是用户手动点的（决定体检后清单要不要保持展开） */
    private boolean healthManual = false;

    // ================================================================
    //  创建
    // ================================================================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // v4.0：先定主题再 setContentView，否则会先按浅色建界面
        UiKit.applyTheme(this);
        super.onCreate(savedInstanceState);
        P = UiKit.palette(this);

        // v4.2.1：长按图标 →「添加小部件」走的是静态快捷方式（res/xml/shortcuts.xml），
        // 它只能指向一个已导出的 Activity，所以先落到本页，再转交给小组件页。
        // 不 finish()：返回键回到主界面，比直接退出 App 自然。
        if (savedInstanceState == null && getIntent() != null
                && WidgetPin.ACTION_ADD_WIDGET.equals(getIntent().getAction())) {
            try {
                startActivity(new Intent(this, WidgetSettingsActivity.class)
                        .putExtra(WidgetPin.EXTRA_AUTO_PIN, true));
            } catch (Throwable ignored) { }
        }

        currentMode = getSharedPreferences(PREFS, MODE_PRIVATE).getInt("todo_mode", TodoWriter.MODE_FULL);
        if (savedInstanceState != null) currentTab = savedInstanceState.getInt("tab", 0);

        PickupExtractor.init(this);
        UpdateCenter.maybeCheck(this);
        // v4.0.2 第八轮：部署位置迁到应用私有目录后，升级上来的用户需要补齐文件。
        // 纯文件拷贝、不开线程池也不碰 root —— 打开 App 绝不会因此弹授权框。
        new Thread(() -> {
            try { Repair.ensureInstalledSilently(this); } catch (Throwable ignored) { }
        }, "pickup-ensure-sqlite").start();
        ProcessSync.pushThrottled(this);
        // v4.0.3 第二轮：内部记录开着、Provider 却被停用，说明状态不一致
        // （可能来自旧版本的误操作），放回来。关着的时候不碰——那时它本就该是停用的。
        if (LocalRecord.isOn(this) && !WidgetPresence.isEnabled(this)) {
            LocalRecord.restoreWidget(this);
        }
        // v4.0.3：记录管理（保留期 / 导入导出 / 清理 / 导入历史）改到
        // 「取件记录 → 管理」这一个入口，设置页不再重复列出。
        // 数据变化后要刷新首页的待取件卡片——RecordManager 之前没人回调，
        // notifyChanged() 是空转的，导入历史后首页数字不会更新。
        recordManager.setOnChanged(this::refreshPickupCard);
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1001);
        }
        // v4.1.0：荣耀侧优先用 CalendarProvider 写待办（这条路不需要 root），
        // 首次打开时问一次日历权限。用户拒绝也不影响后续的 root 直写路径，
        // 所以这里不拦、不提示、不重复弹。
        if (NotesBackend.BACKEND_HONOR_TODO.equals(NotesBackend.detect(this))) {
            Honor.requestCalendarPermission(this, 1002);
        }

        // 4.0 双模式：首次启动先让用户选「简洁 / 完整」。
        // 简洁模式不是另一个 Activity，而是同一套首页组件的单页形态——
        // 这样规则集、写入目标、写入格式、链路测试只有一份实现，不会两套逻辑漂移。
        String uiMode = UiMode.get(this);
        if (uiMode == null) {
            showModeChooser();
            return;
        }
        simpleMode = UiMode.SIMPLE.equals(uiMode);

        // 页面骨架：头部（固定）+ 内容区（可滚动，随 Tab 切换）+ 底栏
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(P.bg);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(20), dp(14), dp(20), dp(6));
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        headerTitle = UiKit.text(this, "取件码助手", 26f, UiKit.INK);
        headerTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleRow.addView(headerTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // v4.0.1：移除右上角的「进阶模式 ›」入口。
        // 用户要求把它移到页面最下方——「离开简洁模式」是页尾动作，
        // 放在标题栏里既占位置，又容易让人以为是另一个功能。
        modeSwitch = UiKit.text(this, "进阶模式 ›", 13f, P.accent);
        modeSwitch.setPadding(dp(12), dp(8), 0, dp(8));
        modeSwitch.setVisibility(View.GONE);
        modeSwitch.setOnClickListener(v -> showModeSwitchDialog());
        header.addView(titleRow);
        headerSub = UiKit.text(this, "", 13f, UiKit.INK3);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.setMargins(0, dp(5), 0, 0);
        header.addView(headerSub, subLp);
        // v4.7：头部是「项目版本信息」的入口。
        //
        // v4.0.3：只保留在【设置】页。用户原话：「在首页、通知提取、高级规则这 3 个页面，
        // 点击顶部的头部，就不要弹出来这个内容了；设置页依然保留。」
        // 理由很实在——那三页的标题写着功能名，点它弹版本号是纯粹的意外行为。
        View.OnClickListener verEntry = v -> {
            // v4.2.1：设置页点名字 → 项目版本信息；首页点名字无反应（用户明确要求）。
            if (currentTab == 3) showVersionDialog();
        };
        headerTitle.setOnClickListener(verEntry);
        // v4.2.1 收口：更新日志**只在首页版本号位置**弹。
        // 之前 headerSub 是全页面共用的 TextView，绑定后通知提取/高级规则/设置页点小字
        // 都会弹更新日志——那三页的小字是功能说明，点它弹版本日志是意外行为。
        // 现在按当前页签分派：首页→更新日志；设置页→版本信息；其余页→无反应。
        headerSub.setOnClickListener(v -> {
            if (currentTab == 0) {
                showWhatsNew(false);
            } else if (currentTab == 3) {
                showVersionDialog();
            }
        });
        header.setOnClickListener(verEntry);
        page.addView(header);

        // 底栏固定在内容区底部，内容通过底部安全留白避开导航。
        contentArea = new FrameLayout(this);
        contentHost = new LinearLayout(this);
        contentHost.setOrientation(LinearLayout.VERTICAL);
        contentArea.addView(contentHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 底部渐隐遮罩：底栏所在的整段先铺满页面底色（完全不透），再往上柔和过渡到透明——
        // 既保证半透明底栏里不出现卡片文字残影，又保留"内容从底栏下方滚过"的悬浮观感
        navScrim = new View(this);
        GradientDrawable scrimBg = new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{ P.bg, P.bg, P.bg & 0x00FFFFFF });
        // 4.0 Stage 2.1：底栏覆盖区必须是【实底】。
        // 原实现只给 55% 底色，85% 半透明的底栏叠上去后，下面的卡片文字仍能透出来，
        // 真机截图里「一键链路测试」与底栏文字撞在一起。现在改为：
        //   0 → 0.42 实底（盖住底栏本体，约 55dp）
        //   0.42 → 1 柔和淡出（保留「内容从底栏下滚过」的悬浮感）
        // v4.0.3：实底比例 0.55 → 0.42。遮罩总高已从 188 收到 132，
        // 再按原来的 0.55 算实底仍有 72dp，滚到底还是能看到一块生硬的空白。
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            scrimBg.setColors(new int[]{ P.bg, P.bg, P.bg & 0x00FFFFFF },
                    new float[]{ 0f, 0.42f, 1f });
        }
        navScrim.setBackground(scrimBg);
        FrameLayout.LayoutParams scrimLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(NAV_SCRIM_DP));
        scrimLp.gravity = Gravity.BOTTOM;
        contentArea.addView(navScrim, scrimLp);

        navHolder = new LinearLayout(this);
        navHolder.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams navLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        navLp.gravity = Gravity.BOTTOM;
        contentArea.addView(navHolder, navLp);   // 后加 = 在遮罩之上

        page.addView(contentArea, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(page);

        // 四个 Tab 只构建一次：切换时换子视图，控件引用始终有效（体检刷新等后台回调不会打到废弃视图上）。
        // 简洁模式只建首页（含规则集/写入目标/写入格式/链路测试/反馈），不建通知提取与高级规则。
        tabViews[0] = buildHomeContent(simpleMode);
        if (!simpleMode) {
            tabViews[1] = buildAppsTab();
            tabViews[2] = buildRulesTab();
            tabViews[3] = buildSettingsTab();
        } else {
            modeSwitch.setVisibility(View.VISIBLE);
            navHolder.setVisibility(View.GONE);
            if (navScrim != null) navScrim.setVisibility(View.GONE);
        }

        // 进阶模式恢复上次停留的 Tab；简洁模式只有首页
        showTab(simpleMode ? 0 : currentTab);
        uiReady = true;
        refreshHealth();
        refreshUserRuleCard();
        renderNotiSwitchUi();

    }

    /**
     * 首次启动的模式选择。
     *
     * 不做成单独引导页：一次弹窗、两句话讲清差别即可，
     * 选错也能在「设置 → 界面模式」里改回来，不制造额外门槛。
     */
    private void showModeChooser() {
        UiKit.applySystemBars(this);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(P.bg);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(dp(24), dp(28), dp(24), dp(28));

        // 品牌区
        TextView brand = UiKit.text(this, "取件码助手", 26f, P.navInk);
        brand.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        root.addView(brand);

        TextView tagline = UiKit.text(this, "把取件码放好，取件时一眼看到", 13f, P.label);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMargins(0, dp(6), 0, 0);
        root.addView(tagline, tlp);

        // 说明区
        TextView title = UiKit.text(this, "选择使用方式", 21f, P.navInk);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(0, dp(36), 0, 0);
        root.addView(title, hlp);

        TextView sub = UiKit.text(this, "两种模式数据共享，之后可在设置里随时切换", 12.5f, P.label);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, dp(8), 0, 0);
        root.addView(sub, slp);

        // 左右两张模式卡（按钮分别在各自卡片底部，形成左一个右一个）
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, dp(20), 0, 0);
        root.addView(row, rlp);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cardLp.setMargins(0, 0, dp(6), 0);
        row.addView(buildModeCard(true), cardLp);

        LinearLayout.LayoutParams cardLp2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cardLp2.setMargins(dp(6), 0, 0, 0);
        row.addView(buildModeCard(false), cardLp2);

        // 底部说明
        TextView foot = UiKit.text(this, "可随时在「设置 → 界面模式」切换", 11.5f, P.muteInk);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.setMargins(0, dp(22), 0, 0);
        root.addView(foot, flp);

        sv.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(sv);

        // 入场动画：从下往上轻推 + 淡入
        root.setAlpha(0f);
        root.setTranslationY(dp(18));
        root.animate().alpha(1f).translationY(0f).setDuration(240).start();
    }

    /**
     * 模式选择卡：图标 + 标题 + 说明 + 底部按钮。
     * 简洁模式用主色实心按钮（推荐），进阶模式用浅色底按钮，保持同一套 UiKit 视觉。
     */
    private View buildModeCard(boolean simple) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));

        GradientDrawable cardBg = UiKit.bg(P.card, this, 12);
        cardBg.setStroke(dp(1), simple ? P.accent : P.line);
        card.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x14000000), cardBg, null));
        card.setElevation(0f);

        // 图标：简洁=主色实心，进阶=浅色底
        LinearLayout iconWrap = new LinearLayout(this);
        iconWrap.setGravity(Gravity.CENTER);
        iconWrap.setBackground(UiKit.bg(simple ? P.accent : P.accentSoft, this, 13));
        ImageView icon = UiKit.icon(this,
                simple ? R.drawable.ic_home : R.drawable.ic_grid, 22,
                simple ? P.onAccent : P.accentInk);
        iconWrap.addView(icon);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(iconWrap, new LinearLayout.LayoutParams(dp(40), dp(40)));
        if (simple) {
            View gap = new View(this);
            head.addView(gap, new LinearLayout.LayoutParams(0, 1, 1f));
            TextView rec = UiKit.badge(this, "推荐", P.accentSoft, P.accentInk);
            head.addView(rec);
        }
        card.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = UiKit.text(this,
                simple ? "一页全包" : "四个页面分区", 15.5f, P.navInk);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMargins(0, dp(12), 0, 0);
        card.addView(title, tlp);

        TextView desc = UiKit.text(this,
                simple ? "取件信息、官方规则、写入格式、链路测试都在一页"
                        : "通知提取、高级规则、诊断与外观分开设置",
                11.5f, P.muteInk);
        desc.setLineSpacing(dp(2), 1f);
        desc.setMinLines(3);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.setMargins(0, dp(6), 0, 0);
        card.addView(desc, dlp);

        TextView btn = UiKit.text(this,
                simple ? "用简洁模式" : "用进阶模式", 13.5f,
                simple ? P.onAccent : P.accentInk);
        btn.setGravity(Gravity.CENTER);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setPadding(0, dp(11), 0, dp(11));
        GradientDrawable btnBg = UiKit.bg(simple ? P.accent : P.accentSoft, this, 13);
        int ripple = simple
                ? UiKit.alpha(P.onAccent, 0.22f)
                : 0x22000000;
        btn.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(ripple),
                btnBg, null));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(0, dp(16), 0, 0);
        card.addView(btn, blp);

        View.OnClickListener pick = v -> chooseMode(simple ? UiMode.SIMPLE : UiMode.ADVANCED);
        card.setOnClickListener(pick);
        btn.setOnClickListener(pick);
        return card;
    }

    private void chooseMode(String mode) {
        UiMode.set(this, mode);
        recreate();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("tab", currentTab);
    }

    /** 窗口拿到焦点时再弹（这时弹窗才能稳定挂上去） */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // v4.2.1：新安装 / 更新后第一次打开，弹一次更新说明。
        // 必须等窗口真的有焦点再弹——在 onCreate 里 post 一个延时，
        // 冷启动时偶尔会挂到一个还没就绪的窗口上，弹窗直接不见。
        if (hasFocus && uiReady && !whatsNewChecked) {
            whatsNewChecked = true;
            maybeShowWhatsNew();
        }
    }

    /** 切换 Tab：换内容 + 重建底栏选中态 + 更新头部标题 */
    private void showTab(int index) {
        currentTab = index;
        contentHost.removeAllViews();
        contentHost.addView(tabViews[index], new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // 4.1：Tab 名「应用」→「来源」（页面内容是"哪些 App 的通知会被读取"，
        // 叫「应用」容易与「写入目标 App」混淆）
        String[] titles = { "取件码助手", "通知提取", "高级规则", "设置" };
        headerTitle.setText(simpleMode ? "取件码助手" : titles[index]);
        headerSub.setText(headerSubtitle(simpleMode ? 0 : index));

        if (simpleMode) return;
        navHolder.removeAllViews();
        LinearLayout bar = UiKit.tabbar(this, P, UiKit.navBlur(this), index, this::showTab);
        navHolder.addView(bar, UiKit.tabbarLp(this));

        // v4.0.1：进入「通知提取」页时才查 LSPosed 作用域。
        // 这一步要走 su（读 LSPosed 配置库），会触发 Magisk 的
        // 「已授予超级用户权限」提示——放在这里，既不打扰每次打开 App 的人，
        // 又能保证进这一页的人看到准确的「通知能不能用」判断。
        if (index == 1) {
            checkNotiHookScopeAsync(false);
        }
    }

    /**
     * v4.3：每个 Tab 的头部副标题——只做这一页的信息归总，不再四个页面共用一句。
     *
     * 写法思路：首页给版本与定位（新用户第一次看到，需要知道这是什么）；
     * 其余三页给「这一页在干什么」的一句话总结。
     *
     * <p>v4.0.1：首页这一行改成两段不同样式——
     * 版本号用中灰半粗（「V4.0.0」），署名用更浅的灰与更小的字号（「design by 欧锴」）。
     * 之前是一整串同色同字号，署名和版本号混在一起看不出层次。
     */
    private CharSequence headerSubtitle(int index) {
        switch (index) {
            case 0:
                return versionSubtitle();
            case 1:
                return "从 App 通知里提取取件码 · 短信通道不受此限制";
            case 2:
                return "官方规则之外的自定义识别规则 · 一般无需改动";
            case 3:
                return "外观、更新、排查与关于";
            default:
                return "";
        }
    }

    /**
     * 首页副标题：「V4.0.0 · design by 欧锴」。
     *
     * <p>版本号与署名用不同字号与颜色：版本号是信息主体（半粗、中灰），
     * 署名是次要信息（小一号、浅灰），中间用「·」分隔。
     */
    private CharSequence versionSubtitle() {
        String ver = appVersionLabel();
        String credit = "design by 欧锴";
        String sep = "  ·  ";
        String all = ver + sep + credit;

        android.text.SpannableString ss = new android.text.SpannableString(all);
        // 版本号：半粗 + 主文字色
        ss.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                0, ver.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ss.setSpan(new android.text.style.ForegroundColorSpan(UiKit.INK2),
                0, ver.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ss.setSpan(new android.text.style.RelativeSizeSpan(1.06f),
                0, ver.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        // 署名：小一号 + 浅灰
        int creditStart = ver.length() + sep.length();
        ss.setSpan(new android.text.style.ForegroundColorSpan(UiKit.INK3),
                creditStart, all.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ss.setSpan(new android.text.style.RelativeSizeSpan(0.9f),
                creditStart, all.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return ss;
    }

    private void rebuildUi() {
        recreate();
    }

    private ScrollView scrollPage() { return scrollPage(true); }

    /**
     * @param fill 内容不足视口时是否撑满。首页传 false：
     *             fillViewport 会把内容撑到视口高度，连带吃掉 bottom padding 的滚动空间，
     *             导致最后一张「一键链路测试」卡滚到底仍贴着底栏 scrim（看起来被挡住）。
     */
    private ScrollView scrollPage(boolean fill) {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setHorizontalScrollBarEnabled(false);
        sv.setFillViewport(fill);
        sv.setClipToPadding(false);
        // 底部留出底栏高度 + 呼吸空间，保证最后一张卡能完整滚到遮罩上方。
        // 留白要比遮罩更高一截（见 NAV_CONTENT_BOTTOM_DP 的说明）——
        // 之前两者都取 NAV_SCRIM_DP，最后一张卡片（首页的「一键链路测试」）
        // 滚到底时仍然压在遮罩下面，看起来像被底栏吞掉一半，也点不到。
        // 内容越长（待取件卡片 + 写入格式编辑器都展开）越容易撞上。
        sv.setPadding(dp(18), dp(4), dp(18), bottomSafePadding(NAV_CONTENT_BOTTOM_DP));
        return sv;
    }

    // ================================================================
    //  首页
    // ================================================================

    private View buildHomeTab() {
        return buildHomeContent(false);
    }

    /**
     * 升级后的一次性提示（v4.0.3）。
     *
     * <p><b>为什么需要</b>：本模块的抓取逻辑跑在 {@code system_server} 里，
     * 由 LSPosed 在<b>进程启动时</b>注入。用户装完新版本不重启的话，
     * 系统进程里跑的还是旧代码——新功能不生效、修好的 bug 也还在，
     * 很容易被当成「更新没用」。这个提示只出现一次，说清楚就行。
     *
     * <p><b>怎么判断「是升级」</b>：只看偏好里的历史版本是不够的——
     * 从没有这个键的旧版本（≤4.0.2）升上来时，键是空的，会被误判成首次安装。
     * 所以再用 {@code lastUpdateTime - firstInstallTime} 兜一层：
     * 明显大于 0 就说明这台机器上装过更早的版本。
     *
     * <p>首次安装不提示（没有「升级」这回事）；点关闭后记住当前版本，不再出现。
     */
    /**
     * system_server 里的模块代码是不是「安装之后加载的」（v4.1.0）。
     *
     * <p>LSPosed 只在进程启动时注入，而 system_server 只在开机时启动一次——
     * 所以「本次开机时间晚于 APK 安装时间」就等于「系统进程里跑的是新代码」，
     * 不需要重启。反过来，装完还没重启过，就该提示一次。
     *
     * <p>这里不用写标记文件：system_server 是 system uid，
     * 没法往 App 的私有目录里写东西（试过，静默失败）。
     */
    // 作用域引导：每个版本只在第一次打开时查一次（查作用域要 su，
    // 不能每次启动都弹 Magisk 授权），勾齐或点过「稍后」就不再打扰。
    private static final String KEY_SCOPE_GUIDE_VER = "scope_guide_version";
    private static final String KEY_SCOPE_GUIDE_SNOOZE = "scope_guide_snooze_until";
    private boolean scopeGuideStarted = false;

    /**
     * 首启引导（v4.1.0）：LSPosed 的作用域里「Android 系统」排在列表最底部、
     * 不带「推荐应用」标记，新用户按推荐勾完 5 项就开始用，结果什么都抓不到。
     *
     * <p>这里只在缺项时提示一次，讲清楚「它在最底下、没有推荐标记」，
     * 并给一个直达 LSPosed 的按钮。不改任何系统配置，只做提醒和指路。
     */
    private void maybeGuideMissingScope() {
        if (scopeGuideStarted || !FrameworkClient.connected()) return;
        scopeGuideStarted = true;
        final int cur = AppVersion.code(this);
        if (cur <= 0) return;
        final android.content.SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (sp.getInt(KEY_SCOPE_GUIDE_VER, 0) == cur) return;                 // 这个版本查过了
        if (System.currentTimeMillis() < sp.getLong(KEY_SCOPE_GUIDE_SNOOZE, 0L)) return;

        new Thread(() -> {
            Repair.LsposedStatus st;
            try {
                st = Repair.lsposedStatus(LauncherActivity.this);
            } catch (Throwable t) {
                return;   // 读不到就不打扰（多半是没 root / 没授权）
            }
            // 只有「库读到了、模块已启用、确实缺项」才提示；
            // 读不到配置库不等于没勾，按既有原则不据此断言。
            if (!st.scopeReadable || !st.moduleEnabled) {
                scopeGuideStarted = false;
                return;
            }
            if (st.missingScope == null || st.missingScope.trim().isEmpty()) {
                sp.edit().putInt(KEY_SCOPE_GUIDE_VER, cur).apply();
                return;
            }
            final String missing = st.missingScope;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                showScopeGuide(missing, cur, sp);
            });
        }, "scope-guide").start();
    }

    private void showScopeGuide(String missing, int cur, android.content.SharedPreferences sp) {
        // 包名 -> 用户能认出来的名字；顺序按 LSPosed 列表里的位置排
        StringBuilder sb = new StringBuilder();
        sb.append("这几项还没勾：\n");
        for (String p : missing.split("、")) {
            sb.append("· ").append(friendlyScopeName(p.trim())).append("\n");
        }
        // 注意：不能用 contains——"com.android.providers.telephony" 里也含 android，
        // 会把「只少了短信存储」误判成「少了框架」。
        boolean missingFramework = hasScopeToken(missing, "android") || hasScopeToken(missing, "system");
        if (missingFramework) {
            sb.append("\n")
                    .append("**系统框架**（英文 system）是让模块进入系统进程的那一项，")
                    .append("短信、通知都从那里经过；新版 LSPosed 把它置顶并标了「推荐应用」。\n")
                    .append("如果你的列表里还有一个「Android 系统」（英文 android），")
                    .append("API 102 请勾选 system；android 只代表系统应用进程。\n");
        } else {
            sb.append("\n")
                    .append("这些项在作用域列表里都能搜到；漏勾时模块会显示已激活、但对应功能不生效。\n");
        }
        sb.append("\n勾齐后重启手机，回来点「我已勾好」重新检查。");

        UiKit.dialog(this, P, R.drawable.ic_shield, "还差几项才能用",
                sb.toString().replace("**", ""), null,
                UiKit.primary("打开 LSPosed", () -> {
                    openLsposedManager();
                    // 从管理器回来后允许再查一次：把「本版本已查过」清掉
                    sp.edit().putInt(KEY_SCOPE_GUIDE_VER, 0).apply();
                    scopeGuideStarted = false;
                }),
                UiKit.ghost("重新检查", () -> {
                    sp.edit().putInt(KEY_SCOPE_GUIDE_VER, 0).apply();
                    scopeGuideStarted = false;
                    maybeGuideMissingScope();
                }),
                UiKit.ghost("稍后再说", () -> sp.edit()
                        .putInt(KEY_SCOPE_GUIDE_VER, cur)
                        .putLong(KEY_SCOPE_GUIDE_SNOOZE, System.currentTimeMillis() + 24L * 3600_000L)
                        .apply()));
    }

    /** 缺项串（顿号分隔）里是否有某一项——按整项比对，不做子串匹配 */
    private static boolean hasScopeToken(String missing, String pkg) {
        if (missing == null) return false;
        for (String p : missing.split("、")) {
            if (pkg.equals(p.trim())) return true;
        }
        return false;
    }

    /** 包名转成人话；认不出的原样显示，总比不提示强 */
    private String friendlyScopeName(String pkg) {
        // 截图里能看到两条：置顶的「系统框架」(system) 与列表里的「Android 系统」(android)。
        // API 102 的系统进程作用域必须为 system。
        // 新版 LSPosed 认 system，且会给它打「推荐应用」标记。
        if ("system".equals(pkg)) return "系统框架（置顶那一项，带推荐标记）";
        // 只在「框架项缺失」时才会显示到这一行——优先让用户勾带推荐标记的那个
        if ("android".equals(pkg)) return "Android 系统应用（不能替代系统框架）";
        if ("com.android.phone".equals(pkg)) return "电话";
        if ("com.android.mms".equals(pkg)) return "短信";
        if ("com.android.messaging".equals(pkg)
                || "com.google.android.apps.messaging".equals(pkg)) return "短信";
        if (Honor.PKG_MMS.equals(pkg)) return "信息（荣耀）";
        if ("com.android.providers.telephony".equals(pkg)) return "电话和短信存储";
        // v4.1.0：桌面进程 —— 用来读小组件在桌面上的真实像素位置
        if ("com.miui.home".equals(pkg)) return "系统桌面";
        if ("com.hihonor.home".equals(pkg)) return "系统桌面（荣耀）";
        if (pkg != null && (pkg.contains("launcher") || pkg.endsWith(".home"))) {
            return "系统桌面";
        }
        if (NotesBackend.PKG_XIAOMI.equals(pkg)) return "小米笔记";
        if (NotesBackend.PKG_COLOROS_NOTE.equals(pkg)) return "ColorOS 便签";
        return pkg;
    }

    /** 尽量直接把用户送到 LSPosed 管理器；找不到就告诉他从哪进 */
    private void openLsposedManager() {
        String[] pkgs = {"org.lsposed.manager", "io.github.lsposed.manager",
                "org.lsposed.manager.debug"};
        for (String pkg : pkgs) {
            try {
                android.content.Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
                if (i != null) {
                    i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    return;
                }
            } catch (Throwable ignored) { }
        }
        Toast.makeText(this,
                "没找到 LSPosed 管理器入口——从 LSPosed 的通知或快捷方式打开，"
                        + "再进「模块 → 取件码助手 → 作用域」",
                Toast.LENGTH_LONG).show();
    }

    private boolean systemHookFresh(long lastUpdateTime) {
        if (lastUpdateTime <= 0) return false;
        try {
            long uptime = android.os.SystemClock.elapsedRealtime();
            long bootWallClock = System.currentTimeMillis() - uptime;
            // 留 5 秒余量：安装动作与开机时间都可能被取整
            return bootWallClock > lastUpdateTime + 5_000L;
        } catch (Throwable t) {
            return false;
        }
    }

    private void maybeAddUpgradeNotice(LinearLayout box) {
        final int cur = AppVersion.code(this);
        if (cur <= 0) return;
        final String curName = AppVersion.dotted(this);

        android.content.SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        final int seen = sp.getInt(KEY_SEEN_VERSION_CODE, 0);
        final String seenName = sp.getString(KEY_SEEN_VERSION_NAME, "");

        // v4.0.3：首次安装也要提示。
        //
        // 用户原话：「只要安装了 4.0.3 版本的 APP，安装完之后就要弹出来一次重启提示。
        // 因为很多其他用户可能是 3.1.0 版本，不是非得是 4.0.2 升级到 4.0.3。」
        // 而且首次安装本来也必须重启——LSPosed 只在进程启动时注入，
        // 不重启的话用户会以为「装完就能用」，结果什么都抓不到。
        boolean upgraded = false;
        long lastUpdateTime = 0L;
        try {
            android.content.pm.PackageInfo pi = getPackageManager()
                    .getPackageInfo(getPackageName(), 0);
            upgraded = pi.lastUpdateTime - pi.firstInstallTime > 60_000L;
            lastUpdateTime = pi.lastUpdateTime;
        } catch (Throwable ignored) { }
        // v4.4.x 起按「hook 纪元」判定（RebootNotice.HOOK_EPOCH_CODE）：
        //   · 已重启（开机晚于安装）→ 不显示，并清掉 dismissed；
        //   · 从 hook 比当前旧的版本升上来（seenCode < HOOK_EPOCH_CODE）→ 显示，
        //     且点叉后仍会提醒，直到用户真的重启（hook 跑在系统进程，不重启不生效）；
        //   · 同一 hook 纪元内升级（如 440 → 441 只改 App 内代码）→ 不提示；
        //   · 首次安装（seenCode == 0）→ 一律提示。见 RebootNotice.shouldNotify()。
        // 判定逻辑和文档见 docs/REBOOT-NOTICE.md。
        if (systemHookFresh(lastUpdateTime)) {
            sp.edit().putInt(KEY_SEEN_VERSION_CODE, cur)
                    .putString(KEY_SEEN_VERSION_NAME, curName)
                    .putInt(KEY_REBOOT_DISMISSED, 0).apply();
            return;
        }
        final boolean needReboot = RebootNotice.shouldNotify(seen);
        if (!needReboot) {
            sp.edit().putInt(KEY_SEEN_VERSION_CODE, cur)
                    .putString(KEY_SEEN_VERSION_NAME, curName).apply();
            return;
        }
        final boolean firstInstall = seen == 0 && !upgraded;

        final String head;
        if (seen != 0 && seenName != null && !seenName.isEmpty()) {
            head = "V" + seenName + " → V" + curName;
        } else {
            // seen==0：可能是真·首次安装，也可能是从没写过这个键的旧版本升上来（版本跳跃）
            head = (upgraded ? "已更新到 V" : "已安装 V") + curName;
        }

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(UiKit.bg(P.chipBg, this, 14));
        card.setPadding(dp(14), dp(11), dp(8), dp(11));

        ImageView ic = UiKit.icon(this, R.drawable.ic_refresh, 18, P.accentInk);
        card.addView(ic);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.setMargins(dp(10), 0, dp(6), 0);

        TextView t = UiKit.text(this, head + " · 建议重启一次", 13f, P.accentInk);
        t.setTypeface(null, Typeface.BOLD);
        col.addView(t);

        // v4.2.1：升级提示说清「哪些已生效、哪些要重启才换」，措辞通用，
        // 不再写死某一版的具体改动（之前写 4.2.0 的小组件/作用域，升到 4.2.1 就不准了）。
        // 能走到这里的都是「确实需要重启」的升级，统一多说一句「重启后这条自动消失」，
        // 让用户理解关掉叉叉后还会再出现是设计如此，不是 bug。
        // v4.3.1：把「一键链路测试能过、实际收不到」这句提前说给用户——
        // issue #23 就是这么困惑的（测试跑在 App 内新代码，真实短信走系统进程旧代码）。
        // 只放在这张可以关掉的提示卡里，不做成首页红色异常态。
        TextView sub = UiKit.text(this,
                firstInstall
                        ? "LSPosed 要在重启后才会注入本模块；首次使用请先勾选作用域，"
                        + "尤其带「推荐应用」标记的「系统框架」那项"
                        : "短信和通知的识别代码要重启才换。没重启时「一键链路测试」能通过，"
                        + "但实际收发可能抓不到。重启后这条自动消失。",
                11.5f, P.label);
        sub.setLineSpacing(dp(1), 1f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, dp(3), 0, 0);
        col.addView(sub, slp);
        card.addView(col, clp);

        TextView close = UiKit.text(this, "✕", 13f, P.muteInk);
        close.setGravity(Gravity.CENTER);
        close.setPadding(dp(10), dp(8), dp(10), dp(8));
        close.setOnClickListener(v -> {
            // 记下用户主动关闭的版本（仅作记录）。
            // 能显示这张卡的升级都是「跨过了 hook 改动」的关键升级，
            // 所以下次冷启动仍会提醒，直到用户真的重启。
            sp.edit().putInt(KEY_REBOOT_DISMISSED, cur).apply();
            box.removeView(card);
        });
        card.addView(close);

        box.addView(card, UiKit.cardLp(this, 12));
    }

    /**
     * 首页内容。simple=true 时追加「反馈与关于」卡片，并去掉底栏预留空间。
     */
    private View buildHomeContent(boolean simple) {
        ScrollView sv = scrollPage(false);   // 首页关掉 fillViewport，保证底部卡片能滚到 scrim 之上
        if (simple) {
            // 简洁模式没有底栏，底部不需要 148dp 的遮挡留白
            sv.setPadding(dp(18), dp(4), dp(18), bottomSafePadding(28));
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        sv.addView(box);

        // 4.0：待取件优先于体检/设置，首页第一张卡就是本地取件库。
        // v4.0.3 第二轮：这张卡是「软件内部记录」的表现形式——
        // 用户把它关掉，整块（标题 / 条数 / 查看全部 / 每条记录）一起消失，
        // 下面的规则集、写入目标、链路测试照常显示，不留空壳。
        if (LocalRecord.isOn(this)) {
            buildPickupCard(box);
        }

        // v4.0.3：升级后的一次性提示，插在状态卡正上方
        maybeAddUpgradeNotice(box);

        // 状态卡
        heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.HORIZONTAL);
        heroCard.setGravity(Gravity.CENTER_VERTICAL);
        heroCard.setBackground(UiKit.bg(P.hero, this, 12));
        heroCard.setPadding(dp(20), dp(17), dp(20), dp(17));
        heroCard.setElevation(0f);
        // v4.0.2 第三轮：点状态卡 = 展开 / 收起校验清单（不再直接跑体检）。
        //
        // 用户原话：「点击『一切正常已激活』，正常列举出校验内容。
        // 在内容下方补充一个『点击体检』的步骤……再次点击上面的标题，内容可以缩回去，
        // 回到正常的场景。……省得每次用户点到外面的标题或内容上就开始体检。
        // 其实正常情况下一切都正常，不用整天体检，可以减少这样的操作。」
        //
        // 完整体检改由清单里的「点击体检」按钮手动触发；
        // 设置页的「排查问题向导」也并了进来（见清单底部「进入排查向导」）。
        heroCard.setOnClickListener(v -> toggleChecklist());
        heroIcon = UiKit.icon(this, R.drawable.ic_check, 32, P.heroInk);
        heroCard.addView(heroIcon);
        LinearLayout heroCol = new LinearLayout(this);
        heroCol.setOrientation(LinearLayout.VERTICAL);
        heroTitle = UiKit.text(this, "正在体检…", 19.5f, P.heroInk);
        heroTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heroCol.addView(heroTitle);
        heroSub = UiKit.text(this, "root 检测约需 2-5 秒", 12.5f, P.heroSubInk);
        heroSub.setLineSpacing(dp(1), 1.0f);
        LinearLayout.LayoutParams hsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hsLp.setMargins(0, dp(4), 0, 0);
        heroCol.addView(heroSub, hsLp);
        LinearLayout.LayoutParams hcLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hcLp.setMargins(dp(15), 0, 0, 0);
        heroCard.addView(heroCol, hcLp);
        // 与「待取件」卡之间留 12dp，和下面几张卡的间距一致
        box.addView(heroCard, UiKit.cardLp(this, 12));

        // v4.0.2：删掉了独立的「完整体检（含 root 检测）」按钮。
        // 完整体检已整合进上面的状态卡——点一下状态卡就跑完整校验。
        // 用户原话：「把完整体检完全整合进状态卡里……磨磨唧唧的东西那么多，没有任何意义」。

        // 体检清单（点状态卡展开 / 收起；异常时强制展开，不让红字被藏起来）
        checklistCard = UiKit.card(this, P);
        checklistBox = new LinearLayout(this);
        checklistBox.setOrientation(LinearLayout.VERTICAL);
        checklistCard.addView(checklistBox);

        // v4.0.2 第三轮：清单底部的操作区。
        //
        // 用户原话：「点击『一切正常已激活』，正常列举出校验内容。
        // 在内容下方补充一个『点击体检』的步骤……再次点击上面的标题，内容可以缩回去，
        // 回到正常的场景。这样做的话有个好处，省得每次用户点到外面的标题或内容上
        // 就开始体检。其实正常情况下一切都正常，不用整天体检。」
        //
        // 所以：状态卡点击 = 展开/收起清单（不触发任何体检）；
        // 真正的完整体检由清单里的「点击体检」手动触发。
        healthActionsBox = new LinearLayout(this);
        healthActionsBox.setOrientation(LinearLayout.VERTICAL);
        checklistCard.addView(healthActionsBox);

        // 「点击体检」——手动跑完整校验（含 root 检测）
        healthBtn = UiKit.button(this, P, "点击体检（完整校验，含 root）", "primary");
        LinearLayout.LayoutParams hbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        hbLp.setMargins(0, dp(12), 0, 0);
        healthBtn.setLayoutParams(hbLp);
        healthBtn.setOnClickListener(v -> {
            healthBtn.setEnabled(false);
            healthBtn.setText("正在体检…");
            refreshHealth(true);
        });
        healthActionsBox.addView(healthBtn);

        // 一键部署 sqlite3（只在缺 sqlite3 时出现）
        deployBtn = UiKit.buttonIcon(this, P, R.drawable.ic_rocket, "一键部署 sqlite3（自动完成）", "ok");
        LinearLayout.LayoutParams depLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        depLp.setMargins(0, dp(10), 0, 0);
        deployBtn.setLayoutParams(depLp);
        deployBtn.setVisibility(View.GONE);
        deployBtn.setOnClickListener(v -> deploySqlite3());
        healthActionsBox.addView(deployBtn);

        // 「进入排查向导」——状态不正常时的主要出口；
        // 状态正常时也保留（用户可能想主动做一次深度排查）
        troubleshootBtn = UiKit.button(this, P, "进入排查向导", "ghostLine");
        LinearLayout.LayoutParams tsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        tsLp.setMargins(0, dp(10), 0, 0);
        troubleshootBtn.setLayoutParams(tsLp);
        troubleshootBtn.setVisibility(View.GONE);
        troubleshootBtn.setOnClickListener(v -> runTroubleshoot());
        healthActionsBox.addView(troubleshootBtn);

        box.addView(checklistCard, UiKit.cardLp(this, 10));
        checklistCard.setVisibility(View.GONE);

        // v4.3：「开始配置」——新用户首次安装的总入口，按顺序走完六步。
        // 仅在未完全就绪时出现（全绿时藏起来，不打扰已用起来的用户）。
        guideBtn = UiKit.buttonIcon(this, P, R.drawable.ic_rocket, "开始配置（按顺序走完）", "ok");
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        gLp.setMargins(0, dp(10), 0, 0);
        guideBtn.setLayoutParams(gLp);
        guideBtn.setVisibility(View.GONE);
        guideBtn.setOnClickListener(v -> showSetupGuide());
        box.addView(guideBtn);

        // ============ v4.3 首页 ============
        // 用户要求：去掉所有分组小标题（写入目标 / 待办模板 / 官方规则集），
        // 卡片本身已经能表达含义，小标题是冗余。
        // 顺序：状态卡 → 取件工作流设置 → 一键链路测试
        // 规则、写入目标和格式属于同一条工作流，放进一个面板，用分隔线表达层级，
        // 避免首页变成一串同权重的孤立卡片。

        // 官方规则集（4.3：移到状态卡正下方）
        // v4.0 收口：副标题原先是「N 组锚点词 · N 特征词 · N 负向词」——
        // 那是给维护者看的词表规模，对使用者没有意义，还把这一行撑得很挤。
        // 改成说明这行可点（点一下检查最新规则），徽标负责显示结果。
        LinearLayout configCard = UiKit.card(this, P);
        // v4.5：「已是最新」徽标改为可点击，点一下手动拉取最新规则。
        // 频率限制 8 秒一次（见 checkRulesManually），避免连点造成无谓请求。
        final boolean netOn = NetPolicy.autoNetAllowed(this);
        ruleBadgeView = UiKit.badgeAccent(this, P, netOn ? "已是最新" : "未联网");
        LinearLayout ruleRow = UiKit.row(this, P, R.drawable.ic_rules,
                "官方规则集 v" + PickupExtractor.getActiveRulesVersion(),
                ruleSubtitle(), ruleBadgeView);
        ruleRowRef = ruleRow;
        // v4.4.0：允许联网检查关闭时，点击/长按都改成「小框说明 → 去夸克网盘」，
        // 不发出任何网络请求；打开时完全保持原有逻辑（点击检查 / 长按强制覆盖）。
        ruleRow.setOnClickListener(v -> {
            if (!NetPolicy.autoNetAllowed(this)) { showRulesOfflineDialog(); return; }
            checkRulesManually();
        });
        ruleRow.setOnLongClickListener(v -> {
            if (!NetPolicy.autoNetAllowed(this)) { showRulesOfflineDialog(); return true; }
            Toast.makeText(this, "强制用云端规则覆盖本地…", Toast.LENGTH_SHORT).show();
            checkRulesManually(true);
            return true;
        });
        configCard.addView(ruleRow);

        // 取件码写入目标（4.3：改名 + 右侧同时显示「自动」与自动选中的具体目标）
        // v4.6：右侧值放进一个可复用的容器，切换后替换容器内容即可就地刷新
        backendValueHolder = new LinearLayout(this);
        backendValueHolder.setOrientation(LinearLayout.HORIZONTAL);
        backendValueHolder.setGravity(Gravity.CENTER_VERTICAL);
        backendValueHolder.addView(buildBackendValueView());
        LinearLayout backendRow = UiKit.row(this, P, R.drawable.ic_target, "取件码写入目标",
                null, backendValueHolder);
        backendRowRef = backendRow;
        LinearLayout backendAcc = (LinearLayout) backendRow.getChildAt(backendRow.getChildCount() - 1);
        backendAcc.addView(UiKit.icon(this, R.drawable.ic_chev_down, 17, P.muteInk));
        backendRow.setOnClickListener(v -> showBackendPicker());
        configCard.addView(UiKit.divider(this, P));
        configCard.addView(backendRow);

        // 写入格式（待办模板）
        LinearLayout tplSection = new LinearLayout(this);
        tplSection.setOrientation(LinearLayout.VERTICAL);
        tplCardRef = tplSection;
        tplValueView = UiKit.value(this, P, modeLabel(currentMode));
        LinearLayout tplRow = UiKit.row(this, P, R.drawable.ic_template, "写入格式",
                "待办里写什么内容", tplValueView);
        tplRow.setOnClickListener(v -> toggleTplEditor());
        tplSection.addView(UiKit.divider(this, P));
        tplSection.addView(tplRow);

        tplEditorBox = new LinearLayout(this);
        tplEditorBox.setOrientation(LinearLayout.VERTICAL);
        // v4.5：默认展开——用户要求三种模式都要直接看到效果预览，不用点开
        tplEditorBox.setVisibility(View.VISIBLE);
        buildTplEditor();
        tplSection.addView(tplEditorBox);
        configCard.addView(tplSection);
        box.addView(configCard, UiKit.cardLp(this, 12));
        // 首屏也按当前写入目标同步一次（比如上次关掉了系统待办，只剩内部记录）
        applyBackendDependentUi();

        // 一键链路测试（放在页面最下方——整套流程走完后的最终验证）
        // v4.0.1：样式做得更显眼——它是这一页最该被用到的功能
        // （验证「收到短信 → 写进待办」整条链路通不通），
        // 之前是一行普通文字入口，跟别的行长得一样，用户根本注意不到。
        LinearLayout ctCard = UiKit.card(this, P);
        ctCard.setBackground(UiKit.bg(P.accentSoft, this, 12));
        chainTestBtn = toolRow(R.drawable.ic_flask, "一键链路测试",
                "验证「收到短信 → 写入」整条链路是否通", v -> precheckThenOpenChainTest());
        chainTestBtn.setPadding(dp(16), dp(13), dp(16), dp(13));
        ctCard.addView(chainTestBtn);
        box.addView(ctCard, UiKit.cardLp(this, 12));

        if (simple) {
            // v4.0.3 第二轮：简洁模式底部只留一个入口。
            //
            // 上一版把 5 条次要功能（错题本 / QQ 群 / 酷安 / 打赏 / 进阶模式）
            // 直接摊在首页最下面，有两点不好：
            //   · 用户得滚过整张写入格式卡才看得到，等于「藏起来了」；
            //   · 它们全是低频操作，却把「一页看完」的简洁模式又拉长了。
            // 现在收进一个「更多选项」弹窗，首页只留一个和「一键链路测试」
            // 同样分量的入口。
            LinearLayout moreCard = UiKit.card(this, P);
            moreCard.setBackground(UiKit.bg(P.accentSoft, this, 12));
            LinearLayout moreBtn = toolRow(R.drawable.ic_grid, "更多选项",
                    "反馈、打赏与更多设置",
                    v -> showMoreOptionsDialog());
            moreBtn.setPadding(dp(16), dp(13), dp(16), dp(13));
            moreCard.addView(moreBtn);
            box.addView(moreCard, UiKit.cardLp(this, 12));
        }

        return sv;
    }

    /** 简洁模式 → 进阶模式：同一 Activity 重建，数据与当前 Tab 都不受影响。 */
    private void switchToFullMode() {
        UiMode.set(this, UiMode.ADVANCED);
        recreate();
    }

    /**
     * 模式切换确认弹窗（v4.0.1）。
     *
     * <p>之前进阶→简洁用的是系统 AlertDialog，简洁→进阶则直接切换、没有弹窗——
     * 两边行为不一致，而且系统弹窗的观感跟 App 内部的 UiKit 卡片差很多
     * （用户反馈「这个对话框展示的内容和下面的按钮，与软件内部的 UI 差别有点大」）。
     *
     * <p>现在两个方向共用这一个弹窗，都走 UiKit，视觉与 App 内部一致。
     */
    private void showModeSwitchDialog() {
        boolean toSimple = !simpleMode;
        String title = toSimple ? "切换到简洁模式" : "切换到进阶模式";
        String message = toSimple
                ? "简洁模式是一页：取件信息、官方规则、写入目标、写入格式、"
                        + "一键链路测试都在首页，不出现通知来源与高级规则。\n\n"
                        + "进阶模式保留四个页面：首页、通知提取、高级规则、设置。"
                : "进阶模式保留四个页面：首页、通知提取、高级规则、设置，"
                        + "规则、来源与外观设置都能单独调整。\n\n"
                        + "简洁模式只有一页，把常用内容都收在一起。";
        String action = toSimple ? "切换到简洁模式" : "切换到进阶模式";

        UiKit.dialog(this, P, R.drawable.ic_grid, title, message, null,
                UiKit.primary(action, () -> {
                    UiMode.set(this, toSimple ? UiMode.SIMPLE : UiMode.ADVANCED);
                    recreate();
                }),
                UiKit.ghost("取消", null));
    }

    private View statCard(String label, String value, String hint) {
        LinearLayout c = UiKit.card(this, P);
        c.setPadding(dp(16), dp(13), dp(16), dp(14));
        c.addView(UiKit.text(this, label, 14.5f, UiKit.INK));
        TextView v = UiKit.text(this, value, 22f, UiKit.INK);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.setMargins(0, dp(5), 0, 0);
        c.addView(v, vlp);
        TextView hintView = UiKit.text(this, hint, 11.5f, UiKit.INK3);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(0, dp(2), 0, 0);
        c.addView(hintView, hlp);
        return c;
    }

    private LinearLayout.LayoutParams weighted(float w, float leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.setMargins(dp((int) leftMarginDp), 0, 0, 0);
        return lp;
    }

    // v4.0.2：原先的 toggleChecklist（点状态卡展开/收起清单）已移除——
    // 状态卡的点击现在用来跑完整体检，清单由体检结果自动决定显不显示。

    // ================================================================
    //  应用
    // ================================================================

    private void buildPickupCard(LinearLayout parent) {
        pickupCard = UiKit.card(this, P);
        pickupCard.setPadding(dp(16), dp(14), dp(16), dp(10));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = UiKit.text(this, "待取件", 17f, UiKit.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        pickupCount = UiKit.text(this, "0 个", 12f, UiKit.INK3);
        head.addView(pickupCount);

        TextView all = UiKit.text(this, "查看全部 ›", 12f, P.accent);
        all.setPadding(dp(12), dp(4), 0, dp(4));
        all.setOnClickListener(v -> openPickupList());
        head.addView(all);
        pickupCard.addView(head);

        pickupRows = new LinearLayout(this);
        pickupRows.setOrientation(LinearLayout.VERTICAL);
        pickupCard.addView(pickupRows);

        parent.addView(pickupCard, UiKit.cardLp(this, 0));
    }

    private void refreshPickupCard() {
        if (pickupRows == null) return;
        PickupRepository.get(this).pendingAsync(3, list -> {
            if (isFinishing() || isDestroyed() || pickupRows == null) return;
            pickupRows.removeAllViews();
            int count = list == null ? 0 : list.size();
            pickupCount.setText(count >= 3 ? "3+ 个" : count + " 个");
            if (count == 0) {
                TextView empty = UiKit.text(this, "暂无待取件 · 收到短信后会自动出现",
                        12.5f, UiKit.INK3);
                empty.setPadding(0, dp(10), 0, dp(6));
                pickupRows.addView(empty);
                return;
            }
            for (PickupRecord record : list) {
                pickupRows.addView(buildPickupRow(record));
            }
        });
    }

    private View buildPickupRow(PickupRecord record) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(4));

        TextView code = UiKit.text(this, record.code, 19f, UiKit.INK);
        code.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        row.addView(code);

        TextView place = UiKit.text(this,
                record.place == null || record.place.trim().isEmpty() ? "—" : record.place,
                12f, UiKit.INK3);
        place.setMaxLines(1);
        place.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams placeLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        placeLp.setMargins(dp(10), 0, dp(8), 0);
        row.addView(place, placeLp);

        // v4.0.1：按钮文案从「已取」改成「✓ 取件」。
        // 「已取」在这里是个动作按钮（点了就标记为已取），
        // 但字面意思更像状态标签——用户看截图会以为这条已经取过了。
        // 改成动词短语后，一眼能看出「点它会把它取掉」。
        TextView done = UiKit.text(this, "✓ 取件", 12f, P.accent);
        done.setPadding(dp(8), dp(4), 0, dp(4));
        done.setOnClickListener(v -> PickupActions.markDone(this, record, (localChanged, backendRc) -> {
            String msg;
            if (localChanged <= 0) {
                msg = "标记失败";
            } else if (backendRc == 0) {
                msg = "已标记已取件";
            } else {
                msg = "已在本机标记，系统待办同步失败";
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
            refreshPickupCard();
        }));
        row.addView(done);

        row.setOnClickListener(v -> copyPickupCode(record.code));
        return row;
    }

    private void copyPickupCode(String code) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("pickupcode", code));
            Toast.makeText(this, "已复制：" + code, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "复制失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void openPickupList() {
        startActivity(new Intent(this, PickupListActivity.class));
    }

    private View buildAppsTab() {
        ScrollView sv = scrollPage();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        sv.addView(box);

        // v4.7：末尾补「添加/移除后需重启手机」，并加粗（用户要求）
        // v4.0 收口：「需要重启」这件事原本在开头说一遍、末尾又说一遍，
        // 合并到末尾那条提示里说一次就够——同一件事说两遍只会让人以为是两件事。
        String introText =
                "下方 App 收到含取件码的通知时，会被自动读取并按你的写入目标保存。\n"
                        + "短信通道不受此限制：任何号码的取件短信都会识别。\n"
                        + "识别规则与短信通道共用一套规则集。";
        android.text.SpannableString introSp = new android.text.SpannableString(introText);
        // UiKit.text(...) 只接受 String，会把 Span 压成纯文本，必须自己 new TextView
        TextView intro = new TextView(this);
        intro.setText(introSp);
        intro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        intro.setTextColor(UiKit.INK3);        intro.setLineSpacing(dp(3), 1.1f);
        intro.setBackground(UiKit.bg(P.cardSoft, this, 14));
        intro.setPadding(dp(14), dp(11), dp(14), dp(11));
        box.addView(intro, UiKit.cardLp(this, 12));

        LinearLayout notiCard = UiKit.card(this, P);
        notiSwitchOn = isNotiHookFlagOn();
        syncNotiConfiguration();
        notiSw = new UiKit.Switch(this, P, notiSwitchOn);
        notiSw.setOnToggle(this::onNotiToggle);
        // v4.4：去掉「多平台」可点击（弹窗已移除），副标题改为说明这个开关的作用
        LinearLayout notiRow = UiKit.row(this, P, R.drawable.ic_bell, "通知取件提取",
                "开启：拦截下方 App 的通知并提取取件码\n"
                        + "关闭：不再从这些 App 的通知里提取", notiSw);
        notiCard.addView(notiRow);

        notiScopeHintView = UiKit.text(this,
                "LSPosed 作用域未勾选「系统框架」（旧版叫「Android 系统」），此时通知取件提取不会生效。",
                11.5f, UiKit.INK3);
        notiScopeHintView.setLineSpacing(dp(2), 1.0f);
        notiScopeHintView.setVisibility(View.GONE);
        notiCard.addView(notiScopeHintView);
        box.addView(notiCard, UiKit.cardLp(this, 0f));

        box.addView(UiKit.groupLabel(this, P, "已支持的 App"));
        LinearLayout appCard = UiKit.card(this, P);
        for (int i = 0; i < AppIcons.PKGS.length; i++) {
            String pkg = AppIcons.PKGS[i];
            if (i > 0) appCard.addView(UiKit.divider(this, P));
            ImageView iv = new ImageView(this);
            iv.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(38)));
            AppIcons.bind(iv, this, pkg);
            LinearLayout row = UiKit.row(this, P, 0, AppIcons.nameOf(pkg), pkg,
                    UiKit.badgeMute(this, P, "内置"));
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(38), dp(38));
            ivLp.setMargins(0, 0, dp(13), 0);
            iv.setLayoutParams(ivLp);
            row.addView(iv, 0);
            appCard.addView(row);
        }

        // v4.7：手动添加的来源排在内置之后，右侧放红色叉叉（可点移除）。
        // 内置项显示「内置」徽标、不可移除；手动项显示「手动添加」+ 红叉，
        // 让「哪些能删、哪些不能删」一眼可辨。
        final java.util.List<String> extras = new java.util.ArrayList<>();
        for (String p : ProcessSync.getExtraNotiPkgs(this).split("[\\n,，\\s]+")) {
            String t = p.trim();
            if (!t.isEmpty()) extras.add(t);
        }
        for (String pkg : extras) {
            appCard.addView(UiKit.divider(this, P));
            String label = NotiHook.PKG_LABELS.containsKey(pkg)
                    ? NotiHook.PKG_LABELS.get(pkg) : pkg;

            // 右侧配件：先「手动添加」徽标，再红色叉叉
            LinearLayout acc = new LinearLayout(this);
            acc.setOrientation(LinearLayout.HORIZONTAL);
            acc.setGravity(Gravity.CENTER_VERTICAL);
            acc.addView(UiKit.badgeMute(this, P, "手动添加"));
            ImageView del = UiKit.icon(this, R.drawable.ic_x, 18, UiKit.DANGER);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(18), dp(18));
            dlp.setMargins(dp(10), 0, dp(4), 0);
            del.setLayoutParams(dlp);
            acc.addView(del);

            LinearLayout row = UiKit.row(this, P, 0, label, pkg, acc);

            // v4.8：手动添加项也要显示应用图标，与上面内置项保持一致的排版。
            // 直接复用 AppIcons.bind —— 它会先查内置资源、再查系统图标，
            // 最后兜底到通用图标，不需要在这里重写一套取图逻辑。
            ImageView iv = new ImageView(this);
            AppIcons.bind(iv, this, pkg);
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(38), dp(38));
            ivLp.setMargins(0, 0, dp(13), 0);
            iv.setLayoutParams(ivLp);
            row.addView(iv, 0);

            // 整行可点 + 红叉单独可点，都走移除确认
            row.setOnClickListener(v -> confirmRemoveExtra(pkg));
            del.setOnClickListener(v -> confirmRemoveExtra(pkg));
            appCard.addView(row);
        }

        appCard.addView(UiKit.divider(this, P));
        LinearLayout addBox = UiKit.row(this, P, R.drawable.ic_plus, "添加自定义来源",
                extras.isEmpty()
                        ? "填入任意 App 包名，或从已安装应用中选择"
                        : "已手动添加 " + extras.size() + " 个",
                UiKit.chevron(this, P));
        appCard.addView(addBox);
        box.addView(appCard);

        // v4.5：自定义来源改用弹窗承载。
        // 原先是「就地展开」——extraBox 挂在 box 里、addBox 在 appCard 里，
        // 两者不同父容器，展开后位置在卡片下方，用户滚到的地方看不到，
        // 表现为「点了没反应、根本点不开」。弹窗不受滚动与父容器影响，最可靠。
        addBox.setOnClickListener(v -> showCustomSourceDialog());

        // v4.0 收口：把「需要重启」的两处说法合成一条提示（见上方注释）。
        // v4.3.1：修正过时叫法——LSPosed 2.x 里这一项叫「系统框架」（system），
        // 「Android 系统」是旧版显示名，新用户照着旧文案根本找不到这一项。
        // 另外这里只说「来源增删」，实际规则集更新走同一条 30 秒重读通道，一并讲清。
        TextView scopeNote = UiKit.text(this,
                "需在 LSPosed 作用域勾选「系统框架」；来源增删、规则更新约 30 秒生效，不用重启",
                12.5f, P.heroSubInk);
        scopeNote.setBackground(UiKit.bg(P.accentTint, this, 12));
        scopeNote.setPadding(dp(13), dp(11), dp(13), dp(11));
        scopeNote.setLineSpacing(dp(2), 1.1f);
        box.addView(scopeNote, UiKit.cardLp(this, 10));

        // 4.1：写入与适配已移到首页（原在「应用」页，与设置页重复）
        return sv;
    }

    /**
     * v4.6：从列表里直接移除某个手动添加的来源（二次确认）。
     */
    private void confirmRemoveExtra(final String pkg) {
        UiKit.dialog(this, P, R.drawable.ic_ban, "移除这个来源？",
                pkg + "\n\n移除后它的通知不再被读取，约 30 秒生效。",
                null,
                UiKit.primary("移除", () -> {
                    java.util.List<String> keep = new java.util.ArrayList<>();
                    for (String p : ProcessSync.getExtraNotiPkgs(this).split("[\\n,，\\s]+")) {
                        String t = p.trim();
                        if (!t.isEmpty() && !t.equals(pkg)) keep.add(t);
                    }
                    StringBuilder sb = new StringBuilder();
                    for (String p : keep) {
                        if (sb.length() > 0) sb.append(',');
                        sb.append(p);
                    }
                    ProcessSync.setExtraNotiPkgs(this, sb.toString());
                    Toast.makeText(this, "已移除 " + pkg + "（约 30 秒生效）",
                            Toast.LENGTH_SHORT).show();
                    rebuildUi();
                }),
                UiKit.ghost("取消", null)).show();
    }

    /**
     * v4.7：自定义通知来源——**纯添加界面**。
     *
     * 用户要求：既然是点「添加」进来的，弹窗里就不该能删除、也不该显示
     * 已添加的包名。所有移除操作都放回外面的列表页（红叉）。
     *
     * 流程：填包名（手输或从已安装选择）→ 点「添加」→ 关闭弹窗并刷新列表。
     * 添加是「追加」语义，不会覆盖已有的手动来源。
     */
    private void showCustomSourceDialog() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        TextView hint = UiKit.text(this,
                "填入要监听的 App 包名，或点下方「已安装应用」直接挑。\n"
                        + "添加后约 30 秒生效，不用重启。",
                12.5f, UiKit.INK3);
        hint.setLineSpacing(dp(3), 1.1f);
        wrap.addView(hint);

        final EditText edit = new EditText(this);
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        edit.setTextColor(UiKit.INK2);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        edit.setBackground(UiKit.bg(P.cardSoft, this, 12, P.line, 1f));
        edit.setPadding(dp(12), dp(10), dp(12), dp(10));
        edit.setHint("每行一个 App 包名，例：\ncom.shanshui.flash");
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(88));
        elp.setMargins(0, dp(10), 0, 0);
        wrap.addView(edit, elp);

        TextView pick = smallButton("从已安装选择", "ghostLine");
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        plp.setMargins(0, dp(10), 0, 0);
        pick.setLayoutParams(plp);
        pick.setOnClickListener(v -> showInstalledAppPicker(edit));
        wrap.addView(pick);

        final android.app.Dialog[] dlg = new android.app.Dialog[1];
        dlg[0] = UiKit.dialog(this, P, R.drawable.ic_plus, "添加自定义来源",
                null, wrap, 0,
                UiKit.primary("添加", () -> {
                    PkgInput.Result r = PkgInput.parse(
                            edit.getText().toString(), this, true);
                    if (r.valid.isEmpty()) {
                        String problem = PkgInput.describe(r);
                        Toast.makeText(this,
                                problem != null ? problem : "请先填写至少一个包名",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    // 追加到现有列表（去重），不覆盖
                    java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>();
                    for (String p : ProcessSync.getExtraNotiPkgs(this).split("[\\n,，\\s]+")) {
                        String t = p.trim();
                        if (!t.isEmpty()) merged.add(t);
                    }
                    int before = merged.size();
                    merged.addAll(r.valid);
                    StringBuilder sb = new StringBuilder();
                    for (String p : merged) {
                        if (sb.length() > 0) sb.append(',');
                        sb.append(p);
                    }
                    ProcessSync.setExtraNotiPkgs(this, sb.toString());
                    int added = merged.size() - before;
                    Toast.makeText(this,
                            added > 0
                                    ? "已添加 " + added + " 个来源 ✓\n约 30 秒生效，不用重启"
                                    : "这些来源已在列表中，无需重复添加",
                            Toast.LENGTH_SHORT).show();
                    if (dlg[0] != null) dlg[0].dismiss();
                    rebuildUi();
                }),
                UiKit.ghost("取消", null));
        dlg[0].show();
    }

    /**
     * v4.3：从已安装应用里选择通知来源。
     *
     * 原先只能手打包名，用户得自己去别处查包名再回来粘贴——门槛很高，还容易拼错。
     * 现在直接列出手机上已安装的、有桌面入口的应用（名称 + 包名），
     * 点选后自动把包名填进编辑框，用户点保存即可。
     *
     * 说明：
     * - 用 queryIntentActivities(LAUNCHER) 取「用户能看到的 App」，避免列出几百个系统组件
     * - 已在内置白名单里的 App 不再重复列出
     * - 列表按名称排序，支持搜索（App 多的时候靠滚动很难找）
     */
    private void showInstalledAppPicker(final EditText targetEdit) {
        final java.util.List<String[]> apps = new java.util.ArrayList<>();
        try {
            android.content.Intent main = new android.content.Intent(Intent.ACTION_MAIN);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            java.util.List<android.content.pm.ResolveInfo> ris =
                    getPackageManager().queryIntentActivities(main, 0);
            java.util.Set<String> seen = new java.util.HashSet<>();
            java.util.Set<String> builtin = new java.util.HashSet<>(
                    java.util.Arrays.asList(NotiHook.BUILTIN_PKGS));
            for (android.content.pm.ResolveInfo ri : ris) {
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.equals(getPackageName())) continue;
                if (builtin.contains(pkg) || !seen.add(pkg)) continue;
                CharSequence label = ri.loadLabel(getPackageManager());
                String name = label == null ? pkg : label.toString().trim();
                if (name.isEmpty()) name = pkg;
                apps.add(new String[]{name, pkg});
            }
        } catch (Throwable t) {
            Toast.makeText(this, "读取已安装应用失败：" + t, Toast.LENGTH_LONG).show();
            return;
        }
        if (apps.isEmpty()) {
            Toast.makeText(this, "没有找到可添加的应用", Toast.LENGTH_SHORT).show();
            return;
        }
        // 按名称排序，方便找
        java.util.Collections.sort(apps, (a, b) -> a[0].compareToIgnoreCase(b[0]));

        // 搜索框 + 可滚动的应用列表
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        final EditText search = new EditText(this);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        search.setHint("搜索应用名或包名");
        search.setSingleLine(true);
        search.setBackground(UiKit.bg(P.cardSoft, this, 12, P.line, 1f));
        search.setPadding(dp(12), dp(9), dp(12), dp(9));
        wrap.addView(search);

        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(list);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(360));
        slp.setMargins(0, dp(8), 0, 0);
        wrap.addView(sv, slp);

        final android.app.Dialog[] dlg = new android.app.Dialog[1];

        final Runnable[] render = new Runnable[1];
        render[0] = () -> {
            list.removeAllViews();
            String q = search.getText().toString().trim().toLowerCase();
            int shown = 0;
            for (String[] app : apps) {
                if (!q.isEmpty()
                        && !app[0].toLowerCase().contains(q)
                        && !app[1].toLowerCase().contains(q)) continue;
                if (shown > 0) list.addView(UiKit.divider(this, P));
                LinearLayout row = UiKit.row(this, P, 0, app[0], app[1],
                        UiKit.icon(this, R.drawable.ic_plus, 17, P.accentInk));
                final String pkg = app[1];

                // v4.8：左侧补上应用图标，比纯文字列表好认得多
                try {
                    ImageView iv = new ImageView(this);
                    iv.setImageDrawable(getPackageManager().getApplicationIcon(pkg));
                    LinearLayout.LayoutParams ivLp =
                            new LinearLayout.LayoutParams(dp(34), dp(34));
                    ivLp.setMargins(0, 0, dp(12), 0);
                    iv.setLayoutParams(ivLp);
                    row.addView(iv, 0);
                } catch (Throwable ignored) {
                    // 取不到图标就保持纯文字，不影响选择
                }

                row.setOnClickListener(v -> {
                    // 追加到编辑框（保留用户已填的其它包名）
                    String cur = targetEdit.getText().toString().trim();
                    if (!cur.isEmpty() && !cur.endsWith("\n")) cur = cur + "\n";
                    targetEdit.setText(cur + pkg);
                    targetEdit.setSelection(targetEdit.getText().length());
                    if (dlg[0] != null) dlg[0].dismiss();
                    Toast.makeText(this, "已填入 " + pkg + "，点「添加」生效",
                            Toast.LENGTH_SHORT).show();
                });
                list.addView(row);
                shown++;
            }
            if (shown == 0) {
                TextView empty = UiKit.text(this, "没有匹配的应用", 13f, UiKit.INK3);
                empty.setPadding(dp(8), dp(14), dp(8), dp(14));
                list.addView(empty);
            }
        };
        render[0].run();

        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) { render[0].run(); }
        });

        dlg[0] = UiKit.dialog(this, P, R.drawable.ic_grid, "选择应用",
                "选中后会填入包名，点「添加」生效", wrap,
                UiKit.ghost("取消", null));
        dlg[0].show();
    }


    private String envLabel() {
        String b = NotesBackend.detect(this);
        if (NotesBackend.BACKEND_COLOROS_TODO.equals(b)
                || NotesBackend.BACKEND_COLOROS_NOTE.equals(b)) return "ColorOS 16";
        if (NotesBackend.BACKEND_HONOR_TODO.equals(b)) return "荣耀 MagicOS";
        if (NotesBackend.BACKEND_VIVO_TODO.equals(b)) return "vivo OriginOS";
        return "小米 / 红米";
    }

    private String envDetail() {
        String b = NotesBackend.detect(this);
        if (NotesBackend.BACKEND_COLOROS_TODO.equals(b)
                || NotesBackend.BACKEND_COLOROS_NOTE.equals(b)) return "一加 / OPPO / realme · 已适配";
        if (NotesBackend.BACKEND_HONOR_TODO.equals(b)) return "HONOR · MagicOS · 已适配";
        if (NotesBackend.BACKEND_VIVO_TODO.equals(b)) return "vivo / iQOO · OriginOS · 已适配";
        return "MIUI · HyperOS · 已适配";
    }

    private void showEnvPicker() {
        CharSequence[] items = {
                "小米 / 红米（MIUI · HyperOS）— 已适配",
                "ColorOS 16（一加 / OPPO / realme）— 已适配",
                "荣耀（MagicOS 7+）— 已适配",
                "vivo / iQOO（OriginOS 5+）— 已适配",
                "其他 ROM（Flyme / HarmonyOS …）— 可写自定义规则"
        };
        int checked = 0;
        if ("ColorOS 16".equals(envLabel())) checked = 1;
        else if ("荣耀 MagicOS".equals(envLabel())) checked = 2;
        else if ("vivo OriginOS".equals(envLabel())) checked = 3;
        UiKit.chooser(this, P, R.drawable.ic_phone, "环境适配", items, checked, w -> {
            if (w == 4) {
                Toast.makeText(this, "其他 ROM 可通过「规则 → 我的规则」为各驿站单独写规则；"
                        + "写入目标需社区适配", Toast.LENGTH_LONG).show();
            }
        });
    }

    // ================================================================
    //  规则
    // ================================================================

    private View buildRulesTab() {
        ScrollView sv = scrollPage();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        sv.addView(box);

        // 4.2：官方规则集已移到首页，本页只放「高级规则」。
        // 加一段说明：这里是高级用户的自定义场景，普通用户一般不需要动。
        // v4.6：删掉「这里是高级用户的自定义场景」这句空话与随后的空行（用户要求）
        TextView advNote = UiKit.text(this,
                "内置的官方规则已覆盖菜鸟、京东、顺丰、丰巢、驿收发等主流驿站的"
                        + "常见取件短信写法，绝大多数情况开箱即用，不需要在这里添加任何东西。\n\n"
                        + "只有当你遇到「官方规则认不出、但确实是取件短信」的情况时，"
                        + "才需要在这里为那个驿站单独写一条规则。\n\n"
                        + "如果不确定怎么填，建议先到「首页 → 状态卡 → 进入排查向导」走一遍，"
                        + "比自行修改更稳妥。",
                12.5f, UiKit.INK3);
        advNote.setLineSpacing(dp(3), 1.15f);
        advNote.setBackground(UiKit.bg(P.cardSoft, this, 14));
        advNote.setPadding(dp(15), dp(13), dp(15), dp(13));
        box.addView(advNote, UiKit.cardLp(this, 12));

        // v4.6：整张卡片可点击进入子页面；「新建规则」不再暴露在外（用户要求：
        // 新建/测试/停用/删除/编辑 全部收进「用户自定义高级规则」页面内操作）
        box.addView(UiKit.groupLabel(this, P, "我的规则"));
        LinearLayout urCard = UiKit.card(this, P);
        urSubView = UiKit.text(this, userRuleSummary(), 12.5f, UiKit.INK3);
        urBadgeView = UiKit.badgeMute(this, P, "未启用");
        LinearLayout urRow = UiKit.row(this, P, R.drawable.ic_rules,
                "用户自定义高级规则", null, urBadgeView);
        urRow.setOnClickListener(v -> openUserRules());
        urCard.addView(urRow);
        urCard.addView(urSubView);
        // v4.6：子标题也绑定点击，避免「点了文字没反应」（用户反馈点不开）
        urSubView.setOnClickListener(v -> openUserRules());
        urCard.addView(UiKit.spacer(this, 10));
        urCard.setOnClickListener(v -> openUserRules());
        box.addView(urCard, UiKit.cardLp(this, 0f));

        box.addView(UiKit.groupLabel(this, P, "过滤与兜底"));
        LinearLayout blCard = UiKit.card(this, P);
        blPreview = UiKit.text(this, "", 12.5f, UiKit.INK3);
        blPreview.setLineSpacing(dp(1), 1.0f);
        LinearLayout blHead = UiKit.row(this, P, R.drawable.ic_ban, "黑名单关键词", null,
                UiKit.text(this, "修改", 13.5f, P.accentInk));
        blHead.setOnClickListener(v -> enterBlacklistEdit());
        blCard.addView(blHead);
        blCard.addView(blPreview);
        blCard.addView(UiKit.spacer(this, 12));

        blEdit = new EditText(this);
        blEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        blEdit.setTextColor(UiKit.INK2);
        blEdit.setBackground(UiKit.bg(P.cardSoft, this, 12, P.line, 1f));
        blEdit.setPadding(dp(12), dp(10), dp(12), dp(10));
        blEdit.setHint("逗号分隔，如：12306,验证码,银行");
        blEdit.setVisibility(View.GONE);
        blCard.addView(blEdit, UiKit.cardLp(this, 6));

        blBtnRow = new LinearLayout(this);
        blBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        blBtnRow.setVisibility(View.GONE);
        TextView blSave = smallButton("保存", "primary");
        TextView blReset = smallButton("恢复默认", "mute");
        TextView blCancel = smallButton("取消", "mute");
        blBtnRow.addView(blSave, weighted(1f, 0));
        blBtnRow.addView(blReset, weighted(1f, 8));
        blBtnRow.addView(blCancel, weighted(1f, 8));
        blCard.addView(blBtnRow, UiKit.cardLp(this, 8));

        blSave.setOnClickListener(v -> saveBlacklist());
        blReset.setOnClickListener(v -> {
            blEdit.setText(BLACKLIST_DEFAULT);
            blEdit.setSelection(blEdit.getText().length());
            Toast.makeText(this, "已填入默认关键词，点「保存」生效", Toast.LENGTH_SHORT).show();
        });
        blCancel.setOnClickListener(v -> exitBlacklistEdit());
        refreshBlacklistPreview();
        box.addView(blCard, UiKit.cardLp(this, 0f));

        // 4.1：「工具」组已拆分——链路测试→首页；错题本/排查向导/诊断报告→设置→排查
        return sv;
    }

    private LinearLayout toolRow(int iconRes, String title, String sub, View.OnClickListener cb) {
        LinearLayout r = UiKit.row(this, P, iconRes, title, sub, UiKit.chevron(this, P));
        r.setOnClickListener(cb);
        return r;
    }

    private void refreshBlacklistPreview() {
        String list = getSharedPreferences(PREFS, MODE_PRIVATE).getString("blacklist", BLACKLIST_DEFAULT);
        blPreview.setText("当前：" + list.replace(",", "，"));
    }

    private void enterBlacklistEdit() {
        String list = getSharedPreferences(PREFS, MODE_PRIVATE).getString("blacklist", BLACKLIST_DEFAULT);
        blEdit.setText(list);
        blEdit.setSelection(blEdit.getText().length());
        blEdit.setVisibility(View.VISIBLE);
        blBtnRow.setVisibility(View.VISIBLE);
        blPreview.setVisibility(View.GONE);
    }

    private void exitBlacklistEdit() {
        blEdit.setVisibility(View.GONE);
        blBtnRow.setVisibility(View.GONE);
        blPreview.setVisibility(View.VISIBLE);
        refreshBlacklistPreview();
    }

    private void saveBlacklist() {
        String newList = blEdit.getText().toString().trim();
        if (newList.isEmpty()) {
            Toast.makeText(this, "黑名单已清空（所有短信不再被关键词过滤）", Toast.LENGTH_SHORT).show();
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("blacklist", newList).apply();
        ProcessSync.push(this);
        if (!newList.isEmpty()) Toast.makeText(this, "黑名单已保存", Toast.LENGTH_SHORT).show();
        exitBlacklistEdit();
    }

    // ================================================================
    //  设置
    // ================================================================

    private View buildSettingsTab() {
        ScrollView sv = scrollPage();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        sv.addView(box);

        // v4.3：「写入行为」分组在普通设备上是空的（冻结免疫直写仅 ColorOS 显示），
        // 用户要求空的东西不要显示——所以这一组改成条件渲染：
        // 只有当冻结免疫直写真的可见时，才建这个卡片。
        sdwRow = new LinearLayout(this);
        sdwRow.setOrientation(LinearLayout.VERTICAL);
        boolean sdwOn = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_SYS_DIRECT, false);
        sdwSw = new UiKit.Switch(this, P, sdwOn);
        sdwSw.setOnToggle(this::onSdwToggle);
        LinearLayout sdwItem = UiKit.row(this, P, R.drawable.ic_shield, "冻结免疫直写",
                "ColorOS / 荣耀 / vivo：划掉后台仍可写入（需给系统进程授权 root）", sdwSw);
        sdwRow.addView(sdwItem);
        updateSdwDisplay();
        // updateSdwDisplay() 内部会按环境把 sdwRow 设为 GONE/VISIBLE，这里先挂上再判断
        LinearLayout sdwCard = UiKit.card(this, P);
        sdwCard.addView(sdwRow);
        box.addView(sdwCard, UiKit.cardLp(this, 0f));
        sdwCard.setVisibility(sdwRow.getVisibility());

        // v4.5：「外观与更新」→「基础设置」。
        //
        // v4.0 收口：这一版把入口做了合并，理由是「设置里同一个去处出现多次」
        // 会让人以为有好几件事要做。合并后：
        //   · 外观 + 主题       → 一个「外观」入口（弹窗里分两段）
        //   · 自动检查 + 手动查 → 一个「允许联网检查」（默认关；右侧开关 + 点行在线查）
        //   · QQ群 / GitHub / 诊断报告 / 错题本 / sqlite3 自检
        //                       → 一个「反馈与支持」入口（弹窗里列全部渠道）
        //   · 项目仓库 + GitHub 反馈 + 更新日志 → 一个「项目主页」
        // 设置页行数从 21 降到 13，功能一项没少。
        // v4.0.3：打赏从「关于」提到设置页最上方（用户要求）。
        // 单独一张单行卡，不并进「基础设置」——它不是设置项，混进去反而更难找。
        // v4.3.2：debug 包专属的「诊断模式」入口。
        // debug 包的用途是给不同 ROM 的用户做适配取证，不是日常使用——
        // 所以单独一张卡放在最上面，点一下就把体检、候选库扫描、链路预演、日志
        // 全跑一遍并导出，用户不用再找「排查向导 → 导出」那条路。
        // 正式包不显示：普通用户没有这个场景，多一行只会让人问「这是干什么的」。
        if (AppVersion.isDebug(this)) {
            LinearLayout diagCard = UiKit.card(this, P);
            diagCard.addView(toolRow(R.drawable.ic_shield, "诊断模式（debug 专用）",
                    "一键采集：体检 · 候选库扫描 · 链路预演 · 日志",
                    v -> exportDiag()));
            box.addView(diagCard, UiKit.cardLp(this, 12));
        }

        LinearLayout donateCard = UiKit.card(this, P);
        donateCard.addView(toolRow(R.drawable.ic_heart, "打赏作者", "纯自愿，不影响任何功能",
                v -> startActivity(new Intent(this, DonateActivity.class))));
        // v4.2.1：开发者 QQ 群提到最上方（用户要求：放在「打赏作者」下面），
        // 右侧不再是箭头，而是一个写着「复制」的按钮——箭头只暗示「点进去看看」，
        // 按钮才明确告诉人「点了会复制」。
        donateCard.addView(UiKit.divider(this, P));
        LinearLayout qqRow = UiKit.row(this, P, R.drawable.ic_phone, "开发者 QQ 群",
                "901543676 · 进群备注「取件码助手」", copyPill());
        qqRow.setOnClickListener(v -> copyQqGroup());
        donateCard.addView(qqRow);
        // v4.4.0：软件公众号（点击复制公众号名称；与 QQ 群同款「复制」按钮）
        donateCard.addView(UiKit.divider(this, P));
        LinearLayout wechatRow = UiKit.row(this, P, R.drawable.ic_chat, "软件公众号",
                "微信搜索：欧锴的宝藏屋", copyPill(this::copyWechatOfficial));
        wechatRow.setOnClickListener(v -> copyWechatOfficial());
        donateCard.addView(wechatRow);
        // v4.4.0：获取最新版本（国内用户走夸克网盘；长按整行复制链接）
        donateCard.addView(UiKit.divider(this, P));
        LinearLayout latestRow = UiKit.row(this, P, R.drawable.ic_download, "点击获取最新版本",
                "国内用户跳转夸克网盘下载（长按可复制链接）", UiKit.chevron(this, P));
        latestRow.setOnClickListener(v -> openQuarkDownload());
        latestRow.setOnLongClickListener(v -> { copyQuarkLink(); return true; });
        donateCard.addView(latestRow);
        box.addView(donateCard, UiKit.cardLp(this, 12));

        box.addView(UiKit.groupLabel(this, P, "基础设置"));
        LinearLayout perCard = UiKit.card(this, P);

        // 4.0：界面模式切换（简洁 / 进阶），放在基础设置第一位。
        // v4.2.1：右侧原来是一个「进阶」文字 + 箭头，看不出这两个是能互相切的状态。
        // 改成两段式开关（和「写入格式」那条同一套样式）：两个选项都在，
        // 当前那个填色，另一个点一下就切过去 —— 不再需要先点进弹窗才发现能换。
        LinearLayout modeRow = UiKit.row(this, P, R.drawable.ic_grid, "界面模式",
                "简洁一页看完，进阶分四页", buildModeSegments());
        modeRow.setOnClickListener(v -> showModeSwitchDialog());
        perCard.addView(modeRow);
        perCard.addView(UiKit.divider(this, P));
        perCard.addView(buildAppParcelRow());
        perCard.addView(UiKit.divider(this, P));

        // 4.0：桌面小组件外观设置（改为二级页入口；右侧不再重复报「字号 · 条数」）
        // v4.0.3 第二轮：内部记录关着时不出现——组件读的就是那份记录，
        // 记录关了它没有内容，Provider 也已经被停用，点进去只会一脸问号。
        if (LocalRecord.isOn(this)) {
            perCard.addView(toolRow(R.drawable.ic_home, "桌面小组件",
                    "字号、显示内容与隐私",
                    v -> startActivity(new Intent(this, WidgetSettingsActivity.class))));
            if (isXiaomiWidgetDevice()) {
                perCard.addView(UiKit.divider(this, P));
                perCard.addView(toolRow(R.drawable.ic_pickup_card, "负一屏组件",
                        "独立外观设置 · 添加步骤",
                        v -> startActivity(new Intent(this, MiuiWidgetSettingsActivity.class))));
            }
        }

        // 4.0：外观（主题 + 配色合并成一个入口）
        perCard.addView(UiKit.divider(this, P));
        appearanceRow = UiKit.row(this, P, R.drawable.ic_palette, "外观",
                appearanceLabel(), UiKit.chevron(this, P));
        appearanceRow.setOnClickListener(v -> showAppearanceDialog());
        perCard.addView(appearanceRow);

        // 字号两档对比开关（大=旧版 / 小=新版）：
        // 已定稿为大字号，入口暂时隐藏；条目与 buildFontSizeSegments() 保留，后续可复用。
        if (SHOW_UI_FONT_OPTION) {
            perCard.addView(UiKit.divider(this, P));
            perCard.addView(UiKit.row(this, P, R.drawable.ic_template, "界面字号",
                    UiKit.largeFont(this) ? "大（旧版字号）· 用于对比" : "小（新版字号）· 用于对比",
                    buildFontSizeSegments()));
        }

        // v4.2.1：取件码通知开关（用户要求，默认开，可手动关）。
        // 副标题按开关状态实时切一行，跟其他开关行等高，不让两三行说明把设置页撑臃肿。
        perCard.addView(UiKit.divider(this, P));
        pickupNotifySw = new UiKit.Switch(this, P, Notifier.isEnabled(this));
        pickupNotifySw.setOnToggle(on -> {
            getSharedPreferences("dedup", MODE_PRIVATE).edit()
                    .putBoolean(Notifier.KEY_PICKUP_NOTIFY, on).apply();
            Notifier.refreshExisting(this);
            refreshPickupNotifyRow();
            Toast.makeText(this, on ? "已开启取件码通知" : "已关闭取件码通知",
                    Toast.LENGTH_SHORT).show();
        });
        pickupNotifyRow = UiKit.row(this, P, R.drawable.ic_bell, "取件码通知",
                pickupNotifySub(), pickupNotifySw);
        perCard.addView(pickupNotifyRow);

        perCard.addView(UiKit.divider(this, P));
        perCard.addView(buildXiaomiSurfaceRows());

        // 4.4.0：允许联网检查（默认关；开=3天自动+点行在线查，关=说明框引导去夸克）
        perCard.addView(UiKit.divider(this, P));
        netSw = new UiKit.Switch(this, P, NetPolicy.autoNetAllowed(this));
        netSw.setOnToggle(on -> {
            NetPolicy.setAutoNetAllowed(this, on);
            Toast.makeText(this, on
                    ? "已开启联网检查\n仅用于更新与规则集，其余不联网"
                    : "已关闭联网检查 ✓\n不联网更安全，所有功能都能用",
                    Toast.LENGTH_LONG).show();
            refreshUpdateRow();
            refreshRuleRow();
        });
        updateRow = UiKit.row(this, P, R.drawable.ic_refresh, "允许联网检查",
                updateLabel(), netSw);
        updateRow.setOnClickListener(v -> {
            if (!NetPolicy.autoNetAllowed(this)) { showNetOffDialog(); return; }
            checkUpdateNow();
        });
        perCard.addView(updateRow);

        // 隐私开关：默认保留原文（「完整信息」与诊断定位依赖），关闭时立即清理已存正文。
        // 入口暂时隐藏，默认恒为开启；开关、清理逻辑与 rawKeepLabel() 保留，后续可复用。
        if (SHOW_RAW_KEEP_OPTION) {
            perCard.addView(UiKit.divider(this, P));
            UiKit.Switch rawSw = new UiKit.Switch(this, P, Privacy.keepRaw(this));
            rawSw.setOnToggle(on -> {
                Privacy.setKeepRaw(this, on);
                if (!on) {
                    PickupRepository.get(this).clearRawSourcesAsync(n -> { });
                    DiagEvents.clearPreviews(this);
                }
                Toast.makeText(this, on
                        ? "已开启保留来源原文\n「完整信息」可查看与复制原文"
                        : "已关闭保留来源原文\n已存正文与诊断摘要已清理，仍保留结构化排查信息",
                        Toast.LENGTH_LONG).show();
                refreshRawKeepRow();
            });
            rawKeepRow = UiKit.row(this, P, R.drawable.ic_shield, "保留来源原文",
                    rawKeepLabel(), rawSw);
            perCard.addView(rawKeepRow);
        }

        box.addView(perCard, UiKit.cardLp(this, 0f));

        // ==================== 关于 ====================
        // v4.0.2 第三轮：「排查问题向导」并入首页状态卡
        // （点状态卡 → 校验清单 → 「进入排查向导」），
        // 「反馈与支持」移到「关于」分组里。
        //
        // 用户原话：「把设置里的『反馈与支持』内容放到『关于』里面去。
        // 这样设置里面就可以少一个细分类，界面清爽一点。」
        //
        // 设置页于是只剩「基础设置」+「关于」两组，入口不再分散在多处。
        box.addView(UiKit.groupLabel(this, P, "关于"));
        LinearLayout aboutCard = UiKit.card(this, P);
        aboutCard.addView(toolRow(R.drawable.ic_info, "关于模块",
                appVersionLabel() + " · 作者 欧锴（O-kai）", v -> showAboutDialog()));
        aboutCard.addView(UiKit.divider(this, P));
        aboutCard.addView(toolRow(R.drawable.ic_github, "项目主页",
                "GitHub · 仓库、更新日志与 Issue", v -> openUrl(REPO_URL)));
        // v4.0.3 第二轮：原来这里是一个「反馈与支持」入口，点开再套一层弹窗，
        // 弹窗里还有「复制 JSON 诊断报告」和「GitHub Issues」。用户的要求是：
        // 那两项都去掉，剩下的三项直接平铺——设置页里不必再套一层。
        aboutCard.addView(UiKit.divider(this, P));
        aboutCard.addView(buildMissedRow());
        aboutCard.addView(UiKit.divider(this, P));
        aboutCard.addView(toolRow(R.drawable.ic_globe, "开发者酷安主页",
                "在酷安留言找作者", v -> openUrl(COOLAPK_URL)));
        aboutCard.addView(UiKit.divider(this, P));
        // v4.0.2 第八轮：卸载残留清理。
        //
        // sqlite3 与依赖库现在装在应用私有目录，卸载时系统会一起删掉；
        // 但旧版本把它们放在 /data/local/tmp（应用数据之外），
        // 升级上来的用户那里还留着约 1.5MB。这里手动清一次。
        // v4.0.3：原来这条只叫「清理旧版本残留」，现在把「卸载前清理」也收进来，
        // 但不新增分组/按钮——设置页仍然只有两组，这条也只是一行。
        aboutCard.addView(toolRow(R.drawable.ic_refresh, "清理与卸载",
                "旧版本残留 · 卸载后会在手机上留下什么",
                v -> showCleanupDialog()));
        box.addView(aboutCard, UiKit.cardLp(this, 0f));

        return sv;
    }

    /**
     * 更新日志的数据与展示规则统一放在 {@link ReleaseNotes}（v4.2.0 起）。
     *
     * <p>只在「新安装」和「更新后第一次打开」弹一次：按 versionCode 记，
     * 同版本不再打扰；装回旧版本也不会重复弹（码不一样就会弹一次，
     * 这反而符合直觉——版本确实变了）。
     */

    private void maybeShowWhatsNew() {
        if (isFinishing() || isDestroyed()) return;
        android.content.SharedPreferences sp =
                getSharedPreferences("pickup_whats_new", MODE_PRIVATE);
        int seen = sp.getInt("seen_version_code", 0);
        int now = AppVersion.code(this);
        if (seen == now) return;
        sp.edit().putInt("seen_version_code", now).apply();
        showWhatsNew(true);
    }

    /**
     * 更新说明 / 更新日志（v4.2.1）。
     *
     * @param auto true = 版本变化后自动弹的那次（标题「本次更新」）；
     *             false = 点首页版本号打开（标题「更新日志」）。
     *             两种都：点任意处关闭，点公众号那一行复制公众号名。
     */
    private void showWhatsNew(boolean auto) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        // 软件公众号放在第一眼就能看见的位置（与设置页 / 更多选项一致）
        LinearLayout wechat = UiKit.row(this, P, R.drawable.ic_chat, "软件公众号",
                "微信搜索：欧锴的宝藏屋", copyPill(this::copyWechatOfficial));
        wechat.setOnClickListener(v2 -> copyWechatOfficial());
        wrap.addView(wechat);

        wrap.addView(UiKit.divider(this, P));

        // 只放当前版本要点、一屏显示完、不滚动。
        // 标题一行、说明紧接着下一行，全部左对齐 —— 不做左右两列（对不齐、显得乱）。
        for (String[] h : ReleaseNotes.HIGHLIGHTS) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);

            TextView key = UiKit.text(this, h[0], 15f, P.accentInk);
            key.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            item.addView(key);

            TextView detail = UiKit.text(this, h[1], 12.5f, UiKit.INK2);
            detail.setLineSpacing(dp(3), 1f);
            detail.setPadding(0, dp(4), 0, 0);
            item.addView(detail);

            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.setMargins(0, dp(10), 0, 0);
            wrap.addView(item, ilp);

            if (h != ReleaseNotes.HIGHLIGHTS[ReleaseNotes.HIGHLIGHTS.length - 1]) {
                View sep = new View(this);
                sep.setBackgroundColor(P.line);
                LinearLayout.LayoutParams splp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 1);
                splp.setMargins(0, dp(9), 0, 0);
                wrap.addView(sep, splp);
            }
        }

        final android.app.Dialog[] holder = new android.app.Dialog[1];
        holder[0] = UiKit.dialog(this, P, R.drawable.ic_sparkle,
                auto ? "本次更新" : "更新日志",
                ReleaseNotes.CURRENT_VERSION + " · 点首屏版本号可随时回看",
                wrap, 0);
        final android.app.Dialog dlg = holder[0];

        if (dlg != null) {
            android.view.Window w = dlg.getWindow();
            if (w != null) {
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
                w.setGravity(Gravity.CENTER);
                // contentView 默认贴在 decor 顶部；把整张卡片放到真正的屏幕中央
                android.view.View decor = w.getDecorView();
                android.view.View content = decor.findViewById(android.R.id.content);
                if (content instanceof ViewGroup) {
                    ViewGroup cg = (ViewGroup) content;
                    if (cg.getChildCount() > 0) {
                        android.view.View child = cg.getChildAt(0);
                        ViewGroup.LayoutParams clp = child.getLayoutParams();
                        // UiKit.dialog 的外层容器高度是 MATCH_PARENT，
                        // 改 layoutParams.gravity 没用 —— 要改容器自身的 gravity。
                        if (child instanceof LinearLayout) {
                            ((LinearLayout) child).setGravity(Gravity.CENTER_VERTICAL);
                        }
                        if (clp instanceof android.widget.FrameLayout.LayoutParams) {
                            ((android.widget.FrameLayout.LayoutParams) clp).gravity = Gravity.CENTER;
                            child.setLayoutParams(clp);
                        }
                    }
                }
            }

            // 从首页版本号那里展开；关闭时收回到版本号。
            // 注意：必须缩放【整张白色卡片】，不能只缩放内容 ——
            // 只缩内容的话卡片不动，看着就不像从版本号长出来。
            final android.view.View[] card = { null };
            if (w != null) {
                android.view.View content = w.getDecorView().findViewById(android.R.id.content);
                if (content instanceof ViewGroup) {
                    ViewGroup outer = (ViewGroup) content;
                    if (outer.getChildCount() > 0 && outer.getChildAt(0) instanceof ViewGroup) {
                        ViewGroup shell = (ViewGroup) outer.getChildAt(0);
                        if (shell.getChildCount() > 0) card[0] = shell.getChildAt(0);
                    }
                }
            }

            Runnable playOpen = () -> {
                if (!dlg.isShowing() || card[0] == null) return;
                int[] a = new int[2], b = new int[2];
                if (headerSub != null) headerSub.getLocationOnScreen(a);
                card[0].getLocationOnScreen(b);
                // headerSub 本身是 MATCH_PARENT 宽，它的中心就是屏幕中心 ——
                // 用它会「只往上缩」。版本号文字在左边缘，取文字中心。
                float verX = a[0] + dp(36);
                float verY = a[1] + (headerSub == null ? 0 : headerSub.getHeight() / 2f);
                float curX = b[0] + card[0].getWidth() / 2f;
                float curY = b[1] + card[0].getHeight() / 2f;
                card[0].setPivotX(card[0].getWidth() / 2f);
                card[0].setPivotY(card[0].getHeight() / 2f);
                card[0].setScaleX(0.06f);
                card[0].setScaleY(0.06f);
                card[0].setAlpha(0f);
                card[0].setTranslationX(verX - curX);
                card[0].setTranslationY(verY - curY);
                card[0].animate().scaleX(1f).scaleY(1f).alpha(1f)
                        .translationX(0f).translationY(0f)
                        .setDuration(280)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator(1.3f))
                        .start();
            };
            if (card[0] != null) card[0].post(playOpen);

            final boolean[] closing = { false };
            Runnable closeWithAnim = () -> {
                if (closing[0]) return;
                closing[0] = true;
                if (card[0] == null) {
                    if (dlg.isShowing()) dlg.dismiss();
                    return;
                }
                int[] a = new int[2], b = new int[2];
                if (headerSub != null) headerSub.getLocationOnScreen(a);
                card[0].getLocationOnScreen(b);
                float verX = a[0] + dp(36);
                float verY = a[1] + (headerSub == null ? 0 : headerSub.getHeight() / 2f);
                float curX = b[0] + card[0].getWidth() / 2f;
                float curY = b[1] + card[0].getHeight() / 2f;
                card[0].animate().scaleX(0.06f).scaleY(0.06f).alpha(0f)
                        .translationX(verX - curX).translationY(verY - curY)
                        .setDuration(200)
                        .setInterpolator(new android.view.animation.AccelerateInterpolator())
                        .withEndAction(() -> {
                            if (dlg.isShowing()) dlg.dismiss();
                        }).start();
            };

            // 点内容任意处关闭（QQ 群那一行有自己的监听，不会误关）
            wrap.setOnClickListener(v2 -> closeWithAnim.run());
            // 卡片外面：把窗口撑成全屏，未被子 View 消费的点击都算「点空白」
            if (w != null) {
                w.getDecorView().setOnTouchListener((vv, ev) -> {
                    if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                        closeWithAnim.run();
                        return true;
                    }
                    return false;
                });
            }
        }
    }

    /**
     * 「界面模式」用的两段开关（v4.2.1）。
     *
     * <p>设置页和简洁模式的「更多选项」共用同一个控件——两处长得一样、行为一样，
     * 用户在哪边看到的都是「简洁 | 进阶」两个选项，点一下就能换。
     * 点当前那个不切换，改成弹说明（否则点了没反应像坏了）。
     */
    private View buildModeSegments() {
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(UiKit.bg(P.track, this, 13));
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        String[] labels = {"简洁", "进阶"};
        for (int i = 0; i < 2; i++) {
            final boolean wantSimple = (i == 0);
            boolean sel = wantSimple == simpleMode;
            TextView b = UiKit.text(this, labels[i], 12.5f, sel ? P.onAccent : UiKit.INK2);
            b.setGravity(Gravity.CENTER);
            b.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            b.setPadding(dp(13), dp(6), dp(13), dp(6));
            b.setBackground(sel ? UiKit.bg(P.accent, this, 10) : UiKit.bg(0, this, 10));
            b.setOnClickListener(v -> {
                if (wantSimple == simpleMode) {
                    showModeSwitchDialog();
                    return;
                }
                UiMode.set(this, wantSimple ? UiMode.SIMPLE : UiMode.ADVANCED);
                Toast.makeText(this, wantSimple ? "已切到简洁模式" : "已切到进阶模式",
                        Toast.LENGTH_SHORT).show();
                recreate();
            });
            seg.addView(b);
        }
        return seg;
    }

    /** 右侧的小按钮（v4.2.1）：说清楚「点一下会复制」，比箭头明确 */
    private View copyPill() {
        return copyPill(this::copyQqGroup);
    }

    /** v4.4.0：同款复制按钮，点击动作由调用方指定（QQ 群 / 公众号共用样式） */
    private View copyPill(Runnable action) {
        TextView t = UiKit.text(this, "复制", 12f, P.onAccent);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(6), dp(14), dp(6));
        t.setMinHeight(dp(48));
        t.setBackground(UiKit.bg(P.accent, this, 8));
        t.setOnClickListener(v -> action.run());
        return t;
    }

    /** 仅小米系系统提供负一屏 MIUI 组件入口 */
    private boolean isXiaomiWidgetDevice() {
        try {
            String os = Diagnostics.osLabel();
            return os != null && (os.startsWith("小米") || os.startsWith("MIUI"));
        } catch (Throwable t) {
            return false;
        }
    }

    /** 「外观」行的副标题：主题 + 底栏效果 */
    private String appearanceLabel() {
        return UiKit.themeModeLabel(this)
                + " · " + P.name
                + " · " + (UiKit.navBlur(this) ? "半透明底栏" : "实底栏");
    }

    /** 「界面字号」两档：小=新版、大=旧版（仅用于对比，定稿后可移除） */
    private View buildFontSizeSegments() {
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(UiKit.bg(P.track, this, 13));
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        String[] labels = {"小", "大"};
        boolean large = UiKit.largeFont(this);
        for (int i = 0; i < 2; i++) {
            final boolean wantLarge = (i == 1);
            boolean sel = wantLarge == large;
            TextView b = UiKit.text(this, labels[i], 12.5f, sel ? P.onAccent : UiKit.INK2);
            b.setGravity(Gravity.CENTER);
            b.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            b.setPadding(dp(14), dp(6), dp(14), dp(6));
            b.setBackground(sel ? UiKit.bg(P.accent, this, 10) : UiKit.bg(0, this, 10));
            b.setOnClickListener(v -> {
                if (wantLarge == UiKit.largeFont(this)) return;
                UiKit.setLargeFont(this, wantLarge);
                Toast.makeText(this, wantLarge ? "已切到大字号（旧版字号）" : "已切到小字号（新版字号）",
                        Toast.LENGTH_SHORT).show();
                rebuildUi();
            });
            seg.addView(b);
        }
        return seg;
    }

    private void refreshRawKeepRow() {
        if (rawKeepRow == null) return;
        LinearLayout col = (LinearLayout) rawKeepRow.getChildAt(1);
        if (col == null || col.getChildCount() < 2) return;
        TextView sub = (TextView) col.getChildAt(1);
        if (sub != null) sub.setText(rawKeepLabel());
    }

    private String rawKeepLabel() {
        return Privacy.keepRaw(this)
                ? "已开启：完整信息可展开原文，诊断保留正文摘要\n关闭后立即清理已存原文"
                : "已关闭：不再保存正文，诊断仍保留阶段、长度与脱敏摘要";
    }

    /** 「允许联网检查」行的副标题：说明范围与当前状态 */
    private String updateLabel() {
        return NetPolicy.autoNetAllowed(this)
                ? "仅更新与规则集用网 · 3 天一次 · 点此检查"
                : "已关闭更安全 · 仅更新与规则集用网";
    }

    /** 「官方规则集」行的副标题：关闭时改为引导去夸克网盘看最新版 */
    private String ruleSubtitle() {
        return NetPolicy.autoNetAllowed(this)
                ? "点击检查 · 长按强制覆盖"
                : "未联网更安全 · 点击查看最新版本";
    }

    private void refreshRuleRow() {
        if (ruleRowRef != null) {
            LinearLayout col = (LinearLayout) ruleRowRef.getChildAt(1);
            if (col != null && col.getChildCount() >= 2) {
                View sub = col.getChildAt(1);
                if (sub instanceof TextView) ((TextView) sub).setText(ruleSubtitle());
            }
        }
        if (ruleBadgeView != null) {
            ruleBadgeView.setText(NetPolicy.autoNetAllowed(this) ? "已是最新" : "未联网");
        }
    }

    /** 联网检查关闭时点规则集：小框说明 → 去夸克网盘（不直接弹浏览器） */
    private void showRulesOfflineDialog() {
        UiKit.dialog(this, P, R.drawable.ic_rules, "获取最新规则集",
                "不联网更安全，所有功能都能用。\n当前内置规则集：v" + PickupExtractor.getActiveRulesVersion()
                        + "\n\n最新规则集随新版本发布：去夸克网盘下载最新版即可（在浏览器/网盘里完成，不经过本模块）。"
                        + "如需在线检查，可在「设置 → 允许联网检查」开启。",
                null,
                UiKit.primary("去夸克网盘", () -> openQuarkDownload()),
                UiKit.ghost("取消", () -> {}));
    }

    /** 联网检查关闭时点更新行：说明 + 去夸克网盘 / 开启检查 */
    private void showNetOffDialog() {
        UiKit.dialog(this, P, R.drawable.ic_refresh, "联网检查已关闭",
                "不联网更安全，所有功能都能用。\n最新版本请到夸克网盘下载（在浏览器/网盘里完成，与本模块隔离）。\n"
                        + "确需在线检查更新与规则集时，可临时开启。",
                null,
                UiKit.primary("去夸克网盘", () -> openQuarkDownload()),
                UiKit.ghost("开启联网检查", () -> {
                    NetPolicy.setAutoNetAllowed(this, true);
                    if (netSw != null) netSw.setChecked(true, false);
                    refreshUpdateRow();
                    refreshRuleRow();
                    Toast.makeText(this, "已开启联网检查（仅更新与规则集用网）", Toast.LENGTH_SHORT).show();
                }),
                UiKit.ghost("取消", () -> {}));
    }

    private void refreshUpdateRow() {
        if (updateRow == null) return;
        LinearLayout col = (LinearLayout) updateRow.getChildAt(1);
        if (col == null || col.getChildCount() < 2) return;
        TextView sub = (TextView) col.getChildAt(1);
        if (sub != null) sub.setText(updateLabel());
    }

    /**
     * 「记录保留期」行的副标题。
     *
     * <p>v4.0.1：唯一来源在 {@link RecordManager#retentionSubText()}——
     * 设置页与「管理本地记录」弹窗都要显示这句话，各写一份迟早漂移。
     */
    private String retentionLabel() {
        return recordManager.retentionSubText();
    }

    /** v4.3：使用说明弹窗（原先是页面底部一大段裸露文字） */
    private void showUsageDialog() {
        String text =
                "1. 在 LSPosed 里启用本模块，作用域必勾「系统框架」\n"
                        + "   （置顶、带推荐标记那一项；旧版叫「Android 系统」）\n"
                        + "   再加：电话、短信、电话和短信存储\n"
                        + "   「笔记」和「Android 系统」可勾可不勾（后者与「系统框架」重复）\n\n"
                        + "2. 收到取件短信后自动保存：系统待办里一码一条、新码置顶，\n"
                        + "   App 内「待取件」同步出现，桌面小组件跟着刷新\n\n"
                        + "3. 通知可点击复制取件码；通知上「已取件」可一键勾选\n\n"
                        + "4. 需要 root（Magisk / KernelSU）授权一次；\n"
                        + "   sqlite3 缺失时首页会出现「一键部署」按钮\n\n"
                        + "5. 首次使用可点首页的「一键链路测试」验证整条链路\n\n"
                        + "6. 交流反馈：QQ 群 901543676（进群备注「取件码助手」）\n"
                        + "   或公众号「欧锴的宝藏屋」（微信搜索）";
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        TextView tv = UiKit.text(this, text, 13f, UiKit.INK2);
        tv.setLineSpacing(dp(4), 1.15f);
        tv.setPadding(dp(4), dp(4), dp(4), dp(4));
        sv.addView(tv);
        UiKit.dialog(this, P, R.drawable.ic_book, "使用说明", null, sv, 70,
                UiKit.primary("知道了", null)).show();
    }

    private View dividerWithTopPadding() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(UiKit.divider(this, P));
        return wrap;
    }

    private static String modeLabel(int mode) {
        if (mode == TodoWriter.MODE_MIN) return "极简";
        if (mode == TodoWriter.MODE_CUSTOM) return "自定义";
        return "完整";
    }

    /**
     * v4.8：写入格式这一行现在**不再可折叠**。
     *
     * v4.5 起编辑器默认展开（用户要求三种模式都要直接看到效果预览），
     * 但 toggleTplEditor 的折叠逻辑还留着——于是点一下这一行反而把编辑器
     * 收起来、页面突然变短（用户说的「它会缩小」），右侧值也跟着消失。
     *
     * 现在点击这一行只做一件事：确保编辑器展开（幂等），不收起。
     */
    private void toggleTplEditor() {
        if (tplEditorBox.getVisibility() != View.VISIBLE) {
            tplEditorBox.setVisibility(View.VISIBLE);
        }
        if (tplValueView != null) tplValueView.setVisibility(View.VISIBLE);
    }

    /** 模板编辑器（就地展开）：三模式分段 + 效果预览 + 自定义编辑 */
    private void buildTplEditor() {
        tplEditorBox.setPadding(0, dp(6), 0, dp(12));

        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(UiKit.bg(P.track, this, 14));
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        String[] labels = { "极简", "完整", "自定义" };
        modeBtns.clear();
        for (int i = 0; i < 3; i++) {
            final int mode = modeIds[i];
            TextView b = UiKit.text(this, labels[i], 13.5f, UiKit.INK2);
            b.setGravity(Gravity.CENTER);
            b.setPadding(0, dp(8), 0, dp(8));
            b.setOnClickListener(v -> switchMode(mode, labels[indexOfMode(mode)]));
            modeBtns.add(b);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            seg.addView(b, lp);
        }
        tplEditorBox.addView(seg);
        restyleModes();

        // 效果预览：标签 + 矢量图标（替代模板开头的 emoji）+ 文本
        tplPreview = new LinearLayout(this);
        tplPreview.setOrientation(LinearLayout.VERTICAL);
        tplPreview.setBackground(UiKit.bg(P.cardSoft, this, 12));
        tplPreview.setPadding(dp(12), dp(10), dp(12), dp(10));
        tplPreview.addView(UiKit.text(this, "效果预览：", 12.5f, UiKit.INK3));
        LinearLayout pvRow = new LinearLayout(this);
        pvRow.setOrientation(LinearLayout.HORIZONTAL);
        pvRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pvLp.setMargins(0, dp(4), 0, 0);
        tplPreview.addView(pvRow, pvLp);
        tplPreviewIcon = UiKit.icon(this, R.drawable.ic_box, 16, UiKit.INK2);
        LinearLayout.LayoutParams pilp = new LinearLayout.LayoutParams(dp(16), dp(16));
        pilp.setMargins(0, 0, dp(6), 0);
        tplPreviewIcon.setLayoutParams(pilp);
        pvRow.addView(tplPreviewIcon);
        tplPreviewText = UiKit.text(this, "", 12.5f, UiKit.INK2);
        tplPreviewText.setLineSpacing(dp(2), 1.05f);
        pvRow.addView(tplPreviewText, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tplEditorBox.addView(tplPreview, UiKit.cardLp(this, 8));

        tplEditBtn = smallButton("编辑模板", "ghostLine", R.drawable.ic_template);
        tplEditorBox.addView(tplEditBtn, UiKit.cardLp(this, 8));
        // v4.5：编辑按钮只在「自定义」模式下可见（极简/完整是预设格式，无可编辑内容）
        tplEditBtn.setVisibility(
                currentMode == TodoWriter.MODE_CUSTOM ? View.VISIBLE : View.GONE);
        tplEditBtn.setOnClickListener(v -> {
            tplEdit.setText(getSharedPreferences(PREFS, MODE_PRIVATE).getString("todo_custom", TPL_DEFAULT));
            tplEdit.setVisibility(View.VISIBLE);
            tplBtnRow.setVisibility(View.VISIBLE);
            tplEditBtn.setVisibility(View.GONE);
            tplPreview.setVisibility(View.GONE);
            // v4.3：进入编辑态时才露出占位符说明
            if (tplVarHelp != null) tplVarHelp.setVisibility(View.VISIBLE);
        });

        tplEdit = new EditText(this);
        tplEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tplEdit.setTextColor(UiKit.INK2);
        tplEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        tplEdit.setBackground(UiKit.bg(P.cardSoft, this, 12, P.line, 1f));
        tplEdit.setPadding(dp(12), dp(10), dp(12), dp(10));
        tplEdit.setHint("自定义模板，占位符：{code} {source} {place} {time}");
        tplEdit.setVisibility(View.GONE);
        tplEditorBox.addView(tplEdit, UiKit.cardLp(this, 8));

        // v4.2：自定义模式的占位符说明。
        // 用户反馈：选了「自定义」却看不到有哪些占位符，占位符被删掉后就不知道怎么写了。
        // 这里在编辑框下方常驻一张说明卡，逐条列出占位符与它代表的内容。
        tplVarHelp = UiKit.card(this, P);
        tplVarHelp.setPadding(dp(13), dp(11), dp(13), dp(11));
        TextView vhTitle = UiKit.text(this, "可用占位符（点击可插入）", 12.5f, UiKit.INK3);
        tplVarHelp.addView(vhTitle);
        String[][] vars = {
                {"{code}", "取件码，如 6-4-3009（必填）"},
                {"{source}", "来源，如 菜鸟驿站（识别不到显示 —）"},
                {"{place}", "地点，如 江南绿城西门（识别不到显示 —）"},
                {"{time}", "写入时间，如 2026-10-22 00:39"},
        };
        for (String[] v : vars) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(7), 0, 0);
            TextView key = UiKit.text(this, v[0], 12.5f, P.accentInk);
            key.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                    dp(66), ViewGroup.LayoutParams.WRAP_CONTENT);
            row.addView(key, klp);
            row.addView(UiKit.text(this, v[1], 12f, UiKit.INK3),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.setOnClickListener(click -> {
                int st = tplEdit.getSelectionStart();
                if (st < 0) st = tplEdit.getText().length();
                tplEdit.getText().insert(st, v[0]);
            });
            tplVarHelp.addView(row);
        }
        // v4.3：占位符说明默认隐藏，只有「自定义模式 + 点了编辑模板」时才显示。
        // 用户要求：正常状态下不要把这些没意义的东西显示出来。
        tplVarHelp.setVisibility(View.GONE);
        tplEditorBox.addView(tplVarHelp, UiKit.cardLp(this, 8));

        tplBtnRow = new LinearLayout(this);
        tplBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        tplBtnRow.setVisibility(View.GONE);
        TextView save = smallButton("保存", "primary");
        TextView reset = smallButton("恢复默认", "mute");
        TextView cancel = smallButton("取消", "mute");
        tplBtnRow.addView(save, weighted(1f, 0));
        tplBtnRow.addView(reset, weighted(1f, 8));
        tplBtnRow.addView(cancel, weighted(1f, 8));
        tplEditorBox.addView(tplBtnRow, UiKit.cardLp(this, 8));
        cancel.setOnClickListener(v -> collapseTplEditState());
        reset.setOnClickListener(v -> {
            tplEdit.setText(TPL_DEFAULT);
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("todo_custom", TPL_DEFAULT).apply();
            ProcessSync.push(this);
            Toast.makeText(this, "已恢复默认模板", Toast.LENGTH_SHORT).show();
            collapseTplEditState();
        });
        save.setOnClickListener(v -> {
            String t = tplEdit.getText().toString().trim();
            if (t.isEmpty()) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("todo_custom", TPL_DEFAULT).apply();
                ProcessSync.push(this);
                Toast.makeText(this, "内容为空，已恢复默认模板", Toast.LENGTH_SHORT).show();
                collapseTplEditState();
                return;
            }
            if (t.length() > 500) {
                Toast.makeText(this, "模板过长（" + t.length() + "/500 字），请精简", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!t.contains("{code}")) {
                Toast.makeText(this, "模板必须包含 {code} 占位符（否则待办里看不到取件码）",
                        Toast.LENGTH_LONG).show();
                return;
            }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("todo_custom", t).apply();
            ProcessSync.push(this);
            Toast.makeText(this, "自定义模板已保存并生效 ✓", Toast.LENGTH_SHORT).show();
            collapseTplEditState();
        });

        renderTplPreview();
    }

    private void collapseTplEditState() {
        if (tplEdit != null) tplEdit.setVisibility(View.GONE);
        if (tplBtnRow != null) tplBtnRow.setVisibility(View.GONE);
        if (tplPreview != null) tplPreview.setVisibility(View.VISIBLE);
        if (tplVarHelp != null) tplVarHelp.setVisibility(View.GONE);   // v4.3：收起时一并隐藏
        if (tplEditBtn != null) {
            tplEditBtn.setVisibility(currentMode == TodoWriter.MODE_CUSTOM ? View.VISIBLE : View.GONE);
        }
        renderTplPreview();
    }

    private int indexOfMode(int mode) {
        for (int i = 0; i < modeIds.length; i++) if (modeIds[i] == mode) return i;
        return 1;
    }

    private void switchMode(int mode, String label) {
        if (mode == currentMode) return;
        currentMode = mode;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("todo_mode", mode).apply();
        ProcessSync.push(this);
        restyleModes();
        // v4.4：切换模式时先收起编辑态（否则自定义→极简时编辑框会残留），
        // 再渲染预览——三种模式都必须能看到效果预览
        collapseTplEditState();
        if (tplPreview != null) tplPreview.setVisibility(View.VISIBLE);
        renderTplPreview();
        // v4.8：同步刷新右侧的值文字。
        // 之前这里漏了——tplValueView 在创建后再没被更新过，
        // 于是无论切到哪个模式，右边永远显示进入页面时的那个值，
        // 必须退出重进才正确。这是「很低级的错误」的真正原因。
        syncTplValueView();
        Toast.makeText(this, "待办模板已切换为「" + label + "」", Toast.LENGTH_SHORT).show();
    }

    /**
     * v4.8：把「写入格式」右侧的值文字同步成当前模式。
     *
     * 注意可见性：编辑器展开时该文字是被隐藏的（由 toggleTplEditor 控制），
     * 所以这里只改文字、不动可见性，避免把收起状态下的文字又露出来。
     */
    private void syncTplValueView() {
        if (tplValueView == null) return;
        tplValueView.setText(modeLabel(currentMode));
    }

    private void restyleModes() {
        for (int i = 0; i < modeBtns.size(); i++) {
            boolean sel = modeIds[i] == currentMode;
            TextView b = modeBtns.get(i);
            b.setTextColor(sel ? P.onAccent : UiKit.INK2);
            b.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            b.setBackground(sel ? UiKit.bg(P.accent, this, 11) : UiKit.bg(0x00000000, this, 11));
        }
    }

    private void renderTplPreview() {
        if (tplPreviewText == null) return;
        String savedTpl = getSharedPreferences(PREFS, MODE_PRIVATE).getString("todo_custom", TPL_DEFAULT);
        String text;
        if (currentMode == TodoWriter.MODE_CUSTOM) {
            text = renderTemplate(savedTpl, "99-9-8888", "菜鸟驿站", "XX小区", "09-06 18:00");
        } else if (currentMode == TodoWriter.MODE_MIN) {
            text = "99-9-8888";
        } else {
            text = "取件码 99-9-8888｜菜鸟驿站｜XX小区｜09-06 18:00";
        }
        // 开头的 emoji 用矢量图标呈现（写入待办的文本本身不变）
        boolean hasEmoji = !text.isEmpty() && isEmoji(text.codePointAt(0));
        tplPreviewIcon.setVisibility(hasEmoji ? View.VISIBLE : View.GONE);
        tplPreviewText.setText(hasEmoji ? stripLeadingEmoji(text) : text);
    }

    /** 判断码点是否属于常见 emoji 区段 */
    private static boolean isEmoji(int cp) {
        return (cp >= 0x1F000 && cp <= 0x1FAFF) || (cp >= 0x2600 && cp <= 0x27BF)
                || (cp >= 0x2B00 && cp <= 0x2BFF) || cp == 0x2705 || cp == 0x274C;
    }

    /** 去掉开头连续的 emoji 与其后的空白 */
    private static String stripLeadingEmoji(String s) {
        if (s == null || s.isEmpty()) return "";
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            if (isEmoji(cp) || cp == 0xFE0F) i += Character.charCount(cp);
            else break;
        }
        String rest = s.substring(i);
        while (rest.startsWith(" ") || rest.startsWith("\u3000")) rest = rest.substring(1);
        return rest;
    }

    private static String renderTemplate(String tpl, String code, String source, String place, String time) {
        if (tpl == null || tpl.isEmpty()) return "（空模板）";
        return tpl.replace("{code}", code).replace("{source}", source)
                .replace("{place}", place).replace("{time}", time);
    }

    /** 外观面板：主题、配色与底栏效果。 */
    private void showAppearanceDialog() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        wrap.addView(UiKit.text(this, "主题", 12.5f, UiKit.INK3));
        String[] themes = {"跟随系统", "浅色", "深色"};
        int themeChecked = UiKit.themeMode(this);
        wrap.addView(segmentRow(themes, themeChecked, w -> {
            UiKit.setThemeMode(this, w);
            rebuildUi();
        }));

        wrap.addView(UiKit.spacer(this, 16));
        wrap.addView(UiKit.text(this, "配色", 12.5f, UiKit.INK3));
        String[] palettes = new String[UiKit.ALL.length];
        int paletteChecked = 0;
        for (int i = 0; i < UiKit.ALL.length; i++) {
            palettes[i] = UiKit.ALL[i].name;
            if (UiKit.ALL[i].id.equals(P.id)) paletteChecked = i;
        }
        final int pc = paletteChecked;
        wrap.addView(segmentRow(palettes, pc, w -> {
            UiKit.setPalette(this, UiKit.ALL[w]);
            rebuildUi();
        }));

        wrap.addView(UiKit.spacer(this, 16));
        wrap.addView(UiKit.text(this, "底栏效果", 12.5f, UiKit.INK3));
        String[] navStyles = {"半透明", "纯实底"};
        int navChecked = UiKit.navBlur(this) ? 0 : 1;
        wrap.addView(segmentRow(navStyles, navChecked, w -> {
            UiKit.setNavBlur(this, w == 0);
            rebuildUi();
        }));

        UiKit.dialog(this, P, R.drawable.ic_palette, "外观", null, wrap, 0);
    }

    /** 一排分段按钮 */
    private LinearLayout segmentRow(String[] labels, int checked,
                                    java.util.function.IntConsumer onPick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            boolean on = i == checked;
            TextView seg = UiKit.text(this, labels[i], 13.5f, on ? P.onAccent : P.accentInk);
            seg.setGravity(Gravity.CENTER);
            seg.setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
            seg.setPadding(0, dp(10), 0, dp(10));
            seg.setBackground(UiKit.bg(on ? P.accent : P.chipBg, this, 12));
            seg.setOnClickListener(v -> {
                if (onPick != null) onPick.accept(idx);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(i == 0 ? 0 : dp(8), 0, 0, 0);
            seg.setLayoutParams(lp);
            row.addView(seg);
        }
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, dp(8), 0, 0);
        row.setLayoutParams(rlp);
        return row;
    }

    /**
     * 「疑似漏抓错题本」这一行（v4.0.3 第二轮：从弹窗里搬出来，直接平铺）。
     *
     * <p>副标题里的条数会随清空变化，所以这里把「清空后刷新自己」的回调
     * 直接绑在行上——外层页面<strong>不能</strong>靠 {@link #rebuildUi()}
     * 来刷新：那个方法是 recreate()，会把正在显示的对话框一起销毁，
     * 用户点完「确认清空」会莫名其妙回到上一页。
     */
    private LinearLayout buildMissedRow() {
        final LinearLayout row = toolRow(R.drawable.ic_notebook, "疑似漏抓错题本",
                missedSub(missedCount()), null);
        // 点击事件单独设：toolRow 的参数里不能再引用 row 自己（「可能尚未初始化」）
        row.setOnClickListener(v -> showMissedSmsDialog(
                () -> setRowSub(row, missedSub(missedCount()))));
        return row;
    }

    /** 错题本当前条数（读失败时按 0，不让一行副标题把页面拖崩） */
    private int missedCount() {
        try {
            return MissedSmsStore.getAll(this).size();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String missedSub(int n) {
        return "当前 " + n + " 条 · 一键脱敏复制上报";
    }

    /** 就地改某一行的副标题（行结构固定：图标 / 文字列 / 右侧箭头） */
    private void setRowSub(LinearLayout row, String text) {
        if (row == null || text == null) return;
        try {
            LinearLayout col = (LinearLayout) row.getChildAt(1);
            ((TextView) col.getChildAt(1)).setText(text);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 简洁模式的「更多选项」。
     *
     * <p>v4.0.3 第二轮：这些原本摊在首页最下面——5 行卡片，用户得滚过整张
     * 写入格式卡才看得到，等于「藏起来了」；而它们全是低频操作。
     * 收进一个弹窗后，首页只留一个和「一键链路测试」同样分量的入口。
     *
     * <p>顺序：打赏在最前（用户要求，与进阶设置页把打赏提到最上方一致），
     * 之后是反馈 / 联系作者 / 关于，最后是「进阶模式」——
     * 它是切换形态的动作，放最末符合导航直觉。
     */
    private void showMoreOptionsDialog() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        wrap.addView(buildAppParcelRow());
        wrap.addView(UiKit.divider(this, P));
        wrap.addView(buildXiaomiSurfaceRows());
        wrap.addView(UiKit.divider(this, P));

        wrap.addView(toolRow(R.drawable.ic_heart, "打赏作者",
                "纯自愿，不影响任何功能",
                v -> startActivity(new Intent(this, DonateActivity.class))));
        wrap.addView(UiKit.divider(this, P));
        wrap.addView(buildMissedRow());
        wrap.addView(UiKit.divider(this, P));
        LinearLayout qqRow2 = UiKit.row(this, P, R.drawable.ic_phone, "开发者 QQ 群",
                "901543676 · 进群备注「取件码助手」", copyPill());
        qqRow2.setOnClickListener(v -> copyQqGroup());
        wrap.addView(qqRow2);
        // v4.4.0：与设置页顶部保持一致的「软件公众号 / 点击获取最新版本」两行
        wrap.addView(UiKit.divider(this, P));
        LinearLayout wechatRow2 = UiKit.row(this, P, R.drawable.ic_chat, "软件公众号",
                "微信搜索：欧锴的宝藏屋", copyPill(this::copyWechatOfficial));
        wechatRow2.setOnClickListener(v -> copyWechatOfficial());
        wrap.addView(wechatRow2);
        wrap.addView(UiKit.divider(this, P));
        LinearLayout latestRow2 = UiKit.row(this, P, R.drawable.ic_download, "点击获取最新版本",
                "国内用户跳转夸克网盘下载（长按可复制链接）", UiKit.chevron(this, P));
        latestRow2.setOnClickListener(v -> openQuarkDownload());
        latestRow2.setOnLongClickListener(v -> { copyQuarkLink(); return true; });
        wrap.addView(latestRow2);
        wrap.addView(UiKit.divider(this, P));
        wrap.addView(toolRow(R.drawable.ic_globe, "开发者酷安主页",
                "在酷安留言找作者", v -> openUrl(COOLAPK_URL)));
        wrap.addView(UiKit.divider(this, P));
        wrap.addView(toolRow(R.drawable.ic_info, "关于模块",
                appVersionLabel() + " · 作者 欧锴（O-kai）", v -> showAboutDialog()));
        wrap.addView(UiKit.divider(this, P));
        // v4.2.1：和设置页的「界面模式」完全对称——标题、副标题、右侧两段开关都一样，
        // 点这一行仍然弹切换说明。
        LinearLayout modeRow2 = UiKit.row(this, P, R.drawable.ic_grid, "界面模式",
                "简洁一页看完，进阶分四页", buildModeSegments());
        modeRow2.setOnClickListener(v -> showModeSwitchDialog());
        wrap.addView(modeRow2);

        UiKit.dialog(this, P, R.drawable.ic_grid, "更多选项", null, wrap, 0);
    }

    private View buildAppParcelRow() {
        UiKit.Switch toggle = new UiKit.Switch(this, P,
                getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(TodoProvider.APP_PARCEL_PREF, false));
        toggle.setOnToggle(on -> {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(TodoProvider.APP_PARCEL_PREF, on).apply();
            ProcessSync.push(this);
            Toast.makeText(this, on
                    ? "请在 LSPosed 作用域勾选菜鸟、拼多多，然后重新打开对应 App"
                    : "已关闭 App 内包裹提取", Toast.LENGTH_LONG).show();
        });
        String title = "App 内包裹提取";
        String subtitle = "菜鸟、拼多多的待取件码";
        if ("Xiaomi".equalsIgnoreCase(android.os.Build.MANUFACTURER)) {
            subtitle += " · 请允许取件码助手自启动和被其他应用启动";
        }
        LinearLayout row = UiKit.row(this, P, R.drawable.ic_box, title, subtitle, toggle);
        UiKit.bindSwitchRow(row, toggle, title + "，" + subtitle);
        return row;
    }

    private View buildXiaomiSurfaceRows() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        boolean islandCapable = HyperIsland.protocol(this) >= 2;
        UiKit.Switch islandSw = new UiKit.Switch(this, P, XiaomiSurfaces.islandEnabled(this));
        if (!islandCapable) {
            islandSw.setAlpha(0.38f);
            islandSw.setEnabled(false);
        } else {
            islandSw.setOnToggle(on -> {
                XiaomiSurfaces.setIslandEnabled(this, on);
                refreshXiaomiSurfaceSubs();
                Toast.makeText(this, on
                        ? "已开启超级岛（测试）\n通知将合并为聚合提醒，下一条取件码生效"
                        : (XiaomiSurfaces.active(this)
                                ? "已关闭超级岛\n背屏仍开启，通知保持聚合"
                                : "已关闭超级岛\n已恢复按取件码分条通知"),
                        Toast.LENGTH_LONG).show();
            });
        }
        islandRow = UiKit.row(this, P, R.drawable.ic_sparkle, "超级岛",
                islandSubtitle(islandCapable), islandSw);
        islandRow.setOnClickListener(v -> XiaomiSurfaces.prompt(this));
        box.addView(islandRow);

        box.addView(UiKit.divider(this, P));

        boolean rearCapable = RearScreen.available(this);
        UiKit.Switch rearSw = new UiKit.Switch(this, P, XiaomiSurfaces.rearEnabled(this));
        if (!rearCapable) {
            rearSw.setAlpha(0.38f);
            rearSw.setEnabled(false);
        } else {
            rearSw.setOnToggle(on -> {
                XiaomiSurfaces.setRearEnabled(this, on);
                refreshXiaomiSurfaceSubs();
                Toast.makeText(this, on
                        ? "已开启背屏（测试）\n如未生效请在说明里点「启用背屏」并重启一次"
                        : "已关闭背屏",
                        Toast.LENGTH_LONG).show();
            });
        }
        rearRow = UiKit.row(this, P, R.drawable.ic_pickup_card, "背屏",
                rearSubtitle(rearCapable), rearSw);
        rearRow.setOnClickListener(v -> XiaomiSurfaces.prompt(this));
        box.addView(rearRow);
        return box;
    }

    private String islandSubtitle(boolean capable) {
        if (!capable) return "当前系统未提供超级岛（焦点通知）能力";
        return XiaomiSurfaces.islandEnabled(this)
                ? "已开启（测试）：聚合通知 + 超级岛卡片"
                : "默认关闭：按取件码分条通知";
    }

    private String rearSubtitle(boolean capable) {
        if (!capable) return "当前设备未检测到背屏支持";
        return XiaomiSurfaces.rearEnabled(this)
                ? "已开启（测试）：背屏显示取件卡片"
                : "默认关闭：背屏不显示取件卡片";
    }

    private void refreshXiaomiSurfaceSubs() {
        setSurfaceSub(islandRow, islandSubtitle(HyperIsland.protocol(this) >= 2));
        setSurfaceSub(rearRow, rearSubtitle(RearScreen.available(this)));
    }

    private void setSurfaceSub(LinearLayout row, String text) {
        if (row == null) return;
        try {
            LinearLayout col = (LinearLayout) row.getChildAt(1);
            if (col != null && col.getChildCount() > 1) {
                View sub = col.getChildAt(1);
                if (sub instanceof TextView) ((TextView) sub).setText(text);
            }
        } catch (Throwable ignored) { }
    }

    // ================================================================
    //  事件：更新 / 反馈 / 关于
    // ================================================================

    private void checkUpdateNow() {
        if (!NetPolicy.autoNetAllowed(this)) { showNetOffDialog(); return; }
        Toast.makeText(this, "正在联网检查更新…", Toast.LENGTH_SHORT).show();
        UpdateCenter.checkNow(this, this::refreshHealth);
    }

    private void deploySqlite3() {
        deployBtn.setEnabled(false);
        Toast.makeText(this, "正在部署 sqlite3…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String res;
            try {
                res = Repair.deploySqlite3(this);
                // v4.0.3：部署没成功就直接做一次深度自检 + 自动修复。
                // 原先「sqlite3 自检与修复」是「反馈与支持」里的一个独立入口，
                // 现在那个入口删掉了——这条能力并进部署流程更合理：
                // 用户点「一键部署」要的就是「让它能用」，中间步骤不该让他再点一次。
                if (res == null || !res.contains("部署成功")) {
                    String repair = Repair.repairSqlite3(this);
                    res = res + "\n\n—— 已自动做一次深度自检 ——\n" + repair;
                }
            } catch (Throwable t) {
                res = "部署异常：" + t.getMessage();
            }
            final String r2 = res;
            runOnUiThread(() -> {
                deployBtn.setEnabled(true);
                Toast.makeText(this, r2, Toast.LENGTH_LONG).show();
                refreshHealth();
            });
        }).start();
    }

    /** 读系统属性（反射，不依赖隐藏 API；与 Diagnostics.prop 同款写法） */
    private static String sysProp(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            return (String) sp.getMethod("get", String.class).invoke(null, key);
        } catch (Throwable t) {
            return "";
        }
    }

    private void showVersionDialog() {
        ExtractorRules r = PickupExtractor.getActiveRules();
        String counts = r == null ? "—" :
                r.keywordAnchors.size() + " 组锚点词 / " + r.featureWords.size() + " 特征词 / "
                        + r.negativeKeywords.size() + " 负向词";
        // v4.2.1：设备名用 marketname（Build.MODEL 只是代号，如 25102RKBEC）；
        // HyperOS 完整版本号从 ro.build.version.incremental 读（如 OS4.0.8.0.XPMCNXM）。
        // 这两项用户提交 bug 时最常用，给全才不用回头再问。
        String market = sysProp("ro.product.marketname");
        String device = (market == null || market.trim().isEmpty())
                ? android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL : market.trim();
        // v4.3.1：系统那一行以前写死「小米 HyperOS」，魅族 / OPPO / 荣耀机器上显示是错的。
        // 现在与诊断报告共用 Diagnostics.osLabel()，按 ROM 分派，一处改两处同步。
        String msg = "模块版本：" + appVersionLabel() + " · " + AppVersion.buildLabel(this) + "\n"
                + "构建时间：" + AppVersion.builtAt(this) + "\n"
                + "设计：欧锴（O-kai）\n"
                + "规则集：v" + PickupExtractor.getActiveRulesVersion() + "\n"
                + "词表规模：" + counts + "\n"
                + "许可协议：MIT License\n\n"
                + "设备：" + device + "\n"
                + "系统：" + Diagnostics.osLabel() + "\n"
                + "Android " + android.os.Build.VERSION.RELEASE
                + " (API " + android.os.Build.VERSION.SDK_INT + ")\n"
                + "架构：" + String.join(", ", android.os.Build.SUPPORTED_ABIS) + "\n"
                + "写入目标：" + backendLabel();
        UiKit.dialog(this, P, R.drawable.ic_box, "项目版本信息", msg, null,
                UiKit.primary("知道了", null),
                UiKit.ghost("项目仓库", () -> openUrl(REPO_URL)));
    }

    private void showAgreementDialog() {
        UiKit.dialog(this, P, R.drawable.ic_file, "用户协议与隐私说明",
                "· 本项目以 MIT License 开源，仅供学习交流；使用即表示你自行承担相应风险。\n\n"
                        + "· 隐私：模块不申请短信权限，不收集、不上传任何个人信息；短信内容仅在本机处理，"
                        + "写入的是你自己的待办。来源原文默认仅保存在本机的「完整信息」中，供查看与复制；"
                        + "诊断只保留阶段、长度与脱敏摘要。\n\n"
                        + "· 联网（默认关闭）：不联网更安全，所有功能都能用。仅在「允许联网检查」开启时，"
                        + "才会访问 GitHub Releases 与规则集热更新；可随时关闭。\n\n"
                        + "· 下载隔离：新版本下载走夸克网盘（浏览器/网盘内完成），不经过本模块，"
                        + "把联网场景隔在模块外，保持模块最小联网面。\n\n"
                        + "· 风险提示：需要 root 与 LSPosed 环境；「冻结免疫直写」会给系统进程授权 root，"
                        + "请自行评估后再开启。", null,
                UiKit.primary("我知道了", null),
                UiKit.ghost("完整协议", () -> openUrl(REPO_URL + "/blob/main/LICENSE")));
    }

    private void showAboutDialog() {
        // v4.1.0：作者与版本固定在顶部，只有「合作者」列表滚动。
        // 合作者只会越加越多，全塞进一个 TextView 的话，滚动条会从作者名字旁边开始，
        // 而且以后再加人就得整段重排。
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);

        TextView ver = UiKit.text(this, "取件码助手 " + appVersionLabel(), 15.5f, UiKit.INK);
        ver.setTypeface(null, Typeface.BOLD);
        head.addView(ver);

        TextView desc = UiKit.text(this,
                "自动提取快递取件码，写入系统待办，并在 App 内留一份可查的记录",
                12.5f, UiKit.INK3);
        desc.setLineSpacing(dp(2), 1.05f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.setMargins(0, dp(6), 0, 0);
        head.addView(desc, dlp);

        // v4.3.1：补一行「支持哪些系统」。
        // 之前只有 README 和 FAQ 里散着写，App 里看不到——用户拿到模块后
        // 第一件事就是想确认「我这台能不能用」。
        TextView platforms = UiKit.text(this,
                "支持 HyperOS / MIUI · ColorOS · MagicOS · Flyme",
                12f, UiKit.INK3);
        platforms.setLineSpacing(dp(2), 1.05f);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.setMargins(0, dp(4), 0, 0);
        head.addView(platforms, plp);

        // —— 作者：单独一块，名字加粗放大，角色缩进在下面 ——
        TextView authorTag = UiKit.text(this, "作者", 11.5f, P.label);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.setMargins(0, dp(14), 0, dp(4));
        head.addView(authorTag, alp);

        TextView authorName = UiKit.text(this, "欧锴（O-kai）", 16f, P.accentInk);
        authorName.setTypeface(null, Typeface.BOLD);
        head.addView(authorName);

        TextView authorRole = UiKit.text(this, "项目发起与主要开发", 12f, UiKit.INK3);
        authorRole.setPadding(dp(18), dp(3), 0, 0);
        head.addView(authorRole);

        // v4.1.0：「合作者」这个小标题也固定在头部。
        // 跟着列表滚的话，往下滑会看到「1.」「2.」前面空一截，
        // 标题却跑到屏幕外，反而看不出这串名字是什么分组。
        TextView coTag = UiKit.text(this, "合作者", 11.5f, P.label);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, dp(14), 0, dp(3));
        head.addView(coTag, clp);

        // —— 合作者列表：只有这一块滚动 ——
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);

        addCredit(list, 1, "VWV2005", "ColorOS 适配",
                "最早实现 ColorOS 上的捕获与写入，奠定跨 ROM 支持基础");
        addCredit(list, 2, "Artifical0", "ColorOS Hook 修正",
                "修正 ColorOS 上失效的 Hook 类名，使短信在 ColorOS 16 可正常捕获");
        addCredit(list, 3, "Seven2023Six", "界面布局重构",
                "四 Tab 结构、UiKit 设计系统、矢量图标体系");
        addCredit(list, 4, "ByteJuno", "ColorOS 适配与体检修正",
                "通知通道参数校验、冻结后 Provider 唤醒放行、短信 Hook 类名；"
                        + "4.0.4 起：唤醒体检改读 DEX 类定义、设置开关的触摸与无障碍交互");
        addCredit(list, 5, "GXR-SX", "荣耀 MagicOS 适配",
                "日历待办走 CalendarProvider 写入（给日历权限即可，无需 root）、"
                        + "表结构运行时自适应、短信包名 com.hihonor.mms");
        addCredit(list, 6, "wangzhen9331", "桌面小组件方案参考",
                "小组件的行数自适应与「立即刷 + 补刷」时序参考其改版；"
                        + "实现与数据口径仍为本项目自有");
        addCredit(list, 7, "QQ群社区用户", "ColorOS 小组件引导",
                "ColorOS 16 上系统不出确认框，实测出「卡片 → 全部卡片 → 插件」"
                        + "这条二级入口并提供初版补丁");
        addCredit(list, 8, "709***560", "魅族 Flyme 适配",
                "确认 Flyme 沿用 AOSP 类名、短信与通知无需新增 Hook；"
                        + "待办后端按「没有样本就不猜」处理，只写内部记录");
        addCredit(list, 9, "zxcdeyouxiang", "nubia 系统 / Obsidian 适配",
                "PR #24 / #25：新增努比亚记事本与 Obsidian 写入后端，"
                        + "并修复 Shell、XML 属主与分组判重问题");
        addCredit(list, 10, "279***865", "vivo / iQOO 系统适配",
                "多次用 vivo 真机远程协助调试，打通系统待办适配的关键问题");
        addCredit(list, 11, "W1lsp0", "API 102 / App 内抓取 / 超级岛与背屏",
                "PR #21：迁移 libxposed API 102，新增菜鸟/拼多多 App 内包裹提取、"
                        + "小米超级岛与背屏提醒，并重设计主应用与小组件界面");

        TextView tail = UiKit.text(this,
                "LSPosed 模块仓库已上架，酷安同步更新\n遇到问题欢迎到 QQ 群、公众号或酷安主页找作者",
                12f, UiKit.INK3);
        tail.setLineSpacing(dp(3), 1.05f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMargins(0, dp(12), 0, 0);
        list.addView(tail, tlp);

        UiKit.dialog(this, P, R.drawable.ic_info, "关于模块",
                null, head, list, 46,
                UiKit.primary("知道了", null),
                UiKit.ghost("用户协议", this::showAgreementDialog),
                UiKit.ghost("更新日志", () -> openUrl(CHANGELOG_URL)));
    }

    /**
     * 关于页里的一条合作者（v4.1.0）。
     *
     * <p>名字独占一行并加粗，职责与说明缩进到下一行——
     * 合作者会一直加，条目必须能一行扫过去，又不能糊成一段。
     */
    private void addCredit(LinearLayout parent, int no, String name, String role, String detail) {
        TextView line = UiKit.text(this, no + ". " + name + " · " + role, 13.5f, UiKit.INK);
        line.setTypeface(null, Typeface.BOLD);
        line.setLineSpacing(dp(2), 1.05f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(8), 0, 0);
        parent.addView(line, lp);

        TextView sub = UiKit.text(this, detail, 12f, UiKit.INK3);
        sub.setLineSpacing(dp(3), 1.05f);
        sub.setPadding(dp(18), dp(2), 0, 0);   // 缩进对齐到名字之后，视觉上从属
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        parent.addView(sub, slp);
    }

    // ================================================================
    //  通知取件 / 冻结直写 / 写入目标
    // ================================================================

    private void onNotiToggle(boolean next) {
        boolean wasBlocked = Boolean.TRUE.equals(notiScopeBlocked);
        notiSwitchOn = next;
        toggleNotiHookFlag(next);
        notiScopeBlocked = null;
        if (next) checkNotiHookScopeAsync(true);
        renderNotiSwitchUi();
        String tip;
        if (!next) {
            tip = "通知取件提取已关闭（约 30 秒生效）";
        } else if (wasBlocked) {
            tip = NOTI_SCOPE_TOAST;
        } else {
            tip = "通知取件提取已开启 ✓（约 30 秒生效）\n"
                    + "将拦截菜鸟/京东/淘宝/拼多多等 App 的取件通知";
        }
        Toast.makeText(this, tip, Toast.LENGTH_LONG).show();
    }

    /** 渲染通知开关的「真实可用状态」：开关开着但缺 android 作用域时露出灰字说明 */
    private void renderNotiSwitchUi() {
        if (notiScopeHintView == null) return;
        boolean blocked = notiSwitchOn && Boolean.TRUE.equals(notiScopeBlocked);
        notiScopeHintView.setVisibility(blocked ? View.VISIBLE : View.GONE);
    }

    private void onSdwToggle(boolean next) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_SYS_DIRECT, next).apply();
        ProcessSync.push(this);
        if (next) {
            Toast.makeText(this, "已开启冻结免疫直写 ✓\n还需两步：\n"
                    + "1. Magisk/KernelSU 给「com.android.providers.telephony」（短信存储）授权 root\n"
                    + "2. 不用重启：开关约 5 秒生效，下一条短信就会走直写", Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, "已关闭冻结免疫直写（约 5 秒生效）",
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** 冻结直写：ColorOS / 荣耀 / vivo 显示（小米不需要此功能，默认关闭） */
    private void updateSdwDisplay() {
        String currentBackend = NotesBackend.detect(this);
        boolean isColorOs = NotesBackend.BACKEND_COLOROS_TODO.equals(currentBackend)
                || NotesBackend.BACKEND_COLOROS_NOTE.equals(currentBackend);
        boolean supported = isColorOs || NotesBackend.BACKEND_HONOR_TODO.equals(currentBackend)
                || NotesBackend.BACKEND_VIVO_TODO.equals(currentBackend);
        if (!supported) {
            sdwRow.setVisibility(View.GONE);
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_SYS_DIRECT, false).apply();
            if (sdwSw != null) sdwSw.setChecked(false, false);
            return;
        }
        sdwRow.setVisibility(View.VISIBLE);
        android.content.SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        boolean sdwOn;
        // vivo 是 4.3.1 才接入的后端，兜底要给系统框架授权 root，安全面变大。
        // 首次见到这一项时【默认关】，由用户自己决定；ColorOS/荣耀保持原来的默认开。
        boolean vivoFirstTime = NotesBackend.BACKEND_VIVO_TODO.equals(currentBackend)
                && !sp.contains(KEY_SYS_DIRECT);
        if (!sp.contains(KEY_SYS_DIRECT)) {
            sdwOn = !vivoFirstTime;
            sp.edit().putBoolean(KEY_SYS_DIRECT, true).apply();
            ProcessSync.push(this);
        } else {
            sdwOn = sp.getBoolean(KEY_SYS_DIRECT, true);
        }
        if (sdwSw != null) sdwSw.setChecked(sdwOn, false);
    }

    /**
     * 取件码写入目标（v4.0.3 第二轮：待办 + 软件内部记录）。
     *
     * <p>模型只有两处落点，默认都开：
     * <ul>
     *   <li><b>系统待办</b>——小米笔记待办；ColorOS 是日历待办与便签（两个独立的库）</li>
     *   <li><b>软件内部记录</b>——取件码落进本地库，首页顶部出现「待取件」，
     *       桌面小组件读的也是它</li>
     * </ul>
     *
     * <p>桌面小组件不在这张清单里。它不是一个写入目标：它没有自己的库，
     * 只是内部记录的展示投影——内部记录关掉，它自然没有内容可显示。
     */
    private void showBackendPicker() {
        java.util.Set<String> sel = NotesBackend.selection(this);

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        // 顺序：本机记录 → 系统待办 → 可选后端（Obsidian 永远最后，紧挨它的配置入口）。
        // 本机记录放第一，是因为它默认就开、也是用户最容易理解的那一项。
        boolean onDesk = WidgetPresence.has(this);
        addTargetRow(wrap, "软件内部记录",
                onDesk
                        ? "首页「待取件」和桌面小组件都读它"
                        : "首页显示「待取件」 · 可在桌面添加小组件",
                NotesBackend.TARGET_LOCAL, sel);
        wrap.addView(UiKit.divider(this, P));

        for (String t : NotesBackend.availableTodoTargets()) {
            addTargetRow(wrap, todoLabel(t), todoSub(t), t, sel);
            wrap.addView(UiKit.divider(this, P));
        }

        // 新后端是 opt-in：只在「写入目标」弹窗里给配置入口，不新增常驻卡片。
        TextView obsidianConfig = UiKit.button(this, P, "配置 Obsidian 库…", "ghostLine");
        obsidianConfig.setOnClickListener(v ->
                ObsidianNubiaUi.showObsidianSettings(this));
        // v4.4.0：只有 Obsidian 待办开关打开时才显示配置入口（首次打开时已自动弹配置，
        // 平时关着不需要一个常驻按钮占位置）
        obsidianConfigBtn = obsidianConfig;
        obsidianConfig.setVisibility(sel.contains(NotesBackend.BACKEND_OBSIDIAN)
                ? View.VISIBLE : View.GONE);
        wrap.addView(obsidianConfig);
        wrap.addView(UiKit.divider(this, P));

        // 侦察入口只在 nubia/红魔/中兴系机型露出：别的机器上没有那个库，
        // 摆一个「侦察」按钮只会让人点进去看到一堆「没找到」。
        if (NubiaNotesBackend.looksLikeNubia()) {
            TextView nubiaRecon = UiKit.button(this, P, "侦察 nubia 记事本…", "ghostLine");
            nubiaRecon.setOnClickListener(v ->
                    ObsidianNubiaUi.showNubiaRecon(this));
            wrap.addView(nubiaRecon);
            wrap.addView(UiKit.divider(this, P));
        }

        UiKit.dialog(this, P, R.drawable.ic_target, "取件码写入目标",
                "默认两处都开：系统待办（跟着" + NotesBackend.cloudAccountName()
                        + "云同步，别的设备也能看到）和软件内部记录（只在本机，首页与小组件读它）。\n\n"
                        + "需要的话还能加一个可选的 Obsidian：把码写进你库里的 .md，"
                        + "不用账号，也不联网。\n\n"
                        + "至少留一个目标。关掉内部记录会清空 App 内记录并移除桌面小组件，"
                        + "系统待办不受影响。",
                wrap, 0, UiKit.primary("完成", null));
    }

    /** 一行「目标 + 开关」 */
    private void addTargetRow(LinearLayout parent, String title, String sub,
                              String target, java.util.Set<String> sel) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = UiKit.text(this, title, 14.5f, P.navInk);
        col.addView(t);
        TextView s2 = UiKit.text(this, sub, 11.5f, P.muteInk);
        s2.setLineSpacing(dp(1), 1f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, dp(3), 0, 0);
        col.addView(s2, slp);
        row.addView(col, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        UiKit.Switch sw = new UiKit.Switch(this, P, sel.contains(target));
        col.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        UiKit.bindSwitchRow(row, sw, title + "，" + sub);
        sw.setOnToggle(checked -> {
            java.util.Set<String> now = NotesBackend.selection(this);

            // ---------- 打开 ----------
            if (checked) {
                now.add(target);
                NotesBackend.saveSelection(this, now);
                refreshObsidianConfigVisibility(now);
                if (NotesBackend.TARGET_LOCAL.equals(target)) {
                    // 组件被停用时就一起放回来；桌面上原来那个实例已经被系统摘掉，
                    // 需要用户重新添加——这正是「关掉就没意义，打开再加回来」的路径。
                    LocalRecord.restoreWidget(this);
                }
                // 打开 Obsidian 却没配库路径时，写入会失败得无声无息。
                // 当场把配置弹出来，用户填完就能用；取消也不回滚开关（副标题已写明要配）。
                if (NotesBackend.BACKEND_OBSIDIAN.equals(target)
                        && !ObsidianBackend.isConfigured(this)) {
                    ObsidianNubiaUi.showObsidianSettings(this);
                }
                afterTargetChanged();
                return;
            }

            // ---------- 关闭 ----------
            if (NotesBackend.TARGET_LOCAL.equals(target)) {
                if (!NotesBackend.canTurnLocalOff(this)) {
                    sw.setChecked(true, false);
                    UiKit.info(this, P, R.drawable.ic_target, "先勾一个系统待办",
                            "「软件内部记录」关掉之后，取件码就只剩系统待办这一个去处。\n\n"
                                    + "请先打开上面任意一个待办目标，再回来关它。");
                    return;
                }
                // 关它等于删数据，必须先确认；取消时把开关恢复原位
                sw.setChecked(false, false);
                sw.setEnabled(false); // wait for the asynchronous count and confirmation
                confirmTurnLocalOff(() -> {
                    sw.setChecked(true, false);
                    sw.setEnabled(true);
                });
                return;
            }

            now.remove(target);
            if (now.isEmpty()) {
                // 内部记录也关着，再关最后一个待办就什么都不剩了
                sw.setChecked(true, false);
                Toast.makeText(this, "至少要保留一个写入目标", Toast.LENGTH_SHORT).show();
                return;
            }
            NotesBackend.saveSelection(this, now);
            refreshObsidianConfigVisibility(now);
            afterTargetChanged();
        });
        row.addView(sw, new LinearLayout.LayoutParams(dp(52), dp(31)));
        parent.addView(row);
    }

    /** Obsidian 待办开/关时同步「配置 Obsidian 库…」按钮显隐 */
    private void refreshObsidianConfigVisibility(java.util.Set<String> sel) {
        if (obsidianConfigBtn == null) return;
        obsidianConfigBtn.setVisibility(sel != null && sel.contains(NotesBackend.BACKEND_OBSIDIAN)
                ? View.VISIBLE : View.GONE);
    }

    /** 目标变了之后要一起刷新的一串界面与跨进程状态（包级可见：ObsidianNubiaUi 保存配置后也需触发） */
    void afterTargetChanged() {
        ProcessSync.push(this);
        refreshBackendValue();
        applyBackendDependentUi();
        headerSub.setText(headerSubtitle(currentTab));
        refreshHealth();

        // 首页最上面那块「待取件」是 build 时就定死的结构：内部记录关着时
        // 根本没创建这张卡。开关一变，结构就变了，只能整页重建；
        // 只切换「待办目标」时结构没变，不重建（否则会打断用户连续调整）。
        boolean localOn = LocalRecord.isOn(this);
        boolean cardBuilt = pickupCard != null;
        if (localOn != cardBuilt) {
            recreate();
        }
    }

    /**
     * 关闭「软件内部记录」前的二次确认。
     *
     * <p>用户的要求是「只要调整开关，记录就清除」——所以要真的清，但清之前
     * 必须把「会删多少条、删了就回不来」说清楚。条数走 Room 异步查询，
     * 主线程同步查会被 Room 拒绝并吞掉异常（那边永远是 0）。
     *
     * @param onCancel 用户点了「取消」时把开关拨回去
     */
    private void confirmTurnLocalOff(Runnable onCancel) {
        PickupRepository.get(this).countAllAsync(n -> {
            if (isFinishing() || isDestroyed()) return;
            String msg = (n > 0
                    ? "App 内的 " + n + " 条取件记录会被立即删除，不可恢复。\n\n"
                    : "App 内当前没有取件记录。\n\n")
                    + "桌面上的小组件也会一起移除。系统待办里的记录不受影响。\n\n"
                    + "重新打开后可以从头开始记录；想在桌面再看，到「设置 → 桌面小组件」"
                    + "重新添加即可。";
            android.app.Dialog confirmation = UiKit.dialog(this, P, R.drawable.ic_target, "关闭「软件内部记录」", msg, null,
                    UiKit.primary("关闭并清空", () -> {
                        // 先把开关落盘：清库是异步的，这中间万一来了新短信，
                        // 也不该再往「已经关掉」的库里写。
                        NotesBackend.setLocalSelected(this, false);
                        LocalRecord.clearAllAsync(this, cleared -> {
                            // 清完再让组件退场，否则它刷新的还是清库前的旧内容
                            LocalRecord.retireWidget(this);
                            ProcessSync.push(this);
                            android.util.Log.i("PICKUPDEBUG",
                                    "local record OFF: cleared=" + cleared);
                            Toast.makeText(this,
                                    cleared > 0 ? "已删除 " + cleared + " 条记录" : "已关闭软件内部记录",
                                    Toast.LENGTH_SHORT).show();
                            // 首页整块要消失，直接重建最省事（与模式切换同一套做法）
                            recreate();
                        });
                    }),
                    UiKit.ghost("取消", onCancel));
            // Back/outside cancellation is the same as pressing the explicit Cancel button.
            confirmation.setOnCancelListener(d -> onCancel.run());
        });
    }

    private String todoLabel(String backend) {
        if (NotesBackend.BACKEND_XIAOMI.equals(backend)) return "小米笔记 待办";
        if (NotesBackend.BACKEND_HONOR_TODO.equals(backend)) return "荣耀日历 待办";
        if (NotesBackend.BACKEND_COLOROS_NOTE.equals(backend)) return "ColorOS 便签 笔记";
        if (NotesBackend.BACKEND_OBSIDIAN.equals(backend)) return "Obsidian 待办";
        if (NotesBackend.BACKEND_NUBIA.equals(backend)) return "nubia 记事本";
        if (NotesBackend.BACKEND_VIVO_TODO.equals(backend)) return "vivo 待办";
        return "ColorOS 日历 待办";
    }

    private String todoSub(String backend) {
        if (NotesBackend.BACKEND_XIAOMI.equals(backend)) return "写进小米笔记的待办列表";
        if (NotesBackend.BACKEND_HONOR_TODO.equals(backend)) return "写进日历的「待办」（MagicOS 默认，无需 root）";
        if (NotesBackend.BACKEND_COLOROS_NOTE.equals(backend)) return "在便签里建一条置顶笔记";
        if (NotesBackend.BACKEND_OBSIDIAN.equals(backend)) return "写进库里的 Markdown 任务（需先配置路径）";
        if (NotesBackend.BACKEND_NUBIA.equals(backend)) return "写进 nubia 记事本待办";
        if (NotesBackend.BACKEND_VIVO_TODO.equals(backend)) return "写进 vivo 待办（OriginOS 日历 Todos 表）";
        return "写进日历的「待办」（ColorOS 16 默认）";
    }

    /**
     * 写入目标变了之后，联动其它行的可见性（v4.0.3）。
     *
     * <p>目前只有一条：「仅内部记录」（不写任何系统待办）时隐藏「写入格式」——
     * 那个模板只决定**写进待办的文字长什么样**，不写待办了，留着一张
     * 点了没效果的卡片只会让人困惑。
     */
    private void applyBackendDependentUi() {
        boolean noTodo = NotesBackend.todoTargets(this).isEmpty();
        if (tplCardRef != null) {
            tplCardRef.setVisibility(noTodo ? View.GONE : View.VISIBLE);
        }
    }

    /**
     * v4.6：就地重建「取件码写入目标」右侧的值视图。
     *
     * 该行右侧不是单个 TextView，而是「自动/手动 · 目标名」的组合 View，
     * 无法靠 setText 更新，只能把它从父容器里换掉。
     */
    private void refreshBackendValue() {
        if (backendRowRef == null || backendValueHolder == null) return;
        View fresh = buildBackendValueView();
        // 组合 View 是 backendAcc 里的子项，用新的替换旧的
        backendValueHolder.removeAllViews();
        backendValueHolder.addView(fresh);
    }

    private static String backendAppName(String value) {
        if (NotesBackend.BACKEND_XIAOMI.equals(value)) return "小米笔记";
        if (NotesBackend.BACKEND_HONOR_TODO.equals(value)) return "荣耀日历";
        if (NotesBackend.BACKEND_COLOROS_TODO.equals(value)) return "ColorOS 日历";
        if (NotesBackend.BACKEND_COLOROS_NOTE.equals(value)) return "ColorOS 便签";
        if (NotesBackend.BACKEND_OBSIDIAN.equals(value)) return "Obsidian";
        if (NotesBackend.BACKEND_NUBIA.equals(value)) return "nubia 记事本";
        if (NotesBackend.BACKEND_VIVO_TODO.equals(value)) return "vivo 待办";
        return "";
    }

    private boolean isPackageInstalled(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return false;
        } catch (Throwable t) {
            return true;   // 探测本身出错时按「已安装」放行，不因查询异常挡住用户
        }
    }

    /**
     * 写入目标的摘要文案（v4.0.3 第二轮）。
     *
     * <p>两处落点的组合只有三种形态：
     * 「小米笔记待办 · 内部记录」「日历待办 + 便签 · 内部记录」「仅内部记录」。
     * 不写待办时用「仅」开头，是为了让「我只想让 App 自己记着」一眼可辨。
     */
    private String backendLabel() {
        java.util.List<String> targets = NotesBackend.todoTargets(this);
        boolean local = NotesBackend.localSelected(this);
        StringBuilder sb = new StringBuilder();
        if (targets.isEmpty()) {
            return local ? "仅内部记录" : "未选择";
        }
        for (int i = 0; i < targets.size(); i++) {
            if (i > 0) sb.append(" + ");
            sb.append(shortName(targets.get(i)));
        }
        if (local) sb.append(" · 内部记录");
        return sb.toString();
    }

    private String shortName(String backend) {
        if (NotesBackend.BACKEND_XIAOMI.equals(backend)) return "小米笔记待办";
        if (NotesBackend.BACKEND_HONOR_TODO.equals(backend)) return "日历待办";
        if (NotesBackend.BACKEND_COLOROS_NOTE.equals(backend)) return "便签";
        if (NotesBackend.BACKEND_OBSIDIAN.equals(backend)) return "Obsidian 待办";
        if (NotesBackend.BACKEND_NUBIA.equals(backend)) return "nubia 记事本";
        if (NotesBackend.BACKEND_VIVO_TODO.equals(backend)) return "vivo 待办";
        return "日历待办";
    }

    /**
     * 「取件码写入目标」右侧的值。
     *
     * <p>v4.0.3 第二轮去掉了「自动 / 手动」前缀：新模型下这两处是并列的落点，
     * 「自动识别一个后端」这个概念已经不存在了。再挂一个「自动」，
     * 用户看到「自动 · 小米笔记待办 · 内部记录」只会更困惑。
     */
    private View buildBackendValueView() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER_VERTICAL);

        TextView target = UiKit.text(this, backendLabel(), 13f, UiKit.INK2);
        target.setSingleLine(true);
        wrap.addView(target);
        return wrap;
    }

    /** v4.5：首页官方规则集右侧的徽标（点击可手动拉取最新规则） */
    private TextView ruleBadgeView;
    /** v4.5：手动拉取规则的节流时间戳（毫秒） */
    private long lastRuleCheckMs = 0L;
    /** v4.5：手动拉取规则的最小间隔（8 秒，防止连点） */
    private static final long RULE_CHECK_INTERVAL_MS = 8_000L;

    /**
     * v4.5：点「官方规则集」手动拉取最新规则。
     *
     * 设计要点：
     *  1. 节流：8 秒内只允许触发一次，连点无效（用户要求 5–10 秒）
     *  2. 复用现成的 UpdateCenter 检查逻辑，不另写一套网络请求
     *  3. 过程中把徽标改成「检查中…」，给用户明确反馈
     *  4. 结束后恢复徽标并 Toast 结果；规则真的更新了才提示重启相关通道
     */
    private void checkRulesManually() { checkRulesManually(false); }

    /** @param force true=长按强制用云端覆盖本地（跳过版本/时间仲裁，安全检查保留） */
    private void checkRulesManually(boolean force) {
        long now = System.currentTimeMillis();
        long delta = now - lastRuleCheckMs;
        if (delta < RULE_CHECK_INTERVAL_MS) {
            long wait = (RULE_CHECK_INTERVAL_MS - delta) / 1000 + 1;
            Toast.makeText(this, "刚检查过，请 " + wait + " 秒后再试", Toast.LENGTH_SHORT).show();
            return;
        }
        lastRuleCheckMs = now;

        final int before = PickupExtractor.getActiveRulesVersion();
        if (ruleBadgeView != null) ruleBadgeView.setText("检查中…");

        final Context appCtx = getApplicationContext();
        new Thread(() -> {
            final int rr;
            try {
                rr = force ? UpdateCenter.fetchRulesForced(appCtx)
                        : UpdateCenter.fetchRules(appCtx);
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    if (ruleBadgeView != null) ruleBadgeView.setText("已是最新");
                    Toast.makeText(this, "检查失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                });
                return;
            }
            final int after = PickupExtractor.getActiveRulesVersion();
            runOnUiThread(() -> {
                String label;
                String msg;
                if (rr == 1) {
                    label = "已更新";
                    msg = "规则集已更新到 v" + after + " ✓";
                } else if (rr == 2) {
                    label = "已是最新";
                    msg = force ? "云端规则已与本地一致（v" + after + "）"
                            : "规则集已是最新（v" + after + "）";
                } else if (rr == 4) {
                    label = "校验未过";
                    msg = "规则校验未通过，已拒绝更新（镜像不一致或版本不兼容）";
                } else {
                    label = "已是最新";
                    msg = "未联网或网络不可用；可去夸克网盘下载最新版";
                }
                if (ruleBadgeView != null) ruleBadgeView.setText(label);
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                if (rr == 1 && after != before) rebuildUi();
            });
        }).start();
    }

    // ================================================================
    //  通知取件开关的真实可用状态（v3.1.1 逻辑原样保留）
    // ================================================================

    /** Local preferences are persisted first, then mirrored to framework preferences. */
    private boolean isNotiHookFlagOn() {
        // v4.5.0：默认开启（首次安装即可从通知里提取取件码）；用户手动关闭过的仍读回 false，不受影响。
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("noti_hook", true);
    }

    private void syncNotiConfiguration() { ProcessSync.push(this); }

    private void toggleNotiHookFlag(boolean on) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("noti_hook", on).apply();
        ProcessSync.push(this);
    }

    /** Query the framework service on demand; no root or private LSPosed database. */
    private void checkNotiHookScopeAsync(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastNotiScopeCheck < NOTI_SCOPE_CHECK_INTERVAL) return;
        lastNotiScopeCheck = now;
        if (!notiSwitchOn) {
            notiScopeBlocked = null;
            renderNotiSwitchUi();
            return;
        }
        new Thread(() -> {
            boolean blocked = false;
            try {
                blocked = systemMissingFromScope(Repair.lsposedStatus(this));
            } catch (Throwable ignored) { }
            final boolean b = blocked;
            runOnUiThread(() -> {
                notiScopeBlocked = b;
                renderNotiSwitchUi();
                if (b) Toast.makeText(this, NOTI_SCOPE_TOAST, Toast.LENGTH_LONG).show();
            });
        }).start();
    }

    private boolean systemMissingFromScope(Repair.LsposedStatus st) {
        if (st == null) return false;
        if (!st.scopeReadable || !st.moduleEnabled) return false;
        if (st.missingScope == null) return false;
        for (String p : st.missingScope.split("[、,，]")) {
            if ("system".equals(p.trim())) return true;
        }
        return false;
    }

    // ================================================================
    //  体检（首页状态卡 + 清单）
    // ================================================================

    private void refreshHealth() {
        refreshHealth(false);
    }

    /**
     * 体检分两级（v4.0.1）。
     *
     * <p><b>轻量体检</b>（默认，自动跑）：只查不需要 root 的两项
     * （LSPosed 注入 + 通知权限），<b>完全不调 su</b>，所以不会触发
     * Magisk 的「已授予超级用户权限」提示框。
     *
     * <p><b>完整体检</b>（需用户主动触发）：包含 root 授权、作用域、
     * sqlite3 部署、待办库访问——这些都要 su，会弹授权框。
     * 由用户长按状态卡或点清单里的「重新体检」触发。
     *
     * <p>为什么这么分：用户反馈「每次打开软件都弹超级用户授权提示，
     * 这信息没有价值、没有意义，因为我本身都已经一切正常了」。
     * 确实如此——环境正常时这个框提供不了任何信息，只是噪音。
     * 所以默认不再自动跑；真出问题时，用户主动点一下就能看到完整诊断。
     */
    private void refreshHealth(boolean force) {
        // 自动轻量体检不抢占进行中的完整体检（否则可能把完整清单覆盖回 2 项）
        if (!force && healthFullRunning) return;
        // v4.0.2 第三轮：手动点的体检，跑完后清单保持展开（结果留在眼前）
        healthManual = force;
        if (!force && lastHealthChecks != null
                && System.currentTimeMillis() - lastHealthAt < HEALTH_CACHE_TTL) {
            renderHealth(lastHealthChecks, lastHealthOk, lastHealthDeploy, lastHealthErr);
            return;
        }
        final long reqSeq = ++healthReqSeq;
        if (force) healthFullRunning = true;
        heroTitle.setText("正在检查…");
        heroSub.setText(force ? "完整体检需要 root 授权，约需 5-10 秒" : "快速检查，不触发 root 授权");
        heroIcon.setImageResource(R.drawable.ic_check);
        heroCard.setBackground(UiKit.bg(P.hero, this, 12));
        heroIcon.setColorFilter(P.heroInk, android.graphics.PorterDuff.Mode.SRC_IN);
        heroTitle.setTextColor(P.heroInk);
        heroSub.setTextColor(P.heroSubInk);
        // 手动体检时不要收起清单（用户正在看这一块）
        if (!force) checklistCard.setVisibility(View.GONE);
        deployBtn.setVisibility(View.GONE);
        troubleshootBtn.setVisibility(View.GONE);

        final boolean full = force;
        new Thread(() -> {
            List<Diagnostics.Check> checks;
            boolean needDeploy = false;
            boolean allOk = true;
            String err = null;
            try {
                // force=false → 轻量体检（不碰 su）；force=true → 完整体检
                checks = full ? Diagnostics.healthCheck(this)
                        : Diagnostics.lightHealthCheck(this);
                for (Diagnostics.Check c : checks) {
                    if (!c.ok) allOk = false;
                    if ("sqlite3 部署".equals(c.title) && !c.ok
                            && c.detail != null && c.detail.contains("一键部署")) {
                        needDeploy = true;
                    }
                }
            } catch (Throwable t) {
                checks = null;
                allOk = false;
                err = String.valueOf(t.getMessage());
            }
            // 完整体检刚用过 root（常驻通道已建立）：
            // 顺手把跨进程配置快照同步出去、并把旧版本留在 /data/local/tmp 的
            // sqlite3 + 依赖库清掉 —— 这两件事都不再额外唤 su，不会再弹授权框。
            if (full) {
                try { ProcessSync.flushIfReady(this); } catch (Throwable ignored) { }
                try { Repair.autoCleanupLegacyOnce(this); } catch (Throwable ignored) { }
            }
            final List<Diagnostics.Check> cs = checks;
            final boolean show = needDeploy, ok = allOk;
            final String errMsg = err;
            runOnUiThread(() -> {
                // 过期请求直接丢弃：只允许最新一次体检更新界面与缓存
                if (reqSeq != healthReqSeq) return;
                if (full) healthFullRunning = false;
                lastHealthChecks = cs;
                lastHealthOk = ok;
                lastHealthDeploy = show;
                lastHealthErr = errMsg;
                lastHealthAt = System.currentTimeMillis();
                lastHealthFull = full;
                renderHealth(cs, ok, show, errMsg, full);
            });
        }).start();
    }

    private void renderHealth(List<Diagnostics.Check> checks, boolean allOk, boolean needDeploy,
                              String err) {
        renderHealth(checks, allOk, needDeploy, err, lastHealthFull);
    }

    /**
     * @param full true = 完整体检结果；false = 轻量体检结果（2 项）。
     */
    private void renderHealth(List<Diagnostics.Check> checks, boolean allOk, boolean needDeploy,
                              String err, boolean full) {
        healthAllOk = allOk;
        int failed = 0;
        if (checks != null) for (Diagnostics.Check c : checks) if (!c.ok) failed++;
        int total = checks == null ? 0 : checks.size();

        if (err != null) {
            heroTitle.setText("体检异常");
            heroSub.setText(err);
            heroIcon.setImageResource(R.drawable.ic_alert);
            heroCard.setBackground(UiKit.bg(P.heroWarn, this, 12));
            heroIcon.setColorFilter(P.heroWarnInk, android.graphics.PorterDuff.Mode.SRC_IN);
            heroTitle.setTextColor(P.heroWarnInk);
            heroSub.setTextColor(P.heroWarnSubInk);
        } else if (allOk) {
            heroTitle.setText("模块已激活");
            if (full) {
                // 项数不再写死：体检项增加时（这轮加了「配置快照」）文案会自己跟上，
                // 否则会出现「清单里 7 项、副标题说 6 项」这种自相矛盾。
                int n = checks == null ? 0 : checks.size();
                heroSub.setText(n > 0
                        ? "LSPosed 服务已连接 · " + n + " 项体检全部通过"
                        : "LSPosed 服务已连接 · 体检全部通过");
            } else {
                // v4.0.2：轻量体检只覆盖 2 项，措辞必须准确——
                // 说「全部通过」会让用户以为跑过完整检测，那是骗人。
                //
                // v4.0.2 第三轮：点击语义变了（现在是展开清单，不是跑体检），
                // 文案跟着改，否则会误导用户以为点一下就会弹 root 授权。
                heroSub.setText("LSPosed 服务已连接 · 点此查看校验清单");
                heroSub.setMaxLines(1);
                heroSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            }
            heroIcon.setImageResource(R.drawable.ic_check);
            heroCard.setBackground(UiKit.bg(P.hero, this, 12));
            heroIcon.setColorFilter(P.heroInk, android.graphics.PorterDuff.Mode.SRC_IN);
            heroTitle.setTextColor(P.heroInk);
            heroSub.setTextColor(P.heroSubInk);
        } else {
            heroTitle.setText(failed + " 项待处理");
            heroSub.setText("体检 " + (total - failed) + "/" + total + " 通过 · 点此查看清单");
            heroIcon.setImageResource(R.drawable.ic_alert);
            heroCard.setBackground(UiKit.bg(P.heroWarn, this, 12));
            heroIcon.setColorFilter(P.heroWarnInk, android.graphics.PorterDuff.Mode.SRC_IN);
            heroTitle.setTextColor(P.heroWarnInk);
            heroSub.setTextColor(P.heroWarnSubInk);
        }

        // 清单
        checklistBox.removeAllViews();
        if (checks != null) {
            for (int i = 0; i < checks.size(); i++) {
                Diagnostics.Check c = checks.get(i);
                if (i > 0) checklistBox.addView(UiKit.divider(this, P));
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(11), 0, dp(11));
                ImageView dot = UiKit.icon(this, c.ok ? R.drawable.ic_check : R.drawable.ic_x, 21,
                        UiKit.inkOn(c.ok ? UiKit.OK : UiKit.DANGER));
                dot.setBackground(UiKit.bg(c.ok ? UiKit.OK : UiKit.DANGER, this, 999));
                dot.setPadding(dp(4), dp(4), dp(4), dp(4));
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(21), dp(21));
                dlp.setMargins(0, 0, dp(11), 0);
                dot.setLayoutParams(dlp);
                row.addView(dot);
                row.addView(UiKit.text(this, c.title, 14f, UiKit.INK2),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                // v4.0.1：只显示结论（通过 / 未通过），具体原因交给「排查问题向导」——
                // 长错误串塞在清单里既难读，也和绿色通过的排版不一致
                TextView why = UiKit.text(this, c.ok ? "通过" : "未通过", 12f,
                        c.ok ? UiKit.INK3 : UiKit.DANGER);
                why.setGravity(Gravity.END);
                row.addView(why);
                checklistBox.addView(row);
            }
        }
        // 全绿时默认收起清单（点状态卡可展开）；异常时强制展开，不让红字被藏起来。
        // v4.0.2 第三轮：手动点「点击体检」跑完体检后，清单要保持展开——
        // 用户刚点的按钮，结果应该留在眼前，而不是又缩回去。
        checklistCard.setVisibility(allOk && !healthManual ? View.GONE : View.VISIBLE);
        deployBtn.setVisibility(needDeploy ? View.VISIBLE : View.GONE);
        // 「进入排查向导」始终保留：状态正常时用户也可能想主动做一次深度排查。
        troubleshootBtn.setVisibility(View.VISIBLE);
        if (healthBtn != null) {
            healthBtn.setEnabled(true);
            healthBtn.setText("点击体检（完整校验，含 root）");
        }
        if (guideBtn != null) guideBtn.setVisibility(allOk ? View.GONE : View.VISIBLE);
    }

    /**
     * 点状态卡：展开 / 收起校验清单。
     *
     * <p>v4.0.2 第三轮恢复的行为——原先点一下就跑完整体检，
     * 用户反馈「正常情况下一切都正常，不用整天体检」，
     * 所以改成只展开清单，完整体检由清单里的「点击体检」手动触发。
     */
    private void toggleChecklist() {
        if (checklistCard == null) return;
        boolean show = checklistCard.getVisibility() != View.VISIBLE;
        checklistCard.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    /**
     * v4.3：「开始配置」引导——新用户按顺序走完六步。
     *
     * 和「体检清单」的区别：清单是「哪里出问题了」，本向导是「接下来该做什么」。
     * 两者并存：清单给已用起来的用户看诊断结果，向导给第一次装的用户照着做。
     *
     * <p>v4.3.1：体检里加了通知钩子自检（发一条通知等回执，最长约 4 秒），
     * 这个方法原来在 UI 线程同步跑完整体检，点一下会白屏好几秒，改成后台线程。
     */
    private void showSetupGuide() {
        Toast.makeText(this, "正在检查…（约 5-10 秒）", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final java.util.List<Diagnostics.Check> checks;
            try {
                checks = Diagnostics.healthCheck(this);
            } catch (Throwable t) {
                runOnUiThread(() -> Toast.makeText(this,
                        "读取体检结果失败：" + t, Toast.LENGTH_LONG).show());
                return;
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                showSetupGuideDialog(checks);
            });
        }, "pickup-setup-guide").start();
    }

    private void showSetupGuideDialog(java.util.List<Diagnostics.Check> checks) {
        StringBuilder sb = new StringBuilder();
        sb.append("按下面顺序做，每步做完回到这里看是否变成「已通过」。\n")
          .append("全部通过后，收到取件短信就会按你的写入目标自动保存。\n\n");

        int passed = 0;
        for (int i = 0; i < checks.size(); i++) {
            Diagnostics.Check c = checks.get(i);
            if (c.ok) passed++;
            sb.append(c.ok ? "✓ " : "○ ")
              .append("第 ").append(i + 1).append(" 步：").append(c.title)
              .append(c.ok ? "（已通过）" : "")
              .append("\n");
            String hint = setupHint(c.title);
            if (!c.ok && hint != null) {
                sb.append("    → ").append(hint).append("\n");
            }
        }
        sb.append("\n当前进度：").append(passed).append(" / ").append(checks.size()).append(" 通过");

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        TextView tv = UiKit.text(this, sb.toString(), 13f, UiKit.INK2);
        tv.setLineSpacing(dp(4), 1.15f);
        tv.setPadding(dp(4), dp(4), dp(4), dp(4));
        sv.addView(tv);

        UiKit.dialog(this, P, R.drawable.ic_rocket, "开始配置", null, sv, 72,
                UiKit.primary("去排查向导", () -> runTroubleshoot()),
                UiKit.ghost("关闭", null)).show();
    }

    /**
     * 每一步「该怎么做」。
     *
     * <p>按<b>检查项标题</b>取，不按数组下标取：体检项会随适配的 ROM 增删
     * （v4.3.1 就多了一项「通知钩子」），用下标一一对应的话，
     * 中间插一项，后面所有步骤的说明全部错位——说错话比不说更糟。
     */
    private String setupHint(String title) {
        if (title == null) return null;
        switch (title) {
            case "LSPosed 注入":
                return "在 LSPosed 里启用本模块，并勾选作用域「Android 系统」";
            case "root 授权":
                return "给 Magisk / KernelSU 授权 root（本模块需要读写待办库）";
            case "LSPosed 作用域":
                return "LSPosed 作用域里勾选：电话、短信、com.android.providers.telephony";
            case "通知权限":
                return "系统设置 → 应用 → 取件码助手 → 通知，允许通知";
            case "通知钩子":
                return "作用域要勾「系统框架」；装完或改完必须重启手机，这一项才会变绿";
            case "sqlite3 部署":
                return "点首页「一键部署 sqlite3」（若已存在则跳过这步）";
            case "待办库访问":
                return "确认「取件码写入目标」是你想写入的 App";
            default:
                return null;
        }
    }

    // ================================================================
    //  用户规则卡片 / 通知与意图处理 / 反馈
    // ================================================================

    private String userRuleSummary() {
        try {
            boolean on = UserRules.isEnabled(this);
            int total = UserRules.loadAll(this).size();
            int enabled = 0;
            for (UserRules.Rule r : UserRules.loadAll(this)) if (r.enabled) enabled++;
            if (total == 0) return "官方规则没覆盖到的短信？可为自家驿站单独写一条";
            return "共 " + total + " 条，已启用 " + enabled + " 条｜" + (on ? "已开启" : "已关闭");
        } catch (Throwable t) {
            return "为自家驿站 / 学校自提柜写专属提取规则";
        }
    }

    private void refreshUserRuleCard() {
        if (urSubView == null) return;
        try {
            boolean on = UserRules.isEnabled(this);
            int total = UserRules.loadAll(this).size();
            urSubView.setText(userRuleSummary());
            urBadgeView.setText(on ? "已启用" : "未启用");
            urBadgeView.setBackground(UiKit.bg(on ? UiKit.OK_SOFT : P.muteBg, this, 999));
            urBadgeView.setTextColor(on ? UiKit.OK : P.muteInk);
            if (total == 0) urBadgeView.setText("0 条");
        } catch (Throwable ignored) { }
    }

    private void openUserRules() {
        try {
            startActivity(new Intent(this, UserRulesActivity.class));
        } catch (Throwable t) {
            Toast.makeText(this, "打开失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // v4.2.1：长按图标的「添加小部件」快捷方式。桌面若复用了已有的任务，
        // 走的是 onNewIntent 而不是 onCreate —— 两条路都要接住。
        setIntent(intent);
        if (intent != null && WidgetPin.ACTION_ADD_WIDGET.equals(intent.getAction())) {
            try {
                startActivity(new Intent(this, WidgetSettingsActivity.class)
                        .putExtra(WidgetPin.EXTRA_AUTO_PIN, true));
            } catch (Throwable ignored) { }
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!uiReady) return;
        if (pickupListener == null) {
            pickupListener = this::refreshPickupCard;
        }
        PickupRepository.addChangeListener(pickupListener);
    }

    @Override
    protected void onStop() {
        if (uiReady) {
            PickupRepository.removeChangeListener(pickupListener);
        }
        super.onStop();
    }

    /** 4.0：导出/导入走系统文件选择器，结果交给 RecordManager 处理 */
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        recordManager.onActivityResult(requestCode, resultCode, data);
    }

    private final Runnable frameworkChanged = () -> runOnUiThread(() -> {
        lastHealthAt = 0;
        refreshHealth(false);
        checkNotiHookScopeAsync(true);
        maybeGuideMissingScope();
    });

    @Override protected void onPause() {
        FrameworkClient.removeListener(frameworkChanged);
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        FrameworkClient.addListener(frameworkChanged);
        // 首启模式选择 / 简洁模式跳转时没有建界面，此时不能碰任何视图
        if (!uiReady) return;
        long now = System.currentTimeMillis();
        boolean runMaintenance = now - lastResumeMaintenanceAt >= RESUME_MAINTENANCE_INTERVAL;
        if (runMaintenance) lastResumeMaintenanceAt = now;
        // v4.0.2：启动时自动清理过期记录。
        // 用户原话：「如果设置的过期时间是 90 天，那么过了日期应该立马就被清理掉，
        // 不需要我再点击管理并选择『立刻清理已过期的记录』」。
        // 所以保留期必须真的自动生效——用户不点按钮，记录也会按期消失。
        if (runMaintenance) PickupRepository.get(this).autoPurgeAsync(this);
        // v4.0.6：进 App 顺手刷一次桌面组件。
        // 组件原先只在「数据经 Room 写入成功后」刷新；库被别的途径改过、
        // 或某次刷新回调丢了，组件就会停在旧快照上（真机上出现过：库里已删的码
        // 还挂在组件第一行）。这条刷新很便宜，相当于给组件一个自愈机会。
        if (runMaintenance) PickupWidgetProvider.refreshAsync(this);
        maybeGuideMissingScope();
        refreshPickupCard();
        refreshHealth();
        notiSwitchOn = isNotiHookFlagOn();
        if (runMaintenance) syncNotiConfiguration();
        if (notiSw != null) notiSw.setChecked(notiSwitchOn, false);
        renderNotiSwitchUi();
        // v4.0.1：不再在这里自动查 LSPosed 作用域——那一步要走 su，
        // 会触发 Magisk 的「已授予超级用户权限」提示，用户明确表示这提示没有意义。
        // 改为进入「通知提取」页时才查一次（那时这个信息才有价值）。
        if (currentTab == 1) {
            checkNotiHookScopeAsync(false);
        }
        if (runMaintenance) {
            UpdateCenter.maybeCheck(this);
            refreshUserRuleCard();
        }
    }

    /** v2.8.0：疑似漏抓错题本（菜单入口 → 现在挂在「规则 → 工具」） */
    /**
     * 疑似漏抓错题本详情。
     *
     * @param onCleared 清空成功后的回调。外层那一行显示的「当前 N 条」是
     *                  构建时算好的静态文字，清空后必须靠这个回调就地更新——
     *                  外层页面不能 recreate（会把本对话框一起销毁，
     *                  用户点完「确认清空」会莫名其妙回到上一页）。
     */
    private void showMissedSmsDialog(Runnable onCleared) {
        List<MissedSmsStore.Sample> list = MissedSmsStore.getAll(this);
        boolean enabled = MissedSmsStore.isEnabled(this);

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        // v4.0 收口：错题本默认关闭（P0-10「错题本默认关闭」）。
        // 这里给出显式开关，用户想用再打开。
        UiKit.Switch sw = new UiKit.Switch(this, P, enabled);
        sw.setOnToggle(on -> {
            MissedSmsStore.setEnabled(this, on);
            Toast.makeText(this, on
                    ? "已开启：疑似漏抓的短信会被记在本机（30 天后自动过期）"
                    : "已关闭：不再记录任何短信正文片段",
                    Toast.LENGTH_LONG).show();
        });
        LinearLayout swRow = UiKit.row(this, P, R.drawable.ic_notebook, "记录疑似漏抓短信",
                "开启后会把未识别成功的短信片段存到本机；30 天后自动过期", sw);
        wrap.addView(swRow);
        wrap.addView(UiKit.spacer(this, 12));

        if (list.isEmpty()) {
            TextView empty = UiKit.text(this,
                    enabled
                            ? "当前错题本为空。\n系统收到含快递特征词但没能提取出取件码的短信时，会记在这里供一键脱敏上报。"
                            : "错题本未启用，且当前为空。\n打开上面的开关后，系统收到「有快递特征词但没识别出取件码」的短信会记在这里。",
                    12.5f, UiKit.INK3);
            empty.setLineSpacing(dp(3), 1.15f);
            wrap.addView(empty);
            UiKit.dialog(this, P, R.drawable.ic_notebook, "疑似漏抓错题本", null, wrap, 0,
                    UiKit.primary("知道了", null),
                    UiKit.ghost("手动上报", this::openGithubIssueManual));
            return;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("本地共捕获 ").append(list.size()).append(" 条疑似漏抓短信：\n\n");
        for (int i = 0; i < list.size(); i++) {
            sb.append(i + 1).append(". ").append(MissedSmsStore.sanitize(list.get(i).body)).append("\n\n");
        }
        TextView body = UiKit.text(this, sb.toString().trim(), 12.5f, UiKit.INK2);
        body.setLineSpacing(dp(3), 1.15f);
        // v4.1.0：样本放进单独的滚动容器，开关那一行留在滚动区外面。
        // 否则滚动条会从开关旁边开始，看着像「开关也能滚」。
        LinearLayout bodyWrap = new LinearLayout(this);
        bodyWrap.setOrientation(LinearLayout.VERTICAL);
        bodyWrap.addView(body);

        // 先声明再赋值：清空后要能关掉这一层，而 lambda 里需要引用它自己。
        final android.app.Dialog[] outer = new android.app.Dialog[1];
        // v4.1.0：正文限高。20 条样本时内容比屏幕还高，按钮会被顶出去——
        // 表现就是「手动上报 / 清空」凭空消失。给个 45% 的高度让它自己滚。
        outer[0] = UiKit.dialog(this, P, R.drawable.ic_notebook, "疑似漏抓错题本（" + list.size() + " 条）",
                null, wrap, bodyWrap, 45,
                UiKit.primary("复制上报文本", () -> {
                    String report = MissedSmsStore.formatReport(list);
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("missed_sms_report", report));
                        Toast.makeText(this, "已复制脱敏上报文本 ✓", Toast.LENGTH_LONG).show();
                    } catch (Throwable t) {
                        Toast.makeText(this, "复制失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                }),
                UiKit.ghost("手动上报", this::openGithubIssueManual),
                UiKit.ghost("清空", () -> UiKit.dialog(this, P, R.drawable.ic_ban, "清空错题本",
                        "将删除本机保存的全部 " + list.size() + " 条疑似漏抓样本。\n\n"
                                + "如果还没上报，建议先「复制上报文本」。", null,
                        UiKit.primary("确认清空", () -> {
                            MissedSmsStore.clear(this);
                            Toast.makeText(this, "错题本已清空 ✓", Toast.LENGTH_SHORT).show();
                            // 顺序不能反：先刷新外层那行的条数，再关掉详情页。
                            // 反过来的话用户先看到「当前 0 条」的旧数字，才看到它变，
                            // 正是这个 bug 最初的样子。
                            if (onCleared != null) onCleared.run();
                            if (outer[0] != null) outer[0].dismiss();
                        }),
                        UiKit.ghost("取消", null))));
    }

    private void openGithubIssueManual() {
        try {
            String title = "【短信样本上报】未识别或误识别取件码";
            String tpl = "### 1. 收到怎样的短信（请自行将姓名、手机号等隐私脱敏）\n"
                    + "【示例驿站】您的包裹已到站，取件码为...\n\n"
                    + "### 2. 实际得到了怎样的反馈？\n"
                    + "- [ ] 毫无反应（未写入待办）\n"
                    + "- [ ] 错误提取（如将小时、单号误认为取件码）\n"
                    + "- [ ] 地点或来源识别错误\n\n"
                    + "具体情况说明：\n\n"
                    + "### 3. 运行环境\n"
                    + "- 模块版本：" + appVersionLabel() + "\n"
                    + "- 规则版本：v" + PickupExtractor.getActiveRulesVersion() + "\n"
                    + "- 当前系统：Android " + android.os.Build.VERSION.RELEASE
                    + " (" + android.os.Build.MANUFACTURER + ")\n";
            openUrl(ISSUES_URL + "/new?title=" + Uri.encode(title) + "&body=" + Uri.encode(tpl));
        } catch (Throwable t) {
            openUrl(ISSUES_URL);
        }
    }

    private void copyQqGroup() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("qq_group", "901543676"));
            Toast.makeText(this, "群号已复制：901543676\n进群请备注「取件码助手」", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "复制失败，群号：901543676", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 反馈渠道选择（排查向导失败时的出口）。
     *
     * <p>v4.0.3 第二轮：去掉了 GitHub Issues——设置页那个独立入口已经删掉，
     * 这里再留一个入口就等于「删了又没删」。现在留 QQ 群、公众号和酷安三个。
     */
    private void showFeedbackChannels() {
        UiKit.chooser(this, P, R.drawable.ic_chat, "联系作者",
                new CharSequence[]{
                        "QQ 群：901543676（复制群号）",
                        "公众号：欧锴的宝藏屋（复制名称）",
                        "酷安（开发者主页）"
                }, -1, which -> {
                    if (which == 0) copyQqGroup();
                    else if (which == 1) copyWechatOfficial();
                    else openUrl(COOLAPK_URL);
                });
    }

    private void exportDiag() {
        Toast.makeText(this, "正在生成诊断报告…（含日志提取，约 5-10 秒）", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                String report = Diagnostics.collectReport(this);
                String where = Diagnostics.exportAndShare(this, report);
                runOnUiThread(() -> Toast.makeText(this,
                        "报告已生成：" + where + "（已自动脱敏）\n"
                                + "反馈渠道：QQ 群 901543676（备注「取件码助手」）/ 公众号「欧锴的宝藏屋」/ 酷安开发者主页",
                        Toast.LENGTH_LONG).show());
            } catch (Throwable t) {
                runOnUiThread(() -> Toast.makeText(this,
                        "报告生成失败：" + t.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    /**
     * 滚动区底部留白：底栏覆盖内容区底部，必须留出足够空间，
     * 否则最后一张卡会被底栏压住（1.0x 时 148dp 就够）。
     *
     * <p>系统字体放大后（老人常用 1.3x / 1.5x），底栏高度与文字行数都会变长，
     * 这里按 fontScale 额外补一点，避免内容被遮。
     */
    private int bottomSafePadding(int baseDp) {
        float fs = getResources().getConfiguration().fontScale;
        int base = dp(baseDp);
        // 简洁模式没有底栏（baseDp 很小），不需要额外留白
        if (fs <= 1.05f || baseDp < 60) return base;
        int extra = (int) (base * Math.min(0.45f, (fs - 1f) * 0.8f));
        return base + extra;
    }

    /** 取件码通知开关的副标题：一行说清当前状态，与其他开关行等高 */
    private String pickupNotifySub() {
        return Notifier.isEnabled(this) ? "通知栏显示识别到的取件码" : "通知栏不显示识别到的取件码";
    }

    /** 开关切换后就地更新副标题（不重建整页，避免闪一下） */
    private void refreshPickupNotifyRow() {
        if (pickupNotifyRow == null) return;
        try {
            LinearLayout col = (LinearLayout) pickupNotifyRow.getChildAt(1);
            if (col != null && col.getChildCount() >= 2) {
                TextView sub = (TextView) col.getChildAt(1);
                if (sub != null) sub.setText(pickupNotifySub());
            }
        } catch (Throwable ignored) { }
    }

    /**
     * 「清理与卸载」主弹窗（v4.0.3）。
     *
     * <p>把两件相关但不同的事放在同一个入口下：
     * <ul>
     *   <li><b>清理旧版本残留</b>——升级上来的用户，旧目录里还留着 1.5MB 的二进制；</li>
     *   <li><b>卸载前说明</b>——卸载后到底会留下什么，要不要在卸载前手动清一次。</li>
     * </ul>
     *
     * <p>为什么不拆成两行：这两件事都属于「低频、点一次就完」的操作，
     * 拆开会让设置页多一个看起来很有内容的入口，反而诱导用户去点。
     * 现在只占一行，点开才展开说明。
     */
    private void showCleanupDialog() {
        UiKit.dialog(this, P, R.drawable.ic_refresh, "清理与卸载",
                "旧版本把 sqlite3 与依赖库放在系统临时目录"
                        + "（/data/local/tmp/pickup_sqlite），卸载 App 时系统不会清理，"
                        + "会一直占着约 1.5MB。\n\n"
                        + "新版本已经改到应用私有目录，卸载时会随应用数据一起删除。"
                        + "\n\n下面两个操作都只影响这个旧目录，不动你的取件记录。",
                null, 0,
                UiKit.primary("清理旧版本残留", this::runCleanupLegacy),
                UiKit.ghost("卸载前说明", this::showUninstallInfo));
    }

    /** 执行旧版本残留清理（只删二进制，保留配置——还在用的用户需要它们） */
    private void runCleanupLegacy() {
        Toast.makeText(this, "正在清理…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final String msg = Repair.cleanupLegacy(this);
            runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show());
        }).start();
    }

    /**
     * 卸载后残留说明（v4.0.3）。
     *
     * <p>要回答三个问题：系统会自动删什么、还会留下什么、为什么不能一起删。
     * 用户明确要求「所有的情况都表达清楚」——所以把三个文件连路径一起列出来，
     * 而不是只说「会留几 KB」。
     */
    private void showUninstallInfo() {
        UiKit.dialog(this, P, R.drawable.ic_refresh, "卸载会留下什么",
                "卸载 App 时，系统会自动删除：\n"
                        + "· 应用私有目录里的全部内容——sqlite3、依赖库、"
                        + "本地取件记录、所有设置\n"
                        + "· 桌面上的小组件\n\n"
                        + "卸载后仍会留下（约 5KB，3 个文本文件，都在 "
                        + RuntimePaths.SYNC_DIR + "）：\n"
                        + "· app_state.json　　规则与通知白名单\n"
                        + "· enable_noti_hook　通知通道开关\n"
                        + "· user_rules.json　　用户规则\n"
                        + "· 若导出过诊断，还可能有 hook_trace.log / pickup_hook_trace.log（一并清理）\n\n"
                        + "为什么不能一起删：抓取时是系统进程去读这些配置，"
                        + "而它进不去应用私有目录，只能放在这个公共位置。\n\n"
                        + "想彻底不留，就在卸载之前点下面的按钮。"
                        + "清掉之后通知抓取会先失效——做一次体检、或标记一次已取，"
                        + "配置就会自动重建。",
                null, 0,
                UiKit.primary("彻底清理（含配置）", () -> {
                    Toast.makeText(this, "正在清理…", Toast.LENGTH_SHORT).show();
                    new Thread(() -> {
                        final String msg = Repair.purgeSyncDir(this);
                        runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show());
                    }).start();
                }),
                UiKit.ghost("关闭", null));
    }

    /** 夸克网盘分享页（国内用户的更新下载渠道；由作者提供链接，填入此处即可） */
    private static final String QUARK_URL = "https://pan.quark.cn/s/0f6549448079";

    private void openQuarkDownload() {
        String url = QUARK_URL == null ? "" : QUARK_URL.trim();
        if (url.isEmpty()) {
            Toast.makeText(this, "夸克网盘链接暂未配置", Toast.LENGTH_SHORT).show();
            return;
        }
        openUrl(url);
    }

    private void copyQuarkLink() {
        String url = QUARK_URL == null ? "" : QUARK_URL.trim();
        if (url.isEmpty()) {
            Toast.makeText(this, "夸克网盘链接暂未配置", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("quark_share", url));
            Toast.makeText(this, "链接已复制：" + url, Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "复制失败：" + url, Toast.LENGTH_LONG).show();
        }
    }

    private void copyWechatOfficial() {
        final String name = "欧锴的宝藏屋";
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("wechat_official", name));
            Toast.makeText(this, "已复制公众号：" + name + "\n微信搜索即可关注", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "复制失败，公众号：" + name, Toast.LENGTH_SHORT).show();
        }
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable t) {
            Toast.makeText(this, "未找到可用的浏览器", Toast.LENGTH_SHORT).show();
        }
    }

    // ================================================================
    //  排查向导（决策树原样保留）
    // ================================================================

    private void runTroubleshoot() {
        Toast.makeText(this, "正在排查…（约 5-10 秒）", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            List<Diagnostics.Check> checks;
            try {
                checks = Diagnostics.healthCheck(this);
            } catch (Throwable t) {
                showTroubleshootDialog("排查异常：" + t.getMessage(), null, null);
                return;
            }
            Diagnostics.Check inject = findCheck(checks, "LSPosed 服务");
            Diagnostics.Check root = findCheck(checks, "root 授权");
            Diagnostics.Check scope = findCheck(checks, "LSPosed 作用域");
            Diagnostics.Check notif = findCheck(checks, "通知权限");
            Diagnostics.Check sqlite = findCheck(checks, "sqlite3 部署");
            Diagnostics.Check notes = findCheck(checks, "待办库访问");

            if (inject == null || !inject.ok) {
                String backendHint = NotesBackend.BACKEND_XIAOMI.equals(NotesBackend.detect(this))
                        ? "（小米侧含 com.miui.notes；写入目标 App 无需勾选）"
                        : NotesBackend.BACKEND_HONOR_TODO.equals(NotesBackend.detect(this))
                        ? "（荣耀侧短信 App 是 com.hihonor.mms；写入目标 App 无需勾选）"
                        : "（勾 3 项即可；写入目标 App 无需勾选）";
                showTroubleshootDialog(
                        "【第 1 步：让模块生效】\n\n"
                        + "1. 打开 LSPosed 管理器 → 模块 → 取件码助手\n"
                        + "2. 打开「启用模块」开关\n"
                        + "3. 勾选作用域：必须包含「Android 系统」，再加 电话、短信" + backendHint + "\n"
                        + "4. 重启手机（必须）\n"
                        + "5. 重启后打开本 App，再点一次「排查问题向导」", null, null);
                return;
            }
            if (root == null || !root.ok) {
                showTroubleshootDialog(
                        "【第 2 步：把 root 授权给本模块】\n\n"
                        + "注入已成功 ✓，但 root 授权还没通过（体检红色叉的原因）。\n\n"
                        + "1. 打开 Magisk → 超级用户 → 找到「取件码助手」→ 打开开关\n"
                        + "   （列表里没有的话：点一次本页任意按钮触发授权弹窗，弹窗选【允许】并勾选\"不再询问\"）\n"
                        + "2. 授权后关掉本弹窗，页面会自动重新核查 → 再点「排查问题」继续",
                        "打开 Magisk", "com.topjohnwu.magisk");
                return;
            }
            if (scope != null && !scope.ok) {
                showTroubleshootDialog(
                        "【第 3 步：补齐作用域】\n\n" + nz(scope.detail)
                        + "\n\n特别提醒：框架那一项叫「系统框架（system）」，"
                        + "在列表置顶、带「推荐应用」标记；旧版 LSPosed 显示为「Android 系统（android）」，"
                        + "两者指同一个进程，勾一个即可。\n补勾后务必【重启手机】",
                        null, null);
                return;
            }
            if (notif != null && !notif.ok) {
                showTroubleshootDialog("【第 4 步：打开通知权限】\n\n" + nz(notif.detail)
                        + "\n\n（不处理不影响写待办，但收不到取件码弹窗）", null, null);
                return;
            }
            if (sqlite != null && !sqlite.ok
                    && sqlite.detail != null && sqlite.detail.contains("一键部署")) {
                runOnUiThread(() -> Toast.makeText(this,
                        "检测到 sqlite3 未部署 → 自动安装中（如弹出授权请允许）…", Toast.LENGTH_SHORT).show());
                new Thread(() -> {
                    String res;
                    try {
                        res = Repair.deploySqlite3(this);
                    } catch (Throwable t) {
                        res = "部署异常：" + t.getMessage();
                    }
                    final String r2 = res;
                    runOnUiThread(() -> {
                        Toast.makeText(this, r2, Toast.LENGTH_LONG).show();
                        refreshHealth();
                    });
                }).start();
                return;
            }
            if (notes != null && !notes.ok) {
                String target = NotesBackend.targetAppName(this);
                showTroubleshootDialog("【第 5 步：待办库访问异常（" + target + "）】\n\n" + nz(notes.detail)
                        + "\n\n先点「规则 → 一键链路测试」触发一次自动修复；仍失败 → "
                        + "导出诊断报告 + 加 QQ 群 901543676 或公众号「欧锴的宝藏屋」反馈给作者", null, null);
                return;
            }
            runOnUiThread(() -> UiKit.dialog(this, P, R.drawable.ic_check, "排查完成",
                    "一切 OK！六项检查全部通过。\n\n"
                            + "当前规则集：v" + PickupExtractor.getActiveRulesVersion() + "\n\n"
                            + "如果还是收不到取件码：\n"
                            + "1. 点「规则 → 一键链路测试」验证写入链路\n"
                            + "2. 到「规则 → 疑似漏抓错题本」一键上报未识别短信\n"
                            + "3. 仍异常 → 导出诊断报告 + QQ 群 901543676（备注「取件码助手」）或公众号「欧锴的宝藏屋」", null,
                    UiKit.primary("导出诊断报告", this::exportDiag),
                    UiKit.ghost("反馈给作者", this::showFeedbackChannels),
                    UiKit.ghost("知道了", null)));
        }).start();
    }

    private void showTroubleshootDialog(String msg, String actionLabel, String actionPkg) {
        runOnUiThread(() -> {
            UiKit.Action act = (actionPkg != null && actionLabel != null)
                    ? UiKit.ghost(actionLabel, () -> {
                        try {
                            Intent li = getPackageManager().getLaunchIntentForPackage(actionPkg);
                            if (li != null) startActivity(li);
                            else openUrl(REPO_URL);
                        } catch (Throwable t) {
                            openUrl(REPO_URL);
                        }
                    })
                    : UiKit.ghost("反馈给作者", this::showFeedbackChannels);
            UiKit.dialog(this, P, R.drawable.ic_search, "排查结果", msg, null,
                    UiKit.primary("导出诊断报告", this::exportDiag),
                    act,
                    UiKit.ghost("知道了", null));
        });
    }

    private Diagnostics.Check findCheck(List<Diagnostics.Check> checks, String titlePrefix) {
        for (Diagnostics.Check c : checks) {
            if (c.title != null && c.title.startsWith(titlePrefix)) return c;
        }
        return null;
    }

    // ================================================================
    //  链路测试入口（体检预检 + 分级提示）
    // ================================================================

    private void precheckThenOpenChainTest() {
        new Thread(() -> {
            final List<String> blocking = new ArrayList<>();
            final List<String> warning = new ArrayList<>();
            try {
                // v4.0.1：预检用【轻量体检】——不调 su，因此不会触发
                // Magisk 的「已授予超级用户权限」提示。
                // 需要 root 的检查留到链路测试第 3 步（真正写入时）再做，
                // 那时候用户本来就知道这一步要写系统待办库。
                for (Diagnostics.Check c : Diagnostics.lightHealthCheck(this)) {
                    if (!c.ok) {
                        warning.add("· " + c.title + "：" + c.detail);
                    }
                }
            } catch (Throwable t) {
                blocking.add("体检执行异常：" + t.getMessage());
            }
            runOnUiThread(() -> showPrecheckResult(blocking, warning));
        }).start();
    }

    private void showPrecheckResult(List<String> blocking, List<String> warning) {
        if (blocking.isEmpty() && warning.isEmpty()) {
            openChainTest();
            return;
        }
        StringBuilder sb = new StringBuilder();
        if (!blocking.isEmpty()) {
            sb.append("以下问题可能影响写入环节：\n\n");
            for (String x : blocking) sb.append(x).append("\n");
        }
        if (!warning.isEmpty()) {
            sb.append("\n").append(blocking.isEmpty() ? "以下提示不影响测试：\n\n"
                    : "其他提示（不影响测试）：\n\n");
            for (String x : warning) sb.append(x).append("\n");
        }
        sb.append("\n\n仍想先试试完整流程？点「继续测试」。");
        if (!blocking.isEmpty()) sb.append("\n若确认是环境问题，点「去排查」按向导逐项处理。");

        UiKit.dialog(this, P,
                blocking.isEmpty() ? R.drawable.ic_flask : R.drawable.ic_alert,
                blocking.isEmpty() ? "可以测试" : "体检未全通过",
                sb.toString().trim(), null,
                UiKit.primary("继续测试", this::openChainTest),
                blocking.isEmpty() ? UiKit.ghost("取消", null) : UiKit.ghost("去排查", this::runTroubleshoot),
                UiKit.ghost("知道了", null));
    }

    private boolean isBlockingCheck(String title) {
        if (title == null) return false;
        return title.contains("root") || title.contains("Root")
                || title.contains("sqlite3") || title.contains("笔记库");
    }

    private void openChainTest() {
        try {
            startActivity(new Intent(this, ChainTestActivity.class));
        } catch (Throwable t) {
            Toast.makeText(this, "打开失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // ================================================================
    //  小工具
    // ================================================================

    /** 次要按钮（就地编辑区的保存 / 重置 / 取消） */
    private TextView smallButton(String label, String kind) {
        return smallButton(label, kind, 0);
    }

    /** v4.0.1：带矢量图标的小按钮（图标与文字同色） */
    private TextView smallButton(String label, String kind, int iconRes) {
        TextView b = UiKit.text(this, label, 13.5f, 0xFFFFFFFF);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(8), dp(10), dp(8), dp(10));
        b.setMinHeight(dp(48));
        if ("primary".equals(kind)) {
            b.setTextColor(P.onAccent);
            b.setBackground(UiKit.bg(P.accent, this, 8));
        } else if ("warn".equals(kind)) {
            b.setTextColor(UiKit.inkOn(UiKit.WARN));
            b.setBackground(UiKit.bg(UiKit.WARN, this, 8));
        } else if ("ghostLine".equals(kind)) {
            b.setTextColor(P.accentInk);
            b.setBackground(UiKit.bg(0x00000000, this, 8, P.accent, 1.4f));
        } else {
            b.setTextColor(UiKit.INK2);
            b.setBackground(UiKit.bg(P.cardSoft, this, 8, P.line, 1f));
        }
        if (iconRes != 0) {
            android.graphics.drawable.Drawable d = getDrawable(iconRes);
            if (d != null) {
                d = d.mutate();
                d.setTint(b.getCurrentTextColor());
                d.setBounds(0, 0, dp(16), dp(16));
                b.setCompoundDrawables(d, null, null, null);
                b.setCompoundDrawablePadding(dp(6));
            }
        }
        return b;
    }

    /**
     * 版本显示：V + 点分版本号，例如 V4.0.0。
     *
     * <p>v4.0.1 起统一走 {@link AppVersion}，全项目只有一处取版本号的地方。
     * 此前这里显示的是「V400」（versionCode），而用户心里想的是「4.0.0」——
     * 两套数字并行的代价是：界面上的版本号和更新说明、热更兼容性都对不上。
     * versionCode 仍然保留，但只用于 Android 升级判定，不再参与展示。
     */
    private String appVersionLabel() {
        return AppVersion.label(this);
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }
}
