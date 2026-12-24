# Anki5Widget（Anki 桌面极简背词小组件）

一款专为 Android 平板与手机打造的 **桌面极简背词小组件**。  
内置开源 **FSRS-5（DSR 模型）间隔重复记忆引擎** 与 **8,000 词 CET-6 进阶实用词库**，同时保留可选的外部 **AnkiDroid** 同步模式。纯本地 SQLite 持久化、零广告、零常驻后台服务。

---

## 核心特性

- **原生 FSRS-5（DSR 模型）记忆算法**
  - 为每个词独立维护 **难度 $D$、稳定性 $S$、可提取性 $R(t, S)$**，按 90% 目标记忆留存率自动推算下次复习日期。
  - **每日 50 词上限**（支持 `5–200` 自定义）：到期复习词自动计入当日名额并按遗忘风险 $R$ 从低到高排序。
  - **70% 复习上限 + 30% 新词保底 + 间隔错峰打散（Fuzz）**：即使遇到复习高峰，每天也至少保留 30% 新词名额，避免满屏全是旧词堆压。
  - **当日任务已完成状态**：刷满当日配额后明确展示「✓ 当日任务已完成」与今日统计（新学 / 复习 / 掌握率 / 明日待复习），仅保留低调的手动「+ 加练一组」入口。
- **内置 8,000 词实用进阶库 + 易错本专项闪卡**
  - 预置 50 个带原创日常例句与译文的核心进阶词，另内置按现代英美口语/书面词频精选的 7,950 个六级进阶实用词（已剔除中高考、四级、牛津基础 3000 词及冷门专有名词）。
  - App 内置 **「易错本专项闪卡复习」**（自动归集出错词与高难度词，独立大卡片刷题，**不占每日 50 词名额**）以及 **8,000 词中英文速查**。
- **桌面减法毛玻璃小组件**
  - 支持自由切换每次展示 **3 / 4 / 5 / 6 / 8 词**、**4 套主题风格**（半透明玻璃 / 深色磨砂 / 纯黑极简 / 浅色简约）与 **3 档字号**。
  - 点击单词手风琴通栏展开释义与完整例句（未展开行无边框降噪，仅展开行亮起细蓝边框与渐隐光丝分割线）。
  - 右侧配备宽间距防误触矢量图标按钮：**`×`（不认识，今日回炉）** / **`?`（模糊，短期优先复习）** / **`✓`（认识，按 FSRS-5 拉长间隔）**，并支持按需浮现的 **误触一键 `↩ 撤回`**。
  - 展开卡片右上角带 **1.5× 独立小喇叭按钮**，点击可反复重播发音而不收起释义。
- **48kHz 居中双声道棚录发音（消除多扬声器唤醒重音）**
  - 按优先级自动获取 **160kbps / 44.1kHz 真人棚录标准音**（支持美音 US / 英音 UK 切换，本地私有缓存 `pronunciation_hq/`，断网自动回退系统离线 TTS）。
  - 播放前经 `MediaCodec` 解码为硬件原生 `48kHz` 居中双声道 PCM 并附加 `160ms` 静音预热段，解决平板四扬声器唤醒瞬间的声道延迟重音问题。

---

## 快速安装

1. 前往本仓库右侧 **[Releases](https://github.com/18844127831/Anki5Widget/releases)** 下载最新版 `Anki5Widget-v*.apk` 并在 Android 设备安装。
2. 打开 **Anki 桌面背词**，点击右上角 **「添加到桌面」**（或在桌面双指捏合 → 窗口小工具 → 添加 **Anki5 每日5词**）。
3. 首次打开即自动加载 8,000 词内置库，直接开始每天 50 词记忆；点小组件右上角设置图标可调整每日词量、每屏展示数、发音口音、主题与字号。

---

## 如何自定义词库与导入

`Anki5Widget` 支持 **4 种自定义与导入方式**，所有导入内容都会**自动不区分大小写去重**，并默认过滤初高中/四级基础词（支持手动关闭过滤）。

### 方式一：导入本地 JSON 文件（最推荐，字段最完整）

在 App 首页点击 **「导入 CSV / JSON」**，选择 UTF-8 编码的 `.json` 文件即可。

支持 **JSON 数组** 或带 `words` / `items` 外层键的对象格式：

```json
[
  {
    "word": "underscore",
    "phonetic": "/ˌʌndəˈskɔː(r)/",
    "pos": "v.",
    "meaning": "强调，凸显",
    "exampleEn": "This delay underscores the need for earlier testing.",
    "exampleZh": "这次延期凸显了提前测试的必要性。"
  },
  {
    "word": "weather",
    "phonetic": "/ˈweðə(r)/",
    "pos": "v.",
    "meaning": "（熟词僻义）平安度过，经受住",
    "exampleEn": "The team managed to weather the sudden budget cut.",
    "exampleZh": "团队成功度过了突如其来的预算削减。",
    "allowSecondaryMeaning": true
  }
]
```

**字段说明：**

| 字段名 | 是否必填 | 说明 |
| --- | --- | --- |
| `word` | **必填** | 英文单词或短语（自动按小写去重） |
| `meaning`（或 `translation`） | **必填** | 简明中文释义 |
| `phonetic` | 可选 | IPA 音标，如 `/ˈnjuːɑːns/` |
| `pos` | 可选 | 词性，如 `n.`、`v.`、`adj.`、`adv.` |
| `exampleEn`（或 `example`） | 可选 | 原创英文日常例句 |
| `exampleZh`（或 `exampleTranslation`） | 可选 | 例句中文译文 |
| `allowSecondaryMeaning` | 可选 | 设为 `true`（或在 `meaning` 中包含「熟词僻义」）时，可跳过基础词黑名单过滤 |

---

### 方式二：导入本地 CSV / TSV 表格文件

使用 Excel / WPS / 表格软件整理好词单后，导出为 **UTF-8 编码的 `.csv` 或 `.tsv` 文件**，在 App 首页点击 **「导入 CSV / JSON」** 选择文件即可。

支持首行表头（自动跳过 `word,...`），并按列数智能识别以下 **5 种列结构**：

- **6 列（最完整）**：`word,phonetic,pos,meaning,exampleEn,exampleZh`
- **5 列（无音标）**：`word,pos,meaning,exampleEn,exampleZh`
- **4 列（无音标/译文）**：`word,pos,meaning,exampleEn`
- **3 列（带音标或词性）**：`word,/phonetic/,meaning` 或 `word,pos,meaning`
- **2 列（最简格式）**：`word,meaning`

**标准 6 列 CSV 示例**（含逗号的句子用英文双引号包裹）：

```csv
word,phonetic,pos,meaning,exampleEn,exampleZh
underscore,/ˌʌndəˈskɔː(r)/,v.,强调，凸显,"This report underscores the value of daily review.",这份报告凸显了每日复习的价值。
pragmatic,/præɡˈmætɪk/,adj.,务实的，讲求实效的,"We chose a pragmatic approach to ship on time.",为了按时交付，我们选了一个务实的做法。
```

---

### 方式三：App 内「+ 批量粘贴加词」（平时随手记生词最快）

在 App 首页点击 **「+ 批量粘贴加词」**，直接粘贴多行单词（也支持直接粘贴上面的 JSON 或 CSV 文本），每行一个词即可。

支持以下任意日常手写分隔格式：

```text
underscore | /ˌʌndəˈskɔː(r)/ | v. | 强调，凸显 | This underscores the risk. | 这凸显了风险。
serendipity | 意外发现珍奇事物的运气
bottleneck - 瓶颈，卡壳的环节
caveat：前提提醒，附带限制
rapport 融洽默契的关系
```

> 弹窗底部提供 **「自动过滤初中/高中/四级高频基础词」** 勾选框；如果你特意想加一个常见基础词，取消勾选即可放行。

---

### 方式四：接入外部 AnkiDroid `.apkg` 成熟词库

如果你已经有四六级、考研、雅思、托福、GRE 等现成 `.apkg` 牌组包：

1. 在设备安装并初始化 **[AnkiDroid](https://github.com/ankidroid/Anki-Android)**，直接点击 `.apkg` 文件导入 AnkiDroid（建议在 AnkiDroid 牌组选项中将「每日新卡上限」改为 `50` 并开启 **FSRS**）。
2. 打开本 App，在 **「词库模式与过滤规则」** 中切换到 **「外部 AnkiDroid 牌组」** 并点击授权。
3. 勾选目标牌组，桌面小组件即会实时同步该牌组，并把你的反馈通过官方 `FlashCardsContract` 回写到 AnkiDroid。

---

### 进阶：替换内置 8,000 词库并自行编译

如果你想在源码层面彻底替换默认内置词库，只需编辑或替换：

```text
app/src/main/assets/vocab_8000.tsv
```

文件采用 **UTF-8 无表头 4 列制表符（Tab）分隔** 格式：

```text
单词<TAB>/音标/<TAB>词性<TAB>简明释义
```

若要修改前 50 个带例句的核心种子词，可编辑 `app/src/main/java/io/github/anki5widget/data/StarterVocabulary.kt`。

---

## 本地编译与云端构建

### 本地编译（需要 JDK 17+ 与 Android SDK API 35）

```bash
./gradlew testDebugUnitTest assembleRelease
```

编译产物位于 `app/build/outputs/apk/release/app-release.apk`。

### 启用 GitHub Actions 云端自动编译

仓库内已预置完整 CI 配置文件 [docs/github-actions-build.yml](docs/github-actions-build.yml)。在 GitHub 网页中将其复制到 `.github/workflows/build.yml`，后续每次 `push` 到 `main` 分支都会自动运行单元测试并生成可下载的 Debug / Release APK。

---

## 开源致谢与许可

- 间隔重复算法基于开源 **FSRS-5**（MIT License）默认权重与 DSR 模型实现。
- 内置 8,000 词筛选词频与基础释义元数据参考开源项目 **ECDICT**（MIT License），并针对六级进阶实用场景进行了二次去重与过滤。
- 本项目基于 **[MIT License](LICENSE)** 开源，欢迎自由自用与二次修改。
