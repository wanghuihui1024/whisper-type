# 版本更新（走 Gitee / GitHub 发行版）

用户在手机上装了旧版后，只要你在 Gitee / GitHub 上发布一个新的 **Release** 并挂上 apk 附件，打开「轻语输入法」就会看到「发现新版本 x.y.z」弹窗，点「立即更新」直接下载并拉起系统安装器。

**不需要维护任何 JSON 清单**：版本号取 tag，更新说明取发行版说明，安装包取附件。

## 一、机制

```
发版：打 tag v1.1.1 → 建 Release → 上传 apk 附件 → 发布
                    │
用户侧：启动 MainActivity ──► GET /repos/{owner}/{repo}/releases/latest（12 小时节流）
                    │              │
                    │              ├─ tag 比本机版本新 → 弹更新窗（说明 + 体积 + 立即更新）
                    │              └─ 相同/更旧 → 静默
                    └─ 点「立即更新」→ 下载附件到 Android/data/<包名>/files/update/ → 系统安装器
```

- 自动检查：`MainActivity.onResume`，12 小时一次（`MainActivity.UPDATE_CHECK_INTERVAL` 可调）
- 手动检查：设置页最下方「版本 1.1.0 · 检查更新」
- 版本源：编译进 `BuildConfig.UPDATE_MANIFEST_URL`，默认
  `https://gitee.com/api/v5/repos/junjie2048/whisper-type/releases/latest`

## 二、前置条件（重要）

**仓库必须是公开的。** 私有仓库的发行版接口对 App 返回 `403`，匿名客户端读不到任何版本信息。当前 `junjie2048/whisper-type` 实测就是 403，三选一：

| 做法 | 说明 |
| --- | --- |
| 仓库转公开 | 网页 仓库设置 → 基本信息 → 是否开源/公开。最省事 |
| 另建公开「发布仓库」 | 只放 apk 与 Release，源码仍私有；清单地址改指向它 |
| 加 access_token | 不建议：token 打进 apk 等于公开泄露 |

换成别的仓库不用改代码，`local.properties` 覆盖地址即可（见第五节）。

## 三、发版四步

1. 改 `app/build.gradle.kts`，和 tag 保持一致：
   ```kotlin
   versionCode = 3          // 安装包里记录的整数版本，递增
   versionName = "1.1.1"    // 与 tag 一致，设置页显示它
   ```
2. 打包：`./gradlew assembleRelease`（或 `assembleDebug`），产物 `app/build/outputs/apk/release/app-release.apk`，重命名成 `AiIme-1.1.1.apk`
3. Gitee：仓库 → 发行版 → 新建发行版
   - 版本号 / tag：`v1.1.1`（**必须能解析成数字版本**，`v` 前缀可有可无）
   - 发行版说明：写更新内容（Markdown 会被转成纯文本显示在弹窗里）
   - 附件：上传 `AiIme-1.1.1.apk`
   - 勾选「设为最新发行版」后发布
4. 验证：手机装旧版 → 打开应用 → 应看到弹窗；或设置页点「检查更新」

> 签名必须和用户手机里已装的那份一致，否则安装器报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。当前 release 用 debug 签名，正式对外前请换成自己的 keystore，并让用户卸载重装一次。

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
