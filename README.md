# MultiMuse（安卓版）

Muse（muse.ai）多账号安卓客户端：每个账号一个隔离的 WebView 容器，
首页卡片墙看各账号免费方案剩余%、重置日期和网页读取时间，点卡片进该账号聊天。

## 功能
- 账号卡片双列网格：编号、名字（可改名）、在线/待登录状态、剩余%、进度条、读取时间、邮箱
- 搜索（编号/名字/邮箱）、待登录计数与筛选
- 底部页签：首页 / 群聊（占位）/ 账号管理 / 任务记录 / 设置（自检）
- 额度自动读取：启动、回首页、手动刷新；读不到保留旧值并标注读取时间，不猜
- 打开自动检查更新：有新版弹窗，App 内下载、校验 SHA-256 后调起系统安装器
  覆盖安装（同签名，登录/数据保留；绝不静默安装）

## 技术
- Kotlin 单 Activity（原生 View），Android 8.0+
- AndroidX Webkit ProfileStore 多 profile 隔离（Cookie/存储互不干扰），
  加载页面前绑定 profile；启动自检多 profile 支持，不支持时红条警告
- 额度读取：`addDocumentStartJavaScript` 注入观察页面自带的订阅读取器，
  `addWebMessageListener` 回传（只限 https://muse.ai 来源），
  只回剩余百分比/重置日期，不读密码、验证码、token、cookie，不抓聊天文本
- 方法借鉴 MIT 开源项目
  [muse-switcher](https://github.com/lucaisgrowing/muse-switcher)、
  muse-switcher-indo、muse-multi，代码自写，归属注释在源码里

## 安装
下载 `releases/` 下最新 `.apk.b64`，base64 解码得到 APK 后安装
（`base64 -d MultiMuse-x.y.z.apk.b64 > MultiMuse.apk`），
或在已装旧版时打开 App 自动更新。首次安装需允许「安装未知应用」，
每个账号在 App 内逐个登录一次（本人操作，App 不经手密码/验证码）。

## 自动更新发布
清单 `update.json`（raw 直链）：
`https://raw.githubusercontent.com/qq857978800/multimuse/main/update.json`

```json
{"versionCode":4,"versionName":"1.0.3","apkUrl":"https://raw.githubusercontent.com/qq857978800/multimuse/main/releases/MultiMuse-1.0.3.apk.b64","sha256":"<APK 的 sha256>","notes":"更新说明"}
```

APK 以 base64 文本存放在 `releases/`（发布通道只支持文本），
App 下载后解码并校验 sha256（对解码后的 APK），对不上拒绝安装。

发布新版：
1. 递增 versionCode/versionName（`app/build.gradle.kts` 与 `build-manual.sh`），编译签名
2. `base64 -w 76 MultiMuse-x.y.z.apk > releases/MultiMuse-x.y.z.apk.b64`
3. 更新 `update.json` 的版本号、apkUrl、sha256、notes，推送到 main
4. 手机打开旧版 App 验证收到更新弹窗

注：图标 PNG 等二进制资源未随源码推送（发布通道限制），完整 APK 见 releases/。
签名 keystore 不入库。
