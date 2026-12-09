# 版本更新（走 Gitee / GitHub 发行版）

用户在手机上装了旧版后，只要你在 Gitee / GitHub 上发布一个新的 **Release** 并挂上 apk 附件，打开「轻语输入法」就会看到「发现新版本 x.y.z」弹窗，点「立即更新」直接下载并拉起系统安装器。

**不需要维护任何 JSON 清单**：版本号取 tag，更新说明取发行版说明，安装包取附件。

## 一、机制

```
发版：bash release.sh -m "说明" → 建 Release（tag v1.1.1）→ 上传 apk 附件
                    │
用户侧：键盘弹出 / 主界面回前台 ──► GET /repos/{owner}/{repo}/releases/latest（12 小时节流）
                    │              │
                    │              ├─ tag 比本机版本新 → 键盘顶部「有新版本 vX 可用 · 去更新」
                    │              │   点击 → 主界面弹窗（说明 + 体积 + 立即更新 / 稍后再说）
                    │              └─ 相同/更旧/已点过稍后 → 静默
                    └─ 点「立即更新」→ 下载到 Android/data/<包名>/files/update/
                                       → 校验 sha256（有的话）+ 校验签名
                                       → 系统安装器
```

- 键盘内：`AiImeService.onStartInputView` / `onCreateInputView`，查出结果显示顶部更新条
- 主界面：`MainActivity.onResume` 弹窗；键盘条点进来时用已缓存结果，不重复请求
- 手动检查：设置页最下方「版本 1.1.0 · 检查更新」
- 版本源：编译进 `BuildConfig.UPDATE_MANIFEST_URL`，默认
  `https://gitee.com/api/v5/repos/junjie2048/aiime/releases/latest`（空壳公开仓库）

## 二、仓库怎么放

**发行版接口要求仓库公开**：私有仓库对匿名请求返回 403/404，要读就得带 token，而 token 打进 apk 等于把仓库写权限公开。所以仓库本身公开，源码和发行版放在一起：

```
junjie2048/whisper-type  公开  源码 + Release + apk
```

权限上别人只能 Fork、提 Issue、发 PR，**合并权在你手上**，非协作者没有 push 权限，也改不了发行版和附件。

公开前已确认过的两件事：

1. git 历史里从没提交过 `local.properties` / `*.jks` / 密钥文件（137 个提交全量扫过）
2. 代码里没有硬编码的 API Key（`AI_BUILTIN_KEY` 等一律从 `local.properties` 注入）

而且这个仓库本来就该公开：`liblibrime_jni.so` 由 Trime 构建、含 GPL-3.0 代码，闭源分发整个 APK 违反 GPL。仓库以 GPL-3.0 授权，正好履行义务。

换成别的仓库不用改代码，`local.properties` 覆盖地址即可（见第五节）。

## 三、发版（一条命令）

```bash
bash release.sh -m "修复状态栏间距；新增 XX"      # 编译 + 签名校验 + 生成说明
bash release.sh -m "..." --publish               # 再自动建 Release 并上传（需 GITEE_TOKEN）
```

脚本做的事：读版本号 → `assembleRelease` → `apksigner verify` → 算 sha256 → 生成
`build/release-notes-vX.md`（自动带 `versionCode: N` 和 `sha256:`，客户端优先按整数比较）→ 可选发布。

发版前只改两个值：

```kotlin
versionCode = 3          // 必须递增，否则老用户收不到提示
versionName = "1.1.1"
```

手动发布（不想给 token 时）：Gitee → 发行版 → 新建，tag 填 `v1.1.1`，说明粘贴 `release-notes` 内容，附件传 apk。

> **签名**：已切到正式证书 `keystore/aiime-release.jks`（debug 与 release 共用）。
> 换签名后老用户必须卸载重装一次（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。
> keystore 和 `local.properties` 里的密码都不入库，**丢了就永远发不出能覆盖安装的新版本**。
> 客户端下载完会校验新包签名与已装包是否一致，不一致直接拒绝安装——这条用来挡"别人重新打包的冒充包"。

## 四、版本号与说明的约定

| 项 | 规则 |
| --- | --- |
| 比较方式 | 用 tag 做语义化比较：`1.1.1 > 1.1.0 > 1.0.9`；`v` 前缀会被去掉 |
| 想用整数比较 | 在发行版说明里加一行 `versionCode: 3`，App 优先用它和包里的 versionCode 比较 |
| 预发布版 | 列表接口里 `prerelease=true` 的会被跳过；**不要**把测试版设为「最新发行版」 |
| 更新说明 | 直接用发行版说明，弹窗里显示纯文本；`#`、`**`、链接语法会被清理 |
| 强制更新 | 说明里包含 `[强制更新]` 则弹窗只有「立即更新」，不能取消 |
| 附件 | 必须挂 `.apk`；没有 apk 附件的发行版视为「没有发布」，不弹窗也不报错 |
| 体积 | 取附件的 `size`，用于显示「安装包 25.6 MB」和下载进度 |

## 五、换仓库 / 多源兜底

`local.properties` 加一行（不进仓库），或用 `-P` 传：

```properties
# 单个源
UPDATE_MANIFEST_URL=https://gitee.com/api/v5/repos/你的账号/你的仓库/releases/latest

# 多个源用 ; 分隔，按顺序尝试（Gitee 不可用时自动试 GitHub）
UPDATE_MANIFEST_URL=https://gitee.com/api/v5/repos/you/aiime/releases/latest;https://api.github.com/repos/you/aiime/releases/latest
```

留空则彻底关闭自动检查。GitHub 的地址格式：`https://api.github.com/repos/{owner}/{repo}/releases/latest`（公开仓库匿名可读，UA 已带）。

注意 Gitee 匿名 API 有按 IP 的频率限制，12 小时节流下正常使用不会触发。

## 六、本地联调

不用真的发版也能验证：本地起一个返回「发行版形状」JSON 的静态服务。

1. 新建 `mock/release.json`：
   ```json
   {
     "tag_name": "v9.9.9",
     "body": "## 测试版\n- 验证更新弹窗\n- 验证下载安装",
     "assets": [
       { "name": "AiIme-9.9.9.apk", "size": 26894961, "browser_download_url": "http://<电脑IP>:8000/AiIme-1.1.0-debug.apk" }
     ]
   }
   ```
   把 `AiIme-1.1.0-debug.apk` 也放进 `mock/`。
2. 起服务：`cd mock && python -m http.server 8000`
3. `local.properties`：`UPDATE_MANIFEST_URL=http://<电脑IP>:8000/release.json`
4. `./gradlew assembleDebug -PdevSuffix=true` 装 `.dev` 变体（不覆盖手机上正在用的正式包）
5. 打开应用应立刻弹「发现新版本 9.9.9」；`adb logcat -s AiIme` 可看到 `update: 9.9.9(0) via 192.168.x.x local=1.1.0(2)`

> 明文 HTTP 只在 debug 包放行（`app/src/debug/AndroidManifest.xml`），release 包必须 HTTPS。

## 七、常见问题

| 现象 | 原因 / 处理 |
| --- | --- |
| 设置页点检查提示「仓库未公开或接口受限（403）」 | 仓库私有，见第二节 |
| 提示「仓库不存在或未公开（404）」 | Gitee 对私有/不存在的仓库回 404 + `Not Found Project`，同上，先公开仓库 |
| 提示「还没有正式发布的版本」 | 没有 Release，或 Release 没设为最新发行版 |
| 有 Release 但不弹窗 | 附件不是 `.apk`；或 tag 版本不比本机大；或已点过「稍后再说」（下个版本会重置） |
| 下载 403 | Gitee 附件校验 Referer，代码已带；换其他托管时检查防盗链 |
| 安装时报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 签名不一致，必须同一 keystore |
| 装完版本号没变 | `versionName` 没改，只改了 tag |

## 八、客户端行为细节

- **节流**：`Prefs.updateLastCheck`，12 小时一次，避免每次回前台都发请求
- **「稍后再说」**：记住该版本号（`Prefs.updateSkippedVersion`），同一版本不再弹
- **安装未知应用**：Android 8+ 需授权。没授权时弹说明并跳授权页，用户返回后 `onResume` 自动续装，不用重新下载
- **进度与失败**：下载中弹不可取消的进度框（百分比 + MB）；HTTP 非 2xx、网络异常、sha256 不符都弹「更新失败」
- **残留清理**：每次下载前清掉 `files/update/` 下的旧包
- **IME 进程不弹窗**：输入法服务弹对话框会抢前台窗口，所以提示只在打开应用 / 设置页时出现
