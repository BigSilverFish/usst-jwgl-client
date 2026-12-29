# 掌上理工 — USST 教务与课程门户 Android 客户端 (`usst-jwgl-client`)

<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="96" height="96" alt="Logo" />
</p>

<p align="center">
  基于 Material Design 3 开发的上海理工大学教务、选课规划、课程学习与课堂直录播 Android 原生客户端。
</p>

<p align="center">
  <a href="https://github.com/BigSilverFish/usst-jwgl-client/releases/tag/v1.4.5">
    <img src="https://img.shields.io/badge/Release-v1.4.5-blue.svg" alt="Release v1.4.5" />
  </a>
  <a href="https://developer.android.com">
    <img src="https://img.shields.io/badge/Android-7.0%2B%20(API%2024%2B)-green.svg" alt="Android 7.0+" />
  </a>
  <a href="https://kotlinlang.org">
    <img src="https://img.shields.io/badge/Kotlin-2.0%2B-purple.svg" alt="Kotlin" />
  </a>
  <a href="https://developer.android.com/ndk">
    <img src="https://img.shields.io/badge/Arch-arm64--v8a-orange.svg" alt="arm64-v8a" />
  </a>
  <a href="https://github.com/BigSilverFish/usst-jwgl-client/blob/main/LICENSE">
    <img src="https://img.shields.io/badge/License-GPL%20v3-blue.svg" alt="License" />
  </a>
</p>

---

## 📖 项目简介

**掌上理工（`usst-jwgl-client`）** 是一个面向上海理工大学师生的第三方 Android 原生客户端，采用 `:app` + `:live-media` 双模块架构，基于 Kotlin 与 Material Design 3 构建，并配备透明圆角 / Android 8.0+ 自适应图标及低版本系统状态栏适配。应用直接对接学校教务系统、统一身份认证（CAS）SSO、一网畅学（TronClass）、超星学习通、课程直录播平台及校内 AI 平台（`ai.usst.edu.cn`），覆盖课表管理、选课沙盘规划、课程门户学习、原生录播与字幕讲义、AI 学习助教、成绩学分查询、空教室检索与多形态桌面微件等高频校园场景。

所有网络请求与数据存储均在用户本地设备完成，应用本身不设外部中转服务器；AI 与语音识别能力由用户自行授权校内平台或自定义接口直连调用。

---

## 🖼️ 界面预览

> 以下教务与课程门户截图均来自内置**免登录演示模式**（纯内存模拟数据），课程直录播为合流播放实机画面。

<p align="center">
  <img src="docs/images/live_player_landscape_blurred.webp" width="84%" alt="课程直录播教室全景与悬浮字幕" />
</p>

<p align="center">
  <img src="docs/images/phone_timetable.webp" width="26%" alt="手机端智能周课表" />
  &nbsp;&nbsp;
  <img src="docs/images/phone_tronclass.webp" width="26%" alt="手机端双平台课程门户" />
  &nbsp;&nbsp;
  <img src="docs/images/phone_ranking.webp" width="26%" alt="手机端学业排名与趋势" />
</p>

<p align="center">
  <a href="docs/SHOWCASE.md"><strong>👉 查看完整实机展示（手机深色 · 平板横屏双栏 · 课程直录播与字幕）</strong></a>
</p>

---

## ✨ 核心功能

### 1. 课程门户（一网畅学 + 超星学习通）
- **双平台聚合与切换**：支持同时接入一网畅学（TronClass）与超星学习通，顶栏 Hero 卡片聚焦展示下一节课与签到状态；支持在「纯畅课 / 双平台」模式间一键切换，配备统一的双平台徽标及焕新的课程/待办/公告卡片，并支持孤立课程手动绑定、解绑与学期归类。
- **原生课程详情与作业测验**：
  - 集中展示待办作业、课程公告、章节课件、测验考试、课堂讨论（`forum`）与班级成员列表。
  - 原生作业页支持一键复制题干、拍照上传或选择本地附件提交、撤回重交及草稿状态识别；超星客观题支持原生答题、学习通网盘附件上传与成绩评语解析。
  - 支持将作业/题目一键送入 **AI 作业助教**，结合题干、附图及附件内容进行启发式讲解。
  - 内置原生 PDF 阅读器与课件自定义存储（系统下载目录 / 应用私有目录 / 自定义 SAF 目录及按课程归档）。
- **课堂签到状态与提醒**：
  - 覆盖畅课（扫码、数字口令、本机 GPS 雷达定位、自主签到）与超星（二维码、手势、拍照、位置签到）等常用签到方式，基于 Google ML Kit + CameraX 实现离线扫码与动态码解析。
  - 顶栏签到卡片支持「未签到 / 已提交待核实 / 官方已确认」三态展示与状态复核，设置页内置脱敏「签到诊断日志」方便排查异常。
  - 提供免无障碍权限的签到提醒弹窗与通知直达，并支持作业 DDL 二级提醒（`WorkManager` + `AlarmManager`）。

### 2. 课程直录播原生播放器、字幕与课堂讲义（`:live-media`）
- **流媒体嗅探与稳定原生播放**：在课程直录播页面自动嗅探 HLS / FLV / MP4 等音视频流，自动拉起基于 Media3（ExoPlayer + FFmpeg 音频解码扩展）的深色沉浸式原生播放器；通过 `FilteringMediaSource` 裁剪冗余轨实现稳定的「PPT 画面 + 教师声音」合流（合流异常时自动回退单机位），提供语义化机位标注（教师全景 / PPT大屏 / 电子白板等）、全矢量播放器与悬浮窗控件、倍速、剧集列表、全屏手势、画中画（PiP）关闭自动停音，以及退出播放器直返资源管理页与一键退出直录播平台。
- **实时与离线字幕转写**：支持直播流实时语音转写（DashScope 实时 ASR / OpenAI 兼容接口）与录播音频 VAD 分段离线对齐转写；提供播放器内嵌字幕、跨应用全局悬浮滚动字幕窗，支持检索字幕并点击跳转对应时间点。
- **录播导出与 AI 课堂讲义**：支持将直播/录播流后台录制导出为视频或纯音频（M4A）并保存至系统媒体库（支持阻塞态即时取消）；支持对转写字幕进行清洗润色、导出 `.SRT` / `.VTT` / `.TXT` / `.MD` 字幕与笔记，以及一键调用大模型生成结构化课堂讲义。导出文件名自动附带当前课节对应的**周次与节次**（如 `数字图像处理A_第3周_第8节_课堂讲义.md`），并同步写入 TXT / MD 文档头部。

### 3. AI 学习助手与作业解析
- **通用 AI 对话与多模态问答**：通过「更多功能」进入独立 AI 对话页，支持多轮流式对话、最多 4 张图片上传提问、历史会话抽屉管理与模型快捷切换。
- **作业与题目专属辅导**：在畅课/超星作业与测验页面一键唤起 AI 题目助教，支持「思路启发」与「完整解析」双模式、本地回答缓存与多轮追问；自动提取题干附图及常见作业附件（PDF 按页渲染、DOCX/DOC/PPTX、Markdown、常见代码与文本文件）。
- **离线公式渲染与一键配置**：内置离线 KaTeX 与 Markdown 渲染引擎，清晰呈现数学公式与代码块；支持登录校内 `ai.usst.edu.cn` 一键同步上理免费模型，也支持手动配置自定义 OpenAI 兼容接口。

### 4. 智能课表、全校课表与空教室
- **新老作息表与校历调休**：按学期自动适配 12 节旧作息表（2025-2026-2 及之前）与 13 节新作息表（2026-2027-1 起），同步校历开学日期与放假调休；考试周卡片自动复用常规课程配色并优化高度与排版。
- **多周次管理与实验课表导入**：左侧节次时间轴配备实时当前时间胶囊指示器；支持周次切换、重叠课程并排、自定义临时课程、单次停课与课程锁定；支持导入教务/实验系统 `.xlsx`、`.csv`、HTML 及 `.xls` 课表文件。
- **全校课表检索与 CSV 导入**：支持离线组合筛选全校教学班并加入个人课表，支持导入本地全校课表 CSV（自动识别 UTF-8 / UTF-8 BOM / GB18030 与按学期分组）。
- **空教室排查**：覆盖校内 9 大主要教学楼共 396 间常规教室，依据当前教学周实际排课动态判定空余时段。

### 5. 学业成绩、桌面微件与官方系统直通
- **成绩与学分节点**：支持分学期与总览 GPA 统计（自动去重重修/补考）、单科成绩一体化堆叠分项进度条与上理 9 档分段绩点配色（4.5 满分珠光呼吸动效）、学分节点层级树（含「在修·课表」双段进度与平板横屏双栏滚动）、替代课程标记及成绩报表导出；内置独立二级学业排名统计页面（手机端单栏 / 平板横屏双栏，含 GPA / 均分双口径、三级排名、百分位条、历年趋势折线图与**推免参考面板**）。
- **大字号适配与个性化入口**：支持全局字体缩放策略切换（默认限幅 `0.85–1.20x` / 固定 `1.0x` / 跟随系统）与自定义默认启动页；支持将成绩入口折叠收纳至「更多功能」精简底栏，全应用高频界面图标统一使用 Material 矢量图标。
- **多形态桌面微件（AppWidget）**：提供「今日课表」「2×2 下一节课倒计时」「学习动态（近 7 天待办与通知）」与「全能校园（课表/待办/通知多合一）」多种桌面微件，支持微件内 Tab 切换、日期翻页、一键直达签到与外观自定义预览。
- **官方系统直通**：原生直连 CAS 认证并提供官方 SSO 网页容灾通道；内置教务系统、官方自主选课、学工一体化与课程直录播免重登直通入口。
- **选课沙盘与手动实时选课**：支持在「更多功能」进入课程预选规划（课程清单、模拟预选课表冲突检测、学分缺口分析）及通道开放后的原生手动单门选课、退选与安全换班（含换班失败自动回滚保护与脱敏诊断日志）；同时保留一键跳转官方选课网页入口。
- **免登录演示模式**：登录页提供一键体验入口，采用纯内存模拟数据（含 4 学期课表、上理 4.5 分段绩点与排名面板、预选阶段选课沙盘与学分缺口预览），退出或重启后自动回到登录页，不写入真实缓存也不发起远端请求。

---

## 🔒 安全与隐私说明

| 模块 | 实现方式 |
| :--- | :--- |
| **本地凭据加密** | 使用 Jetpack `EncryptedSharedPreferences` + Android Keystore（AES-256 SIV/GCM）加密存储登录凭据及 AI/ASR API Key 等敏感配置；退出登录或更换学号重新登录时自动清理旧本地缓存。 |
| **网络传输与端点校验** | 默认禁止明文 HTTP（`cleartextTrafficPermitted="false"`），仅对尚未启用 HTTPS 的校内历史域名保留白名单；OkHttp 拦截器与 `EndpointSecurityValidator` 分别校验校内会话域名与自定义 AI/ASR 端点安全，防止凭证外泄或 SSRF 风险。 |
| **CAS SSO 校验** | 严格限制官方认证域名（`ids6.usst.edu.cn`、`ids6-443.webvpn.usst.edu.cn`）与 `/authserver/login` 路径前缀，拦截异常跳转。 |
| **WebView 与存储安全** | Release 构建关闭 WebView 调试并禁用混合内容；`FileProvider` 仅暴露下载、上传暂存、日志导出与报表等私有子目录，禁用系统自动备份（`allowBackup="false"`）。 |
| **纯本地无中转架构** | 本项目不设任何开发者自建中转服务器，不收集、不上传用户个人数据；AI 与语音转写请求均由设备直接发往用户授权的服务商或校内官方平台。 |

---

## 🛠️ 技术栈

- **架构与语言**：Kotlin 2.0+、Kotlin Coroutines、Gradle 多模块（`:app` + `:live-media`）
- **平台兼容**：Android 7.0+（API 24 ~ 36），`arm64-v8a`
- **UI 与渲染**：Material Design 3、ViewBinding、CoordinatorLayout、BlurView、离线 KaTeX + Marked.js 数学公式渲染
- **音视频与媒体**：AndroidX Media3（ExoPlayer / HLS / OkHttp DataSource）、Jellyfin Media3 FFmpeg Decoder、MediaCodec PCM 解码与 VAD 分段
- **系统调度**：Jetpack Lifecycle、WorkManager、AlarmManager、Foreground Service、AppWidget
- **网络与解析**：OkHttp 4.12、Jsoup 1.17、Gson 2.10
- **扫码与文档**：Google ML Kit Barcode Scanning、CameraX 1.3.4、Android `PdfRenderer` + 自研 CID-CMap 解码器
- **安全存储**：AndroidX Security Crypto

---

## 📝 版本说明（v1.4.5）

- **学业排名独立二级页与推免参考**：排名统计升级为独立二级页面（手机单栏全屏 / 平板横屏双栏），新增专业排名百分位条与近届各专业推免参考面板。
- **成绩卡片、课程门户与课表视觉焕新**：单科成绩分项重构为一体化堆叠进度条并引入 9 档绩点配色（4.5 满分珠光呼吸动效）；重设计课程门户 Hero 卡片与双平台列表卡片；课表左侧时间轴新增实时当前时间胶囊指示器。
- **大字号适配与全应用图标矢量化**：上线全局字体缩放限幅策略与自定义默认启动页；将直录播播放器及全应用 10+ 处界面中的 Emoji / 文本图标统一替换为 Material 矢量图标。
- **直录播体验与导出文件名增强**：原生播放器启用深色沉浸式导航栏；导出的字幕、课堂笔记、AI 课堂讲义及录播音视频文件名自动拼接周次与节次（并写入 TXT/MD 文档头部）。
- **稳定性与安全加固**：认证通过后再持久化登录凭据、按账号隔离 AI 历史与缓存、增强换班余量核验与中断对账护栏、修复 MP4 导出取消与 Android 7 / 微件兼容问题。

> 完整变更记录请查看 [更新日志 (CHANGELOG.md)](CHANGELOG.md)。

---

## 📥 下载与安装

- **GitHub Releases**：[v1.4.5 Release](https://github.com/BigSilverFish/usst-jwgl-client/releases/tag/v1.4.5)
- **APK 直链**：[app-release.apk (v1.4.5)](https://github.com/BigSilverFish/usst-jwgl-client/releases/download/v1.4.5/app-release.apk)
- **系统要求**：Android 7.0 (API 24) 及以上，`arm64-v8a` 设备。

> **升级提示**：建议直接覆盖安装最新安装包以获得稳定体验。

---

## 👨‍💻 作者与开源协议

- **开发者**：[GitHub@BigSilverFish](https://github.com/BigSilverFish)
- **联系邮箱**：[nicolaszhaoquad@gmail.com](mailto:nicolaszhaoquad@gmail.com)
- **开源协议**：[GNU General Public License v3.0 (GPL v3)](LICENSE)
- **免责声明**：本项目为上海理工大学学生出于技术学习与交流目的独立开发的非官方开源客户端，与学校教务处、信息化办公室及各教学平台无隶属关系。应用不设任何外部数据中转服务器，所有教务、成绩与考勤数据均直接来自官方公开接口，结果以官方平台为准。工具仅用于个人学业查询、学习辅助与防漏签提醒，请勿用于任何违反校纪校规的用途。
