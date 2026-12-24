# 作业帮（Android · `com.lzu.cxhw`）

轻量级高校多平台作业聚合与系统日历同步助手（Android 8.0+ / SDK 26–34），纯原生 Java 实现，无重型第三方依赖，内置液态玻璃 UI、桌面小组件、强提醒调度与编译期代码/资源加固。

> 当前版本：`v2.18.3`（`versionCode 55`）

## 支持平台

| 平台 | 登录方式 | 同步能力 |
| --- | --- | --- |
| **超星学习通** | WebView 登录 + 风控验证页 | App/网页/通知三路拉取、详情解析、自动划掉已交作业 |
| **雨课堂**（标准/长江/荷塘/黄河） | 原生后台 TLS WebSocket 扫码 + 网页 + Cookie 导入 | 课程列表、学习日志、章节测验与截止时间 |
| **中国大学 MOOC** | WebView 登录（`NTESSTUDYSI` + `STUDY_SESS`） | 已学课程 RPC、章节作业/测验/考试截止时间 |
| **U校园** | WebView 登录（自动提取 `PORTAL_STATE_PERSISTENT` JWT） | 学生课程列表与 `ucontent` 课程树任务截止时间 |
| **51外语课堂**（试水版） | WebView HTML/iframe 注入 XHR/Fetch 嗅探器 | 捕获接口响应与重放提取带截止时间任务 |

## 核心特性

- **系统日历双向同步**：写入 `科目-MM/dd-HH:mm` 短标题日程，默认提前 1/2/3/5 天提醒；支持一键清空本应用创建的全部日历事件（兼容旧版 `——学习通作业助手` 页脚）。
- **多平台隔离对账**：按 `ykt_` / `mooc_` / `unipus_` / `51_` 命名空间隔离，同步单个平台不会误删其他平台或手动添加的作业。
- **计划时间 & 强提醒**：长按作业设置预计完成时间（严格早于截止时间），支持独立通知提醒与桌面小组件倒计时。
- **编译期加固工具链**：`tools/StringGuard.java` 对源码字符串进行流密码加密，配合 `proguard-rules.pro`（R8 全模式混淆）与 `aapt2 optimize` 资源名/路径混淆。

## 安全与开源说明

- 开源仓库中已清空 [Secrets.java](src/com/lzu/cxhw/Secrets.java) 内的内置 DeepSeek API Key，并排除了签名证书与编译产物。
- 如需自行启用 AI 摘要/评分，可在 `Secrets.java` 中填入经 `MASK` 异或后的密钥字节，或修改 `Summarizer.java` 对接自己的 OpenAI 兼容接口。
- 本项目仅用于个人学习任务与日程整理，请遵守各教学平台的使用规范。