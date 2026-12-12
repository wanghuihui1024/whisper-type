# 轻语输入法 · AI 能力接入服务商清单

> 用途：输入法内「AI 润色」「读屏理解聊天消息 → 生成多条回复」。
> 数据抓取时间：2026-11。价格变动极快，**上线前必须以官网定价页复核**。
> 汇率按 1 USD ≈ 7.1 CNY。

## 0. 选型结论（先看这三条）

1. **主线路用国产小模型**。输入法单次生成 200~600 tokens，延迟比能力重要。首选 `deepseek-flash` / `doubao-1.6-flash` / `qwen3.8-flash` / `GLM-x-Flash`，单次成本约 ¥0.001~0.004，可忽略。
2. **免费线路拿来做「默认体验版」**。智谱 GLM-Flash、讯飞 Spark Lite、ModelScope、美团 LongCat 是真 0 元，适合新用户不开 Key 也能用的场景（但要限速，别让羊毛党刷爆）。
3. **必须支持三件事**：SSE 流式（首字 < 1s）、`response_format: json_object`（一次出 2~4 条建议）、OpenAI 兼容协议（现有 `AiClient.kt` 零改动）。不满足的直接排除。

---

## 1. 国内 · 永久免费 / 长期免费额度

| 服务商 | 免费模型 / 额度 | 限制 | OpenAI 兼容 | 适合 |
| --- | --- | --- | --- | --- |
| 智谱开放平台 | `glm-4.7-flash` / `glm-4-flash` 单价 0 元 | 并发 30，有 RPM 限速 | 是 | **最推荐的免费主力**，中文润色可用 |
| 讯飞开放平台 | Spark Lite 永久免费（0 元/百万 token） | QPS 2 | 是（星火 HTTP 有兼容层） | 轻量润色，限速偏紧 |
| 百度千帆 | ERNIE-Speed-8K 永久免费 | QPS 50 | 是 | 高 QPS，能力一般 |
| 美团 LongCat | 每日 5000 万 tokens | 每日刷新 | 是 | 量大管饱，适合灰度测试 |
| ModelScope 魔搭 | 50+ 开源模型（Qwen/DeepSeek/GLM） | 2000 次/天，热门模型 ≤500 次/天 | 是（`api-inference.modelscope.cn/v1`） | 零成本验证，需实名阿里云账号 |
| 上海 AI Lab 书生 | 每月 100 万输入 + 300 万输出 | 10 RPM | 部分 | 长文理解 |
| 阿里云百炼 | 新用户每模型 100 万 token（90~180 天有效） | 一次性 | 是 | 一次性薅 Qwen 全系 |
| 火山方舟（豆包） | 每模型 50 万 token 一次性；`doubao-lite-32k` 有免费档 | 需控制台开通接入点 | 是 | 与现有账号逻辑一致 |
| 腾讯云混元 | 新用户 100 万 token | 一次性 | 是 | 备用 |
| 硅基流动 SiliconFlow | 部分小模型 / embedding / OCR 0 元 | 以 pricing 页为准 | 是 | 一个 Key 多模型聚合 |
| 七牛云 AI 广场 | 与官方同价，常有赠额 | — | 是 | 一个 Key 调多家 |

**坑**：免费额度基本都禁止商用或限速，输入法这种高频场景（一次生成 + 多次重试）很容易打满 QPS。免费线路只做「演示 / 兜底」，不要做默认线路。

---

## 2. 国内 · 付费（按量，人民币 / 百万 token）

| 服务商 | 入口 | 代表模型（输入/输出） | 备注 |
| --- | --- | --- | --- |
| DeepSeek | `api.deepseek.com` | flash：高峰 ¥2/¥8，空闲 ¥1/¥4；pro：¥9/¥27 | 分时计价，缓存命中输入 ¥0.02；**有 `/user/balance`，本项目已在用** |
| 火山方舟 · 豆包 | `ark.cn-beijing.volces.com/api/v3` | `1.6-flash` ¥0.15/¥1.5；`seed-2.1-turbo` ¥3/¥15 | 需建接入点（ep-xxx）；批量推理 5 折 |
| 阿里云百炼 · 通义 | `dashscope.aliyuncs.com/compatible-mode/v1` | `qwen3.8-flash` ¥0.8/¥2.7；`qwen3.8-max` ¥12/¥36 | 模型最全，企业开票方便 |
| 智谱 GLM | `open.bigmodel.cn/api/paas/v4` | `GLM-5.3-Flash` ¥0.8/¥2.8；`GLM-5.3` ¥8/¥28 | Batch 5 折 |
| 月之暗面 Kimi | `api.moonshot.cn/v1` | `k3.1-pro` ¥13/¥68（1M 上下文） | 长上下文不加价，贵 |
| MiniMax | `api.minimax.chat/v1` | `M3.1-Flash` ¥1/¥4；`M3` ¥2.1/¥8.4 | 有订阅套餐 |
| 腾讯混元 | `api.hunyuan.cloud.tencent.com/v1` | Turbo S ¥5/¥20 | 腾讯云生态 |
| 百度文心 | `qianfan.baidubce.com/v2` | ERNIE 5.0 ¥8/¥30 | 免费档多 |
| 阶跃星辰 Step | `api.stepfun.com/v1` | step-2 系列 | 多模态强 |
| 商汤日日新 | `api.sensenova.cn/compatible-mode/v1` | — | 政企侧多 |
| 零一万物 Yi | `api.lingyiwanwu.com/v1` | — | — |
| 百川 Baichuan | `api.baichuan-ai.com/v1` | — | — |
| 无问芯穹 / 潞晨 | 聚合平台 | 多模型 | 一个 Key 多家 |

> 输入法场景唯一值得买的是 **flash / lite / turbo 这一档**。max / pro 档位对「回一句微信」是纯浪费，延迟还高 2~3 倍。

---

## 3. 海外 · 有免费额度

| 服务商 | 免费内容 | 限制 | 国内直连 |
| --- | --- | --- | --- |
| Google Gemini（AI Studio） | `gemini-3.8-flash` / `3.5-flash-lite` 免费层 | 约 500 RPD，按模型限 RPM | 需代理 |
| Groq | `gpt-oss-20b/120b`、`qwen3.8-27b` | 30 RPM / 1000 RPD / 20 万 token/天 | 需代理，**速度最快（500+ t/s）** |
| Cerebras | 全模型约 100 万 token/天 | 5 RPM，上下文 8K | 需代理，3000 t/s |
| OpenRouter | `:free` 后缀模型（20+ 个） | 20 RPM；充值 <$10 时 50 次/天 | 需代理，一个 Key 通吃 |
| Cloudflare Workers AI | 1 万 neurons/天 | 模型受限 | 边缘可用 |
| NVIDIA NIM | 100+ 开源模型 | 约 40 RPM | 需代理 |
| GitHub Models | 免费调用 GPT/Claude 等 | 严格限速，仅原型 | 需代理 |
| Mistral | `mistral-small` 免费层 | 限速 | 需代理 |

---

## 4. 海外 · 付费（美元 / 百万 token，参考价）

| 服务商 | 低价档 | 主力档 | 旗舰档 |
| --- | --- | --- | --- |
| OpenAI | `gpt-6-luna` $0.10 / $0.50 | `gpt-6.1-sol` $2 / $10 | `gpt-6-astra` $10 / $50 |
| Anthropic | `claude-haiku-5-5` $0.10 / $0.50（≤100K） | `claude-sonnet-5-5` $2 / $10 | `claude-opus-5-5` $4 / $20 |
| Google | `gemini-3.1-flash-lite` $0.25 / $1.50 | `gemini-3.8-flash` $0.75 / $3.75 | `gemini-4-carbon` $2 / $10（12/1 起 $4/$20） |
| xAI Grok | grok-fast 档 | grok 主力 | grok 旗舰 |
| Mistral | small 档 | medium | large |
| Cohere | command-light | command-r | — |
| Together / Fireworks / DeepInfra | 开源模型托管，$0.1~$1 级 | — | 自建推理备选 |

> 海外线路对国内输入法**基本不可用**：延迟 + 网络 + 合规三重问题。除非做海外版。

---

## 5. 聚合 / 中转（一个 Key 调全网）

| 平台 | 特点 | 风险 |
| --- | --- | --- |
| OpenRouter | 模型最全，`:free` 白嫖，支持 fallback | 国内延迟高 |
| 硅基流动 SiliconFlow | 国内直连，开源模型全，部分 0 元 | 免费档限速 |
| 七牛云 AI 广场 | 与官价一致，一个 Key 多家 | 企业向 |
| 302.AI / AiHubMix / 各类 OneAPI 中转 | 便宜、按量 | **跑路 / 偷 Key / 无合规资质，商用别碰** |

---

## 6. 专用文本润色 / 纠错 API（非大模型，可选增强）

这类是传统 NLP 接口，便宜、快，但只能改错别字和语病，不能「改写语气」。

| 服务商 | 能力 | 备注 |
| --- | --- | --- |
| 讯飞开放平台 | 文本校对、句子润色 | 有免费试用包 |
| 百度智能云 NLP | 文本纠错、作文批改 | 按次计费，极便宜 |
| 腾讯云 NLP | 文本纠错 | 同上 |
| 阿里云 | 文本扩写/润色（通义系列 API） | 走百炼 |

**实际建议**：不要单独接。润色 + 生成回复都是「重写」，LLM 一次调用就能覆盖，多接一套 API 只增加维护成本。

---

## 7. 输入法接入的硬性要求（踩坑清单）

1. **首字延迟 < 800ms**。用户看着候选条等，超过 1.5s 就没人用了。必须 `stream: true`，来一个 token 就渲染一行。
2. **结构化输出**。一次要 2~4 条不同语气建议，用 `response_format={"type":"json_object"}` + 明确 schema；DeepSeek / 豆包 / 千问 / GLM 都支持，Gemini 用 `responseSchema`。
3. **max_tokens 卡死**。建议 300~400。不设上限会被某些模型写小作文，账单和延迟双爆。
4. **超时 + 降级**。8s 硬超时；失败自动切备用 provider（本项目多账号架构天然支持）。
5. **不要每敲一个字就请求**。读屏消息变化做 debounce（≥600ms），同一会话内容哈希去重。
6. **Key 安全**。现在是 SharedPreferences 明文（README 已列为待办），上架前必须改 EncryptedSharedPreferences 或走自建代理转发，别把厂商 Key 发给终端用户。
7. **内容合规**。国内上线生成式 AI 功能，需按《生成式人工智能服务管理暂行办法》履行备案/登记，且必须调用已完成备案的模型（上表国内厂商均已备案）；应用商店上架会查资质。这是硬门槛，不是建议。

---

## 8. 落到本项目（AiIme）

现有 `ai/AiClient.kt` 走 OpenAI 兼容协议，接入新服务商**只需加一条预置模板**（Base URL + 默认模型 + 余额接口），无需改网络层。建议内置：

| 预置项 | Base URL | 默认模型 | 余额接口 |
| --- | --- | --- | --- |
| DeepSeek | `https://api.deepseek.com` | `deepseek-chat` | `/user/balance` ✅ |
| 豆包 · 方舟 | `https://ark.cn-beijing.volces.com/api/v3` | `doubao-1.6-flash` | 无 |
| 通义 · 百炼 | `https://dashscope.aliyuncs.com/compatible-mode/v1` | `qwen3.8-flash` | 无 |
| 智谱 GLM | `https://open.bigmodel.cn/api/paas/v4` | `glm-4.7-flash`（免费） | 无 |
| Kimi | `https://api.moonshot.cn/v1` | `kimi-k2.6` | `/users/me/balance` |
| 硅基流动 | `https://api.siliconflow.cn/v1` | `Qwen/Qwen3-8B` | `/user/info` |
| OpenRouter | `https://openrouter.ai/api/v1` | `openrouter/free` | `/credits` |
| 本地 Ollama | `http://127.0.0.1:11434/v1` | `qwen3:8b` | 无 |

优先级：**智谱免费 Flash 做默认**（新用户零配置可用）→ 用户填自己的 DeepSeek Key 升级质量 → 失败自动回落到本地/备用。

---

## 9. 已落地的实现（代码层）

### 9.1 页面为什么按「可达性」分组，而不按「免费/付费」

文档第 1~4 节按「国内免费 / 国内付费 / 海外免费 / 海外付费」列，那是**给开发者做选型用的清单**，不是给终端用户的选择界面。搬进 App 有三个问题：

1. **免费/付费是套餐属性，不是厂商属性**。智谱、豆包、百炼、阿里云都是「有免费档也有付费档」。把智谱放进「国内免费」，用户会以为这家永远不要钱；限速或调价后就是一次失信。
2. **同一家会重复出现**。智谱在「国内免费」和「国内付费」各占一行，用户不知道点哪个、要不要填两次 Key。
3. **用户的决策顺序不是免费优先**，而是「能不能直连 → 要不要注册 → 听没听过」。免费额度只是加分项。

所以 App 里的分类是：

| 分组 | 含义 |
| --- | --- |
| 开箱即用 | 内置通道（默认 AI）+ 公共试用通道（试用 AI），不配也能出回复 |
| 国内直连 | 智谱 / DeepSeek / 豆包 / 通义 / Kimi / 混元 / 文心 / 星火 / 阶跃… |
| 海外 · 需代理 | OpenAI / Gemini / Groq / OpenRouter |
| 聚合 / 本地 | 硅基流动 / 魔搭 / Ollama |
| 自定义 | 任意 OpenAI 兼容端点 |

「免费」以两种方式存在：卡片上的**免费标签**，以及顶部**筛选器**（全部 / 有免费额度 / 需海外网络）。组内免费档自动排前面。

### 9.2 三个入口

| 位置 | 作用 |
| --- | --- |
| 设置页 →「当前模型」 | 弹单选列表，高亮 + 行尾 ✓，切换后立刻生效 |
| 设置页 →「模型服务商」 | `VendorPickerActivity`，按「默认/国内/海外/聚合/自定义」分组列出 21 家 |
| 首页 →「+ 添加模型服务商」 | 同上，跳目录页 |

目录里点一个服务商：没配过 → 新建页预填 Base URL / 默认模型；配过 → 直接进编辑页。编辑页顶部只有一个「服务商」行，点开就是选择器（选择模式，选中回传类型）。

### 9.3 默认 AI 从哪来

安装后 `Prefs` 首次迁移会塞两个账号：

1. **默认 AI**（`id=builtin`，不可删除）— Base/Model/Key 来自构建参数
2. **试用 AI**（`id=trial`）— 免 Key，第三方公共接口，仅用于验证流程

哪个可用就自动设为当前：内置有 Key 用内置，否则落试用 AI。

> 术语：条目（`Provider`）叫「通道」，用户在键盘上看到的是「XX AI」。同一组里 `默认 AI` / `试用 AI` 对称，`label` 则写技术事实（`内置通道` / `公共试用通道`）。

### 9.4 让内置通道真正可用：两条路

**A. 自建转发代理（推荐，Key 不进 APK）**

Cloudflare Worker，10 分钟部署，免费额度每天 10 万次：

```js
export default {
  async fetch(req, env) {
    if (req.method !== "POST") return new Response("ok");
    const upstream = "https://open.bigmodel.cn/api/paas/v4/chat/completions";
    const body = await req.text();
    const r = await fetch(upstream, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "Authorization": `Bearer ${env.UPSTREAM_KEY}`, // 存在 Worker 环境变量里
      },
      body,
    });
    return new Response(r.body, { status: r.status, headers: { "Content-Type": "text/event-stream" } });
  },
};
```

构建时这样指向代理：

```properties
# local.properties（已在 .gitignore，不会进仓库）
AI_BUILTIN_BASE=https://your-worker.workers.dev/v1
AI_BUILTIN_MODEL=glm-4-flash
AI_BUILTIN_KEY=any-non-empty-token   # 代理侧校验用
```

代理侧务必加：单 IP 限速、总配额上限、请求体长度上限（防刷）。不做这三样，公开的代理地址几天就会被刷爆。

**B. 直接把厂商 Key 打进包里（不推荐）**

```properties
AI_BUILTIN_BASE=https://open.bigmodel.cn/api/paas/v4
AI_BUILTIN_MODEL=glm-4-flash
AI_BUILTIN_KEY=<你的智谱 Key>
```

`buildConfigField` 写进 `BuildConfig`，反编译 APK 就能拿到。只适合内测分发，正式上架别这么干。

两种都不配时：内置账号显示「内置额度未启用」，用户仍可用试用通道或自己配 Key。

### 9.5 请求链路

`Prefs.activeProvider()` 的优先级：

```
用户选中且 ready → 任意 ready 的账号 → 用户选中的（未 ready，仅用于提示）
```

`AiClient` 对空 Key 的账号（`keyOptional`，如试用通道）不发 `Authorization` 头，其余照常 `Bearer <key>`。

### 9.6 官网入口：解决「不知道去哪儿注册」

新用户最大的卡点不是不会填，而是**根本不知道去哪拿 Key**：厂商名字看得懂，网址得自己搜，搜出来还可能是钓鱼站或过期教程。所以 `ProviderType` 里直接写死了每家两个地址：

| 字段 | 用途 |
| --- | --- |
| `site` | 官网 / 控制台首页，注册、充值、买套餐都从这里进 |
| `keyPage` | API Key 管理页，少点两下；改版失效时会自动回退到 `site` |

界面上出现两处，都走系统浏览器（`ui/WebLink.kt`，`ACTION_VIEW` + `FLAG_ACTIVITY_NEW_TASK`），不用 WebView：

| 位置 | 文案 | 点击 |
| --- | --- | --- |
| 服务商目录卡片 | `官网 bigmodel.cn ›` | 打开 `site`（卡片主体仍是「选中 / 去填 Key」） |
| 编辑页 Key 输入框下方 | `打开智谱 GLM官网，去注册 / 买 Key ›` | 打开 `linkUrl = keyPage ?: site` |

编辑页下面还有一行小字说明「官网 xxx · 注册后充值，在控制台创建 Key，复制粘贴到上面」，把「注册 → 充值 → 建 Key → 粘贴」这条链路一次讲完。`site` 为空的服务商（WorkBuddy 个人版、自定义）不显示这一行，避免给出死链。

维护约定：

- 只写**能长期活着**的地址。深链（带 `region:`、`#/` 的那种）容易随控制台改版失效，一旦点了打不开，「没有 Key 就退出应用」的新用户直接流失。
- 改版时只改 `Provider.kt` 里的枚举，别在 Activity 里散落字符串。
- 没装浏览器 / 被 MDM 管控的设备，点击后只弹一句「没有找到可用的浏览器」，不会崩。

各家的地址集中在此，方便复核：

| 服务商 | `site` | `keyPage` |
| --- | --- | --- |
| 智谱 GLM | `open.bigmodel.cn` | `/usercenter/apikeys` |
| DeepSeek | `platform.deepseek.com` | `/api_keys` |
| 豆包 · 方舟 | `console.volcengine.com/ark` | `…/region:ark+cn-beijing/apiKey` |
| 通义 · 百炼 | `bailian.console.aliyun.com` | 首页（Key 在右上角） |
| Kimi | `platform.moonshot.cn` | `/console/api-keys` |
| MiniMax | `platform.minimaxi.com` | `/user-center/basic-information/interface-key` |
| 腾讯混元 | `console.cloud.tencent.com/hunyuan` | `/hunyuan/api-key` |
| 文心 · 千帆 | `console.bce.baidu.com/qianfan/overview` | IAM → API Key |
| 讯飞星火 | `console.xfyun.cn` | `/services/bmx1` |
| 阶跃 Step | `platform.stepfun.com` | `/interface-key` |
| 硅基流动 | `cloud.siliconflow.cn` | `/account/ak` |
| 魔搭 | `modelscope.cn` | `/my/myaccesstoken` |
| OpenRouter | `openrouter.ai` | `/settings/keys` |
| Groq | `console.groq.com` | `/keys` |
| OpenAI | `platform.openai.com` | `/api-keys` |
| Gemini | `aistudio.google.com` | `/apikey` |
| Ollama | `ollama.com` | `/search`（模型库，无 Key） |

### 9.7 多轮对话记忆（AiMemory）

「问一下 AI」的两条链路（键盘内嵌面板 `openAskPanel` / `sendAskQuestion`、弹窗面板 `askAi` / `startAsk`）都接入了多轮记忆：

- `AiClient.streamChat` 接受 `turns: List<AiTurn>`（system + 历史 + 本轮提问一起进 `messages`），旧的 `user: String` 签名保留并委托过去，一次性场景（润色、语音纠错、读屏回复）仍是无状态单轮。
- `AiMemory`（`ai/AiMemory.kt`）存纯文本问答对，JSON 落 `Prefs.chatMemoryRaw`，**现读现用不缓存**，IME 进程重启后记忆还在。
- 三重上限防爆：最多 12 条（约 6 轮）、单条 800 字（超长保头尾各 400）、历史合计 4000 字，从最旧的开始丢。
- **30 分钟无互动自动作废**：半小时前问的天气不该影响现在写的消息；面板上有「已记住前 N 轮 · 点此开新对话」可一键清空。
- 只有**成功返回**才记账（失败重试、切换思考开关的重发都不重复记），系统 prompt 明确要求模型结合上文理解指代（`ASK_SYSTEM`）。

### 9.8 智谱 Key 的实测能力（2026-12-12，本机 Key 验证）

| 能力 | 模型编码 | 结果 | 落地方式 |
| --- | --- | --- | --- |
| AI 问答 / 润色 / 回复 | `glm-4.5-flash` | 非流式 200，但**流式持续 1305（访问量过大）**，不能用 | 不设为默认 |
| AI 问答 / 润色 / 回复 | `glm-4-flash-250414` | 流式 + 非流式均 200，免费 | `AI_BUILTIN_MODEL` 默认值 |
| 语音转文字 | `glm-asr-2512` | **1113 余额不足或无可用资源包**（赠送包不覆盖 ASR） | 内置通道 `AI_BUILTIN_ASR_MODEL` 留空 |
| 手写识别 | `glm-4v-flash` | 图片 OCR 200，免费，能读印刷体/手写体 | 没配百度 AK/SK 时复用当前智谱通道 Key |
| 视觉（备选） | `glm-4.6v-flash` | 多次 1305，不稳定 | 不用 |
| 付费模型 | `glm-4.5` / `glm-4.5v` / `glm-4.5-air` | 1113，赠送包不覆盖 | 不用 |

内置通道的四个构建参数（`AI_BUILTIN_BASE` / `MODEL` / `KEY` / `ASR_MODEL`）写在 `local.properties`（不入库），
`AI_SCHEMA=4` 迁移会在覆盖安装时同步已有账号，并把试用通道兜底切回内置。
**Key 打进 APK 只能内测用**，正式上架必须换代理转发。

### 9.9 仍然没解决的

- Key 还是明文存 `SharedPreferences`，上架前要换 `EncryptedSharedPreferences`
- 没有失败自动换线路（只有「返回 null 就提示」）。要做得再稳，需要在 `AiClient` 外层加一次重试到备用账号
- 余额接口只有 DeepSeek / OpenRouter 有，其他家显示本地调用次数
