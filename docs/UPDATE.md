# 版本更新（应用内提示 + 下载安装）

用户在手机上装了旧版后，只要服务器上的版本清单变了，打开「轻语输入法」就会看到「发现新版本 x.y.z」弹窗，点「立即更新」直接下载并拉起系统安装器。

## 一、机制

```
发版：改 versionCode/versionName → 打包 → 上传 APK → 改 update.json
                    │
用户侧：启动 MainActivity ──► GET update.json（12 小时节流）
                    │              │
                    │              ├─ versionCode 比本机大 → 弹更新窗
                    │              └─ 相同或更小 → 静默，不打扰
                    └─ 点「立即更新」→ 下载到 Android/data/<包名>/files/update/ → 系统安装器
```

- 自动检查入口：`MainActivity.onResume`（同一进程 12 小时内只查一次，可用 `UPDATE_CHECK_INTERVAL` 调）
- 手动检查入口：设置页最下方「版本 1.1.0 · 检查更新」
- 清单地址编译进 `BuildConfig.UPDATE_MANIFEST_URL`，默认指向仓库根的 `update.json`

## 二、发版五步

1. 改 `app/build.gradle.kts`：
   ```kotlin
   versionCode = 3          // 必须比上一版大，否则老用户收不到提示
   versionName = "1.1.1"
   ```
2. `./gradlew assembleRelease`（或 `assembleDebug`），产物 `app/build/outputs/apk/release/app-release.apk`
3. **用同一个签名**打包并上传，文件名建议 `AiIme-1.1.1.apk`
4. 把 APK 传到任意可公网直链下载的位置（见第四节）
5. 更新 `update.json` 的 `versionCode`、`versionName`、`apkUrl`、`size`、`sha256`、`changelog`，提交/上传

> 签名必须和用户手机里已装的那份一致，否则安装器直接报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。当前 release 用的是 debug 签名，正式对外发布前请换成自己的 keystore，并一次性让用户卸载重装。

## 三、清单字段（update.json）

```json
{
  "versionCode": 2,
  "versionName": "1.1.0",
  "apkUrl": "https://your.host/aiime/AiIme-1.1.0.apk",
  "size": 26894961,
  "sha256": "ec9d03ef...",
  "force": false,
  "changelog": "1. 新增…\n2. 修复…"
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `versionCode` | 是 | 与本机 `BuildConfig.VERSION_CODE` 比较，大于才提示 |
| `versionName` | 是 | 弹窗标题显示 |
| `apkUrl` | 是 | APK 直链；可写相对路径（按清单所在目录补全） |
| `size` | 否 | 字节数，用于显示「安装包 25.6 MB」和下载进度 |
| `sha256` | 否 | 填了就校验，对不上会丢弃并提示重试（建议填） |
| `force` | 否 | `true` 时不显示「稍后再说」，且不能点外部关闭 |
| `changelog` | 否 | 更新说明，`\n` 换行 |

兼容 Gitee / GitHub 的 `releases/latest` 返回：如果清单里出现 `tag_name` + `assets[]`，会自动取第一个 `.apk` 附件，版本按 tag 号比较（那时 `versionCode` 可省略）。

## 四、清单和 APK 放哪

| 方案 | 做法 | 注意 |
| --- | --- | --- |
| 仓库 raw 文件 | 把 `update.json` 提交到仓库根，`UPDATE_MANIFEST_URL` 指向 raw 地址 | **仓库必须公开**，私有仓库的 raw 直链浏览器可看、脚本请求会 404 |
| Gitee / GitHub 发行版 | 发 Release 上传 APK，清单指向 `releases/latest` API | 无需自己维护 JSON，但拿不到 `versionCode`，只能靠 tag 号比较 |
| 对象存储 / OSS / CDN | `update.json` + `AiIme-x.y.z.apk` 放同一目录，开公共读 | 最稳，推荐正式发布用 |
| 自己的小服务器 | Nginx 静态目录即可 | 注意 HTTPS 和 `Content-Type: application/json` 无所谓，客户端按文本解析 |

改地址不用改代码：在 `local.properties` 加一行（不进仓库），或用 `-P` 传：

```properties
UPDATE_MANIFEST_URL=https://your.host/aiime/update.json
```

留空 `UPDATE_MANIFEST_URL=` 则彻底关闭自动检查。

## 五、本地联调

1. 电脑和手机同一 WiFi，在放 `update.json` 的目录起静态服务：
   ```bash
   cd AiIme && python -m http.server 8000
   ```
2. `local.properties` 填 `UPDATE_MANIFEST_URL=http://<电脑内网IP>:8000/update.json`
3. `./gradlew assembleDebug -PdevSuffix=true` 装 `.dev` 变体（不覆盖手机上正在用的正式包）
4. 手机先装 versionCode 更小的包，再打开应用即可看到弹窗；`adb logcat -s AiIme` 能看到 `update: remote=… local=…`

> 明文 HTTP 只在 debug 包放行（`app/src/debug/AndroidManifest.xml`），release 包必须用 HTTPS。

## 六、客户端行为细节

- **节流**：`Prefs.updateLastCheck`，12 小时一次，避免每次回前台都发请求
- **「稍后再说」**：记住该版本号（`Prefs.updateSkippedVersion`），同一版本不再弹；发下个版本会重新提示
- **安装未知应用**：Android 8+ 需要在系统里授权。没授权时会弹说明并跳授权页，用户返回后 `onResume` 自动续装，不用重新下载
- **进度与失败**：下载中弹不可取消的进度框，显示百分比和 MB；网络异常、HTTP 非 2xx、sha256 不符都会弹「更新失败」并可重试
- **残留清理**：每次下载前清掉 `files/update/` 下旧包，只保留当前版本
- **IME 进程不弹窗**：输入法服务里不展示对话框（会抢占前台窗口），所以提示只在打开应用/设置页时出现
